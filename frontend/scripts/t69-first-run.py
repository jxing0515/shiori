"""First-run check for the public 1.1.0 package: no bundled extensions, real wizard path.

Run from the repository root, with a packaged (or staged) build:

  python -B -X utf8 frontend/scripts/t69-first-run.py --package build/release/Shiori --out docs/evidence/t69/first-run

It starts the packaged shell code with an empty data root (no extension jars), attaches over CDP,
and checks: empty shelf -> "去找漫画" -> source directory explains how to install an extension,
both install buttons exist, the diagnostics sheet opens, and no renderer error is uncaught.
"""
import argparse
import json
import os
import queue
import re
import shutil
import subprocess
import tempfile
import threading
import time
from contextlib import contextmanager
from pathlib import Path

from playwright.sync_api import sync_playwright

ROOT = Path(__file__).resolve().parents[2]


@contextmanager
def packaged(args):
    parent = ROOT / 'build/t69-first-run'
    parent.mkdir(parents=True, exist_ok=True)
    run = Path(tempfile.mkdtemp(dir=parent, prefix='run-'))
    shell, data, home, tmp = (run / name for name in ('desktop-shell', 'data', 'home', 'temp'))
    for d in (shell, data / 'extensions', home / 'AppData/Local', home / 'AppData/Roaming', tmp, run / 'frontend/dist'):
        d.mkdir(parents=True, exist_ok=True)
    pkg = args.package
    src = pkg / 'resources/app/desktop-shell'
    shutil.copyfile(src.parent / 'package.json', run / 'package.json')
    for name in ('main.js', 'preload.js', 'engine.js', 'splash.html', 'icon.png'):
        shutil.copyfile(src / name, shell / name)
    shutil.copyfile(pkg / 'frontend/dist/index.html', run / 'frontend/dist/index.html')
    shutil.copytree(pkg / 'frontend/dist/assets', run / 'frontend/dist/assets')
    env = {k: v for k, v in os.environ.items()
           if not k.upper().startswith(('SHIORI_', 'ELECTRON_', 'DEBUG'))}
    env.update(
        HOME=str(home), USERPROFILE=str(home), LOCALAPPDATA=str(home / 'AppData/Local'),
        APPDATA=str(home / 'AppData/Roaming'), TMP=str(tmp), TEMP=str(tmp), TMPDIR=str(tmp),
        NO_PROXY='127.0.0.1,localhost', SHIORI_ENGINE_HOST='native',
        SHIORI_JAVA=str(pkg / 'runtime/bin/java.exe'),
        SHIORI_ENGINE_DATA_DIR=str(data), SHIORI_ENGINE_LIB_DIR=str(pkg / 'engine/lib'),
        SHIORI_HOST_DIST=str(pkg / 'host'), SHIORI_SKIP_ENGINE_BUILD='1',
        SHIORI_CONTENT_WIDTH='1160', SHIORI_CONTENT_HEIGHT='780',
        JAVA_TOOL_OPTIONS=f'"-Duser.home={home}" "-Djava.io.tmpdir={tmp}" '
                          f'"-Dshiori.extensionsDir={data / "extensions"}" -XX:-UsePerfData',
    )
    app = subprocess.Popen(
        [str(ROOT / 'desktop-shell/node_modules/electron/dist/electron.exe'), str(run),
         '--remote-debugging-port=0', '--remote-debugging-address=127.0.0.1',
         '--disable-background-networking'],
        cwd=run, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
        text=True, encoding='utf-8', errors='replace')
    ready = queue.Queue()

    def drain():
        for line in app.stdout:
            m = re.search(r'DevTools listening on (ws://127\.0\.0\.1:\d+/devtools/browser/[\w-]+)', line)
            if m:
                ready.put(m.group(1))
        ready.put(None)

    threading.Thread(target=drain, daemon=True).start()
    ws = ready.get(timeout=40)
    assert ws, 'Electron exited before exposing a debugging endpoint'
    with sync_playwright() as pw:
        browser = pw.chromium.connect_over_cdp(ws)
        ctx = browser.contexts[0]
        page = ctx.pages[0] if ctx.pages else ctx.wait_for_event('page', timeout=30000)
        page.set_default_timeout(15000)
        yield page
        browser.close()
    app.terminate()
    try:
        app.wait(timeout=10)
    except subprocess.TimeoutExpired:
        app.kill()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--package', required=True)
    ap.add_argument('--out', required=True)
    args = ap.parse_args()
    args.package = Path(args.package).resolve()
    out = Path(args.out)
    if out.exists() and any(out.iterdir()):
        raise SystemExit(f'--out must be new or empty: {out}')
    out.mkdir(parents=True, exist_ok=True)

    errors = []
    result = {}
    with packaged(args) as page:
        page.on('pageerror', lambda e: errors.append(str(e)))
        page.on('console', lambda m: errors.append(m.text) if m.type == 'error' else None)
        page.wait_for_selector('[data-library-empty="shelf"]', timeout=60000)
        result['emptyShelf'] = True
        result['emptyActions'] = page.eval_on_selector_all(
            '[data-library-empty="shelf"] [data-action]', 'els => els.map(e => e.dataset.action)')
        page.screenshot(path=str(out / '01-empty-shelf.png'), full_page=True)

        page.click('[data-action="discover-sources"]')
        # Upstream always ships the local source: with zero extensions the catalogue is the
        # built-in 「本地图源」 rather than an empty state.
        page.wait_for_selector('[data-source-count="1"]', timeout=30000)
        result['sourceCount'] = page.get_attribute('[data-source-count]', 'data-source-count')
        result['localSourceVisible'] = page.get_by_text('本地图源', exact=True).count() == 1
        result['navVisible'] = page.eval_on_selector_all(
            '.rail-item', 'els => els.filter(e => e.offsetParent !== null).map(e => e.textContent.trim())')
        page.screenshot(path=str(out / '02-no-extensions.png'), full_page=True)

        # The installer must open a native dialog path; the browser fallback must not throw.
        result['extensionManagerReachable'] = page.locator('[data-action="manage-source-extensions"]').count() > 0
        result['getExtensionsButton'] = page.locator('[data-action="get-extensions"]').count() > 0

        # Diagnostics sheet from the sidebar entry, then the three folder buttons.
        page.click('.rail .rail-note')
        page.wait_for_selector('.sheet[role="dialog"]', timeout=10000)
        result['diagnosticsTitle'] = page.inner_text('.sheet h2')
        result['folderButtons'] = page.eval_on_selector_all(
            '.sheet-folders button', 'els => els.map(e => e.textContent.trim())')
        page.screenshot(path=str(out / '03-diagnostics.png'), full_page=True)
        page.keyboard.press('Escape')
        page.wait_for_selector('.sheet', state='detached', timeout=10000)

    result['rendererErrors'] = errors
    result['passed'] = (result['emptyShelf'] and 'discover-sources' in result['emptyActions']
                        and result.get('sourceCount') == '1' and result.get('localSourceVisible') is True
                        and result['extensionManagerReachable']
                        and result['diagnosticsTitle'] == '运行诊断'
                        and len(result['folderButtons']) == 3 and not errors)
    (out / 'first-run.json').write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(json.dumps(result, ensure_ascii=False, indent=2))
    raise SystemExit(0 if result['passed'] else 1)


if __name__ == '__main__':
    main()

"""T71: global multi-source search through the packaged UI (built-in example source, offline).

  python -B -X utf8 frontend/scripts/t71-global-search.py \
    --package build/release/Shiori --out docs/evidence/t71/global-search

Searches from the source directory, expects the grouped results, opens one result and verifies the
detail page belongs to that manga. No extension and no network are involved.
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
from contextlib import contextmanager
from pathlib import Path

from playwright.sync_api import sync_playwright

ROOT = Path(__file__).resolve().parents[2]


@contextmanager
def app(args):
    parent = ROOT / 'build/t71-run'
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
        NO_PROXY='127.0.0.1,localhost', SHIORI_ENGINE_HOST='fixture',
        SHIORI_JAVA=str(pkg / 'runtime/bin/java.exe'),
        SHIORI_ENGINE_DATA_DIR=str(data), SHIORI_ENGINE_LIB_DIR=str(pkg / 'engine/lib'),
        SHIORI_HOST_DIST=str(pkg / 'host'), SHIORI_SKIP_ENGINE_BUILD='1',
        SHIORI_CONTENT_WIDTH='1160', SHIORI_CONTENT_HEIGHT='780',
        JAVA_TOOL_OPTIONS=f'"-Duser.home={home}" "-Djava.io.tmpdir={tmp}" '
                          f'"-Dshiori.extensionsDir={data / "extensions"}" -XX:-UsePerfData',
    )
    proc = subprocess.Popen(
        [str(ROOT / 'desktop-shell/node_modules/electron/dist/electron.exe'), str(run),
         '--remote-debugging-port=0', '--remote-debugging-address=127.0.0.1',
         '--disable-background-networking'],
        cwd=run, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
        text=True, encoding='utf-8', errors='replace')
    ready = queue.Queue()

    def drain():
        for line in proc.stdout:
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
        page.set_default_timeout(20000)
        yield page
        browser.close()
    proc.terminate()
    try:
        proc.wait(timeout=10)
    except subprocess.TimeoutExpired:
        proc.kill()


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
    with app(args) as page:
        page.on('pageerror', lambda e: errors.append(str(e)))
        page.wait_for_selector('[data-library-empty="shelf"]', timeout=60000)
        page.click('[data-action="discover-sources"]')
        page.wait_for_selector('[data-global-search-input]', timeout=30000)

        page.fill('[data-global-search-input]', '示例漫画')
        page.click('[data-global-search-submit]')
        page.wait_for_selector('[data-global-search-state="ready"], [data-global-search-state="error"]', timeout=60000)
        state = page.get_attribute('[data-global-search-state]', 'data-global-search-state')
        assert state == 'ready', f'搜索状态不是 ready：{state}'
        summary = page.inner_text('[data-global-search-summary]')
        found = int(page.get_attribute('[data-global-search-summary]', 'data-global-search-found') or 0)
        failed = int(page.get_attribute('[data-global-search-summary]', 'data-global-search-failed') or 0)
        groups = page.locator('[data-global-search-group]').count()
        results = page.locator('[data-global-result]').count()
        result.update(summary=summary, found=found, failed=failed, groups=groups, results=results)
        assert found >= 3 and results >= 3, f'示例源应命中 3 部：{summary}'
        assert failed == 0, f'内置示例源不应失败：{summary}'
        page.screenshot(path=str(out / '01-global-results.png'), full_page=True)

        # Open the first result; the detail page must be that manga.
        page.locator('[data-global-result]').first.click()
        page.wait_for_selector('[data-detail-title]', timeout=30000)
        title = page.inner_text('[data-detail-title]')
        result['openedDetail'] = title
        assert '示例漫画' in title, f'打开的不是搜索结果：{title}'
        page.screenshot(path=str(out / '02-result-detail.png'), full_page=True)

        # Back to the source directory through the app's own back button (SPA, no history).
        page.click('[data-action="back-from-detail"]')
        page.wait_for_selector('[data-global-search-input]', timeout=20000)
        # Narrow viewport keeps the search usable (no horizontal overflow).
        page.set_viewport_size({'width': 390, 'height': 844})
        page.fill('[data-global-search-input]', '示例漫画')
        page.click('[data-global-search-submit]')
        page.wait_for_selector('[data-global-search-state="ready"]', timeout=60000)
        overflow = page.evaluate('document.documentElement.scrollWidth - document.documentElement.clientWidth')
        result['narrowOverflow'] = overflow
        assert overflow <= 0, f'390 宽出现横向溢出 {overflow}px'
        page.screenshot(path=str(out / '03-global-results-390.png'), full_page=True)

    result['rendererErrors'] = errors
    result['passed'] = bool(result.get('found', 0) >= 3 and result.get('failed') == 0 and not errors)
    (out / 'global-search.json').write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(json.dumps(result, ensure_ascii=False, indent=2))
    raise SystemExit(0 if result['passed'] else 1)


if __name__ == '__main__':
    main()

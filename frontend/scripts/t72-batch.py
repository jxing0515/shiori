"""T72: shelf multi-select through the packaged UI (built-in example source, offline).

  python -B -X utf8 frontend/scripts/t72-batch.py \
    --package build/release/Shiori --out docs/evidence/t72/batch

Seeds two example manga through the engine API, then uses the UI: select -> all -> mark read,
then select -> all -> remove with confirmation. Asserts the shelf and unread count afterwards.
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
    parent = ROOT / 'build/t72-run'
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


SEED = """async (urls) => {
  const info = await window.shiori.engine.info()
  const out = []
  for (const url of urls) {
    const r = await fetch(info.baseUrl + '/api/library', {
      method: 'POST',
      headers: { Authorization: 'Bearer ' + info.token, 'Content-Type': 'application/json' },
      body: JSON.stringify({ sourceId: '1', url }),
    })
    out.push(r.status)
  }
  return out
}"""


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
        result['seedStatus'] = page.evaluate(SEED, ['fixture://manga/1', 'fixture://manga/2'])
        page.click('[data-action="refresh-library"]')
        page.wait_for_selector('[data-manga-id]', timeout=30000)
        page.wait_for_function("document.querySelectorAll('[data-manga-id]').length >= 2", timeout=30000)
        result['cardsBefore'] = page.locator('[data-manga-id]').count()

        # Select all -> mark read.
        page.click('[data-action="toggle-selection"]')
        page.wait_for_selector('[data-batch-bar]', timeout=10000)
        page.click('[data-action="select-all"]')
        result['selected'] = page.get_attribute('[data-batch-bar]', 'data-batch-count')
        page.screenshot(path=str(out / '01-selection.png'), full_page=True)
        page.click('[data-action="batch-mark-read"]')
        page.wait_for_selector('[data-batch-bar]', state='detached', timeout=60000)
        page.wait_for_function("document.querySelector('.shelf-meta')?.textContent.includes('0 话未读')", timeout=30000)
        result['unreadAfterMarkRead'] = page.inner_text('.shelf-meta')
        page.screenshot(path=str(out / '02-marked-read.png'), full_page=True)

        # Select all -> remove (two-step confirmation).
        page.click('[data-action="toggle-selection"]')
        page.wait_for_selector('[data-batch-bar]', timeout=10000)
        page.click('[data-action="select-all"]')
        page.click('[data-action="batch-remove"]')
        page.wait_for_selector('[data-action="batch-remove-confirm"]', timeout=10000)
        page.click('[data-action="batch-remove-confirm"]')
        page.wait_for_selector('[data-library-empty="shelf"]', timeout=60000)
        result['libraryAfterRemove'] = page.get_attribute('[data-library-state]', 'data-library-state')
        page.screenshot(path=str(out / '03-after-remove.png'), full_page=True)

    result['rendererErrors'] = errors
    result['passed'] = (result.get('cardsBefore') == 2
                        and result.get('selected') == '2'
                        and '0 话未读' in result.get('unreadAfterMarkRead', '')
                        and result.get('libraryAfterRemove') == 'empty'
                        and not errors)
    (out / 'batch.json').write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(json.dumps(result, ensure_ascii=False, indent=2))
    raise SystemExit(0 if result['passed'] else 1)


if __name__ == '__main__':
    main()

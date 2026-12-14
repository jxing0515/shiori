"""T75: in-app shelf action menu (offline fixture, packaged build).

  python -B -X utf8 frontend/scripts/t75-shelf-actions.py \
    --package build/release/Shiori --out docs/evidence/t75/shelf-actions

Seeds one manga and one category, then uses the menu: download unread, mark read, toggle category,
remove from shelf. Every effect is read back from the engine.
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

from playwright.sync_api import expect, sync_playwright

ROOT = Path(__file__).resolve().parents[2]


@contextmanager
def app(args):
    parent = ROOT / 'build/t75-run'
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


ENGINE = """async ([action, arg]) => {
  const info = await window.shiori.engine.info()
  const headers = { Authorization: 'Bearer ' + info.token, 'Content-Type': 'application/json' }
  const call = async (path, method = 'GET', body) => {
    const r = await fetch(info.baseUrl + path, { method, headers, body: body ? JSON.stringify(body) : undefined })
    return { status: r.status, body: await r.json() }
  }
  if (action === 'seed') {
    await call('/api/library', 'POST', { sourceId: '1', url: 'fixture://manga/1' })
    const category = await call('/api/categories', 'POST', { name: '测试分类' })
    return { categoryId: category.body.category.id }
  }
  if (action === 'membership') {
    return (await call('/api/library/' + encodeURIComponent('1/fixture://manga/1') + '/categories')).body.categoryIds
  }
  if (action === 'downloads') {
    return (await call('/api/downloads')).body
  }
  if (action === 'library') {
    return (await call('/api/library')).body
  }
  return null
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
        seeded = page.evaluate(ENGINE, ['seed', None])
        category_id = seeded['categoryId']
        result['categoryId'] = category_id
        page.click('[data-action="refresh-library"]')
        page.wait_for_selector('[data-action="shelf-actions"]', timeout=30000)

        # Download unread chapters from the menu.
        page.click('[data-action="shelf-actions"]')
        page.wait_for_selector('[data-shelf-actions]', timeout=10000)
        page.screenshot(path=str(out / '01-menu.png'), full_page=True)
        page.click('[data-action="shelf-download-unread"]')
        page.wait_for_selector('[data-shelf-actions]', state='detached', timeout=30000)
        page.wait_for_timeout(800)
        downloads = page.evaluate(ENGINE, ['downloads', None])
        result['downloadTotal'] = downloads['total']
        assert downloads['total'] >= 1, f'下载未排队：{downloads}'

        # Mark read.
        page.click('[data-action="shelf-actions"]')
        page.wait_for_selector('[data-shelf-actions]', timeout=10000)
        page.click('[data-action="shelf-mark-read"]')
        page.wait_for_selector('[data-shelf-actions]', state='detached', timeout=30000)
        page.wait_for_selector('.shelf-meta:has-text("0 话未读")', timeout=30000)
        result['shelfMeta'] = page.inner_text('.shelf-meta')

        # Toggle category membership (added, then verified through the API).
        page.click('[data-action="shelf-actions"]')
        page.wait_for_selector('[data-shelf-actions]', timeout=10000)
        page.wait_for_selector(f'[data-shelf-category="{category_id}"]', timeout=10000)
        page.click(f'[data-shelf-category="{category_id}"]')
        page.wait_for_selector('[data-shelf-actions]', state='detached', timeout=30000)
        page.wait_for_timeout(500)
        result['membership'] = page.evaluate(ENGINE, ['membership', None])
        assert category_id in result['membership'], f'分类未写入：{result["membership"]}'

        # Remove from shelf (two-step).
        page.click('[data-action="shelf-actions"]')
        page.wait_for_selector('[data-shelf-actions]', timeout=10000)
        page.click('[data-action="shelf-remove"]')
        page.click('[data-action="shelf-remove-confirm"]')
        page.wait_for_selector('[data-library-empty="shelf"]', timeout=30000)
        result['libraryAfterRemove'] = page.evaluate(ENGINE, ['library', None])['total']
        page.screenshot(path=str(out / '02-after-remove.png'), full_page=True)

    result['rendererErrors'] = errors
    result['passed'] = (result.get('downloadTotal', 0) >= 1
                        and '0 话未读' in result.get('shelfMeta', '')
                        and category_id in result.get('membership', [])
                        and result.get('libraryAfterRemove') == 0
                        and not errors)
    (out / 'shelf-actions.json').write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(json.dumps(result, ensure_ascii=False, indent=2))
    raise SystemExit(0 if result['passed'] else 1)


if __name__ == '__main__':
    main()

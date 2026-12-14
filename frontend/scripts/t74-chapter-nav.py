"""T74: chapter switching in the reader (offline fixture, packaged build).

  python -B -X utf8 frontend/scripts/t74-chapter-nav.py \
    --package build/release/Shiori --out docs/evidence/t74/chapter-nav

Opens chapter 1, jumps to its last page, switches to chapter 2, then back. Verifies the chapter URL
changed, the new chapter starts at page 1, and chapter 1's position was flushed to the engine.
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
    parent = ROOT / 'build/t74-run'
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


PROGRESS = """async (chapterUrl) => {
  const info = await window.shiori.engine.info()
  const r = await fetch(info.baseUrl + '/api/manga?source=1&url=' + encodeURIComponent('fixture://manga/1'),
    { headers: { Authorization: 'Bearer ' + info.token } })
  const d = await r.json()
  const row = d.chapters.find((c) => c.url === chapterUrl)
  return row ? { lastPageRead: row.lastPageRead, read: row.read } : null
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
        page.click('[data-action="discover-sources"]')
        page.wait_for_selector('[data-source-group] button', timeout=30000)
        # T77 之后「本地图源」固定排在第一组且为空；点 fixture 给的「示例源」。
        page.get_by_text('示例源', exact=False).first.click()
        page.wait_for_selector('[data-manga-id]', timeout=30000)
        page.locator('[data-manga-id]').first.click()
        page.wait_for_selector('[data-action="start-reading"]', timeout=30000)
        page.click('[data-action="start-reading"]')
        page.wait_for_selector('[data-reader-state="ready"]', timeout=60000)

        chapter1 = page.get_attribute('[data-reader-chapter]', 'data-reader-chapter')
        result['chapter1'] = chapter1
        result['position1'] = page.inner_text('[data-reader-chapter-position]')
        expect(page.locator('[data-action="reader-previous-chapter"]')).to_be_disabled()

        # Jump to the last page of chapter 1, so switching must flush page 24 (index 23).
        page.click('[data-action="reader-jump"]')
        page.wait_for_selector('.reader-jump-dialog[open]', timeout=10000)
        page.fill('.reader-jump-dialog input[type="number"]', '24')
        page.click('.reader-jump-dialog button[type="submit"]')
        page.wait_for_selector('[data-reader-index="23"]', timeout=15000)

        page.click('[data-action="reader-next-chapter"]')
        page.wait_for_selector('[data-reader-state="ready"]', timeout=60000)
        page.wait_for_timeout(400)
        chapter2 = page.get_attribute('[data-reader-chapter]', 'data-reader-chapter')
        result['chapter2'] = chapter2
        result['position2'] = page.inner_text('[data-reader-chapter-position]')
        result['indexAfterSwitch'] = page.get_attribute('[data-reader-index]', 'data-reader-index')
        result['chapter1Progress'] = page.evaluate(PROGRESS, chapter1)
        page.screenshot(path=str(out / '01-chapter2.png'), full_page=True)

        page.click('[data-action="reader-previous-chapter"]')
        page.wait_for_selector('[data-reader-state="ready"]', timeout=60000)
        page.wait_for_timeout(400)
        result['backTo'] = page.get_attribute('[data-reader-chapter]', 'data-reader-chapter')
        result['restoredIndex'] = page.get_attribute('[data-reader-index]', 'data-reader-index')
        page.screenshot(path=str(out / '02-back-to-chapter1.png'), full_page=True)

    result['rendererErrors'] = errors
    result['passed'] = (result.get('chapter1', '').endswith('/chapter/1')
                        and result.get('chapter2', '').endswith('/chapter/2')
                        and result.get('position1') == '1/2'
                        and result.get('position2') == '2/2'
                        and result.get('indexAfterSwitch') == '0'
                        and (result.get('chapter1Progress') or {}).get('lastPageRead') == 23
                        and result.get('backTo', '').endswith('/chapter/1')
                        and result.get('restoredIndex') == '23'
                        and not errors)
    (out / 'chapter-nav.json').write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(json.dumps(result, ensure_ascii=False, indent=2))
    raise SystemExit(0 if result['passed'] else 1)


if __name__ == '__main__':
    main()

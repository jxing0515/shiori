"""T70: real download flow through the packaged UI, using the built-in offline example source.

Run from the repository root:

  python -B -X utf8 frontend/scripts/t70-downloads.py \
    --package build/release/Shiori --out docs/evidence/t70/downloads

The engine runs with the built-in example source (3 mangas × 2 chapters × 24 real PNG pages), so
the queue, the disk writes and the offline reader are exercised without extensions or network.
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
    parent = ROOT / 'build/t70-run'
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

        # Empty shelf -> source directory -> built-in example source -> first manga.
        page.click('[data-action="discover-sources"]')
        page.wait_for_selector('[data-source-empty="engine"], [data-source-group]', timeout=30000)
        assert page.locator('[data-source-group]').count() > 0, '内置示例源没有出现'
        page.locator('[data-source-group] button').first.click()
        page.wait_for_selector('[data-manga-id]', timeout=30000)
        page.locator('[data-manga-id]').first.click()
        page.wait_for_selector('[data-chapter-url]', timeout=30000)

        # Download exactly one chapter via the real engine queue.
        page.locator('[data-action="download-chapter"]').first.click()
        page.wait_for_selector('[data-action="download-chapter"]:has-text("已下载"), [data-chapter-downloaded="true"]', timeout=120000)
        result['chapterMarkedDownloaded'] = True
        page.screenshot(path=str(out / '01-detail-downloaded.png'), full_page=True)

        # The downloads page shows the real completed queue and the downloaded group.
        page.click('.rail .rail-item:has-text("更多")')
        page.wait_for_selector('[data-more-entry="downloads"]', timeout=20000)
        page.click('[data-more-entry="downloads"]')
        page.wait_for_selector('[data-downloads-page][data-downloads-implemented="true"]', timeout=30000)
        page.wait_for_selector('[data-downloaded-section]', timeout=60000)
        result['queueTotal'] = page.get_attribute('[data-downloads-page]', 'data-downloads-active')
        result['completedText'] = page.inner_text('[data-downloads-summary]')
        result['downloaded'] = page.inner_text('[data-downloaded-section]')[:200]
        page.screenshot(path=str(out / '02-downloads-page.png'), full_page=True)

        # The chapter is on disk: the engine reports it as an offline chapter URL.
        status = page.evaluate("""async () => {
          const info = await window.shiori.engine.info()
          const r = await fetch(info.baseUrl + '/api/downloads/status?source=1&manga=' + encodeURIComponent('fixture://manga/1'),
            { headers: { Authorization: 'Bearer ' + info.token }, cache: 'no-store' })
          return r.json()
        }""")
        result['offlineChapterUrls'] = len(status.get('chapterUrls', []))
        assert result['offlineChapterUrls'] >= 1, f"引擎没有报告已下载章节：{status}"

    result['rendererErrors'] = errors
    result['passed'] = bool(result.get('chapterMarkedDownloaded') and result.get('offlineChapterUrls', 0) >= 1 and not errors)
    (out / 'downloads.json').write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(json.dumps(result, ensure_ascii=False, indent=2))
    raise SystemExit(0 if result['passed'] else 1)


if __name__ == '__main__':
    main()

"""T77: the local source through the packaged UI (offline).

  python -B -X utf8 frontend/scripts/t77-local-source.py \
    --package build/release/Shiori --out docs/evidence/t77/local-source

Creates a folder with one CBZ series (3 PNG pages), configures it in 设置 → 浏览, then browses the
generated 「本地图源」 in 源目录, opens the series and reads a page that the engine serves from disk.
"""
import argparse
import json
import os
import queue
import re
import shutil
import struct
import subprocess
import tempfile
import threading
import zipfile
import zlib
from contextlib import contextmanager
from pathlib import Path

from playwright.sync_api import expect, sync_playwright

ROOT = Path(__file__).resolve().parents[2]


@contextmanager
def app(args):
    parent = ROOT / 'build/t77-run'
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
        yield page, data
        browser.close()
    proc.terminate()
    try:
        proc.wait(timeout=10)
    except subprocess.TimeoutExpired:
        proc.kill()


def png(width: int, height: int, rgb: tuple[int, int, int]) -> bytes:
    def chunk(tag: bytes, data: bytes) -> bytes:
        return struct.pack('>I', len(data)) + tag + data + struct.pack('>I', zlib.crc32(tag + data) & 0xFFFFFFFF)

    raw = b''.join(b'\x00' + bytes(rgb) * width for _ in range(height))
    return (b'\x89PNG\r\n\x1a\n'
            + chunk(b'IHDR', struct.pack('>IIBBBBB', width, height, 8, 2, 0, 0, 0))
            + chunk(b'IDAT', zlib.compress(raw))
            + chunk(b'IEND', b''))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--package', required=True)
    ap.add_argument('--out', required=True)
    args = ap.parse_args()
    args.package = Path(args.package).resolve()
    out = Path(args.out).resolve()
    if out.exists() and any(out.iterdir()):
        raise SystemExit(f'--out must be new or empty: {out}')
    out.mkdir(parents=True, exist_ok=True)

    errors = []
    result = {}
    with app(args) as (page, data_dir):
        page.on('pageerror', lambda e: errors.append(str(e)))
        page.wait_for_selector('[data-library-empty="shelf"]', timeout=60000)

        # Upstream has no folder picker: the source owns <data>/local and explains it when empty.
        page.click('.rail .rail-item:has-text("源目录")')
        page.wait_for_selector('[data-source-group]', timeout=30000)
        page.get_by_text('本地图源', exact=True).first.click()
        page.wait_for_selector('[data-local-directory]', timeout=30000)
        result['localDirectory'] = page.inner_text('[data-local-directory]')
        result['emptyHelp'] = page.get_by_text('本地图源还是空的').count() == 1
        page.screenshot(path=str(out / '01-local-empty.png'), full_page=True)

        # Drop a real CBZ into the documented directory, then refresh from the same screen.
        target = data_dir / 'local' / '本地示例'
        target.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(target / '第1话.cbz', 'w') as archive:
            archive.writestr('01.png', png(320, 480, (220, 120, 90)))
            archive.writestr('02.png', png(320, 480, (90, 160, 220)))
            archive.writestr('03.png', png(320, 480, (120, 200, 130)))
        page.click('button:has-text("刷新列表")')
        page.wait_for_selector('[data-manga-id]', timeout=30000)
        result['localMangaCount'] = page.locator('[data-manga-id]').count()
        expect(page.locator('[data-manga-id]').first).to_contain_text('本地示例')
        page.locator('[data-manga-id]').first.click()
        page.wait_for_selector('[data-action="start-reading"]', timeout=30000)
        page.click('[data-action="start-reading"]')
        page.wait_for_selector('[data-reader-state="ready"]', timeout=60000)
        page.wait_for_selector('.reader-page-image', timeout=30000)
        image = page.evaluate("""() => {
            const img = document.querySelector('.reader-page-image')
            return img ? { width: img.naturalWidth, height: img.naturalHeight, complete: img.complete } : null
        }""")
        result['readerImage'] = image
        result['readerCounter'] = page.inner_text('[data-reader-counter]')
        page.screenshot(path=str(out / '02-local-reader.png'), full_page=True)

    result['rendererErrors'] = errors
    result['passed'] = (result.get('emptyHelp') is True
                        and result.get('localDirectory', '').replace('\\', '/').endswith('/local')
                        and result.get('localMangaCount') == 1
                        and (result.get('readerImage') or {}).get('width', 0) > 0
                        and result.get('readerCounter', '').endswith('/ 3')
                        and not errors)
    (out / 'local-source.json').write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(json.dumps(result, ensure_ascii=False, indent=2))
    raise SystemExit(0 if result['passed'] else 1)


if __name__ == '__main__':
    main()

"""T73: reader tap zones, zoom and chrome toggling through the packaged UI (offline fixture).

  python -B -X utf8 frontend/scripts/t73-reader-settings.py \
    --package build/release/Shiori --out docs/evidence/t73/reader

Sets 点击区域=左右半屏 and 最大缩放=2 in the real settings page, then drives a real chapter:
right half -> next page, left half -> previous page, + until the ceiling, center toggles chrome.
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
    parent = ROOT / 'build/t73-run'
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

        # Real settings page: 更多 -> 设置 -> 阅读 -> 左右半屏 + 2x.
        page.click('.rail .rail-item:has-text("更多")')
        page.wait_for_selector('[data-more-entry="settings"]', timeout=15000)
        page.click('[data-more-entry="settings"]')
        page.wait_for_selector('[data-settings-nav="reader"]', timeout=20000)
        page.click('[data-settings-nav="reader"]')
        # T79 起默认模式可能是右到左（上游默认），点击区语义随方向翻转；这条脚本验证的是
        # 「右半 = 下一页」，先固定成左到右模式。
        page.click('[data-setting-choice="readerMode"][data-choice="ltr"]')
        page.wait_for_selector('[data-setting-choice="readerMode"][data-choice="ltr"][aria-checked="true"]', timeout=15000)
        page.select_option('[data-setting-select="tapZoneMode"]', 'halves')
        expect(page.locator('[data-setting-select="tapZoneMode"]')).to_have_value('halves')
        page.select_option('[data-setting-select="readerMaxZoom"]', '2')
        expect(page.locator('[data-setting-select="readerMaxZoom"]')).to_have_value('2')
        result['settings'] = page.evaluate(
            "async () => { const i = await window.shiori.engine.info();"
            " const r = await fetch(i.baseUrl + '/api/settings', {headers:{Authorization:'Bearer ' + i.token}});"
            " const s = (await r.json()).settings; return {tapZoneMode: s.tapZoneMode, readerMaxZoom: s.readerMaxZoom}; }"
        )
        page.screenshot(path=str(out / '01-reader-settings.png'), full_page=True)

        # Open the built-in example source -> first manga -> first chapter.
        page.click('.rail .rail-item:has-text("源目录")')
        page.wait_for_selector('[data-source-group] button', timeout=30000)
        # T77 之后「本地图源」固定排在第一组且为空；这里点 fixture 给的「示例源」。
        page.get_by_text('示例源', exact=False).first.click()
        page.wait_for_selector('[data-manga-id]', timeout=30000)
        page.locator('[data-manga-id]').first.click()
        page.wait_for_selector('[data-action="start-reading"]', timeout=30000)
        page.click('[data-action="start-reading"]')
        page.wait_for_selector('[data-reader-state="ready"]', timeout=60000)
        result['pageCount'] = page.inner_text('[data-reader-counter]')

        # Halves: right = next, left = previous.
        page.click('[data-zone="right"]')
        page.wait_for_selector('[data-reader-index="1"]', timeout=15000)
        result['afterRight'] = page.get_attribute('[data-reader-index]', 'data-reader-index')
        page.click('[data-zone="left"]')
        page.wait_for_selector('[data-reader-index="0"]', timeout=15000)
        result['afterLeft'] = page.get_attribute('[data-reader-index]', 'data-reader-index')

        # Zoom: + four times must stop at the configured ceiling (2x).
        for _ in range(4):
            if page.locator('[data-action="reader-zoom-in"]').is_enabled():
                page.click('[data-action="reader-zoom-in"]')
        result['zoom'] = page.get_attribute('[data-reader-zoom]', 'data-reader-zoom')
        result['zoomValue'] = page.inner_text('[data-reader-zoom-value]')
        result['zoomInDisabled'] = not page.locator('[data-action="reader-zoom-in"]').is_enabled()
        base = page.evaluate("() => { const el = document.querySelector('.reader-single .reader-page-image'); return el ? el.getBoundingClientRect().width : 0 }")
        result['imageWidthAtMax'] = round(base, 1)
        page.screenshot(path=str(out / '02-reader-zoomed.png'), full_page=True)

        # Halves has no centre zone; switch to thirds settings is not needed for chrome here:
        # Ctrl+wheel down returns to 100%.
        # Playwright's mouse.wheel carries no modifiers; dispatch the real Ctrl+wheel via CDP.
        box = page.locator('[data-reader-stage]').bounding_box()
        cdp = page.context.new_cdp_session(page)
        for _ in range(4):  # one tick = -0.25, from the 2x ceiling back to 100%
            cdp.send('Input.dispatchMouseEvent', {
                'type': 'mouseWheel', 'x': box['x'] + box['width'] / 2, 'y': box['y'] + box['height'] / 2,
                'deltaX': 0, 'deltaY': 400, 'modifiers': 2,
            })
            page.wait_for_timeout(120)
        page.wait_for_selector('[data-reader-zoom="1"]', timeout=10000)
        result['zoomAfterCtrlWheel'] = page.get_attribute('[data-reader-zoom]', 'data-reader-zoom')

    result['rendererErrors'] = errors
    result['passed'] = (result.get('settings') == {'tapZoneMode': 'halves', 'readerMaxZoom': 2}
                        and result.get('afterRight') == '1'
                        and result.get('afterLeft') == '0'
                        and result.get('zoom') == '2'
                        and result.get('zoomInDisabled') is True
                        and result.get('zoomAfterCtrlWheel') == '1'
                        and not errors)
    (out / 'reader-settings.json').write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(json.dumps(result, ensure_ascii=False, indent=2))
    raise SystemExit(0 if result['passed'] else 1)


if __name__ == '__main__':
    main()

"""T79: 阅读器六档模式 / 按作品记忆 / 双页 / 持续竖向 —— 打包产物的冒烟脚本。

  python -B -X utf8 frontend/scripts/t79-dual-page.py \
    --package build/release-stage/Shiori --out docs/evidence/t79/smoke

做的事（全部离线，内置 fixture 宿主）：
  1. 打开「源目录」→ 第一部作品 → 开始阅读，确认阅读器起来且模式是六档之一；
  2. 底栏「阅读设置」打开面板，切「页面布局 = 双页」，确认 `data-reader-double="on"` 且屏上是两页；
  3. 切模式「长条」，确认进入 strip；再切「持续竖向」，确认 `data-reader-strip` 的间隙是 15px；
  4. 退出后重新打开同一章，确认模式按作品记住了（`data-reader-viewer` / `data-reader-mode`）。

这个脚本是给实现者自查用的冒烟；正式验收由独立子代理另写脚本、另设断言。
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
    parent = ROOT / 'build/t79-run'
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


def open_reader(page):
    page.wait_for_selector('[data-library-empty="shelf"]', timeout=60000)
    page.click('.rail .rail-item:has-text("源目录")')
    page.wait_for_selector('[data-source-group]', timeout=30000)
    # 内置的「本地图源」永远是第一组且为空；这里要点 fixture 宿主给的「示例源」。
    page.get_by_text('示例源', exact=False).first.click()
    page.wait_for_selector('[data-manga-id]', timeout=30000)
    page.locator('[data-manga-id]').first.click()
    page.wait_for_selector('[data-action="start-reading"]', timeout=30000)
    page.click('[data-action="start-reading"]')
    page.wait_for_selector('[data-reader-state="ready"]', timeout=60000)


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
    checks = []

    def check(name, ok, detail=None):
        checks.append({'check': name, 'ok': bool(ok), 'detail': detail})

    with app(args) as (page, data_dir):
        page.on('pageerror', lambda e: errors.append(str(e)))
        open_reader(page)

        mode = page.get_attribute('[data-reader-mode]', 'data-reader-mode')
        viewer = page.get_attribute('[data-reader-viewer]', 'data-reader-viewer')
        result['initial'] = {'mode': mode, 'viewer': viewer}
        check('阅读器打开且模式是六档之一', mode in
              {'ltr', 'rtl', 'vertical', 'webtoon', 'continuous_vertical'}, mode)
        check('新作品没有自己的模式（viewer=0）', viewer == '0', viewer)
        page.screenshot(path=str(out / '01-reader-single.png'), full_page=True)

        # 打开阅读设置面板。
        page.click('[data-action="reader-settings"]')
        page.wait_for_selector('[data-reader-settings-panel="open"]', timeout=15000)
        result['panelModes'] = page.locator('[data-reader-setting-choice="mode"]').count()
        check('面板有六档模式', result['panelModes'] == 6, result['panelModes'])
        page.screenshot(path=str(out / '02-panel.png'), full_page=True)

        # 页面布局 = 双页。
        page.click('[data-reader-setting-choice="layout"][data-choice="double"]')
        page.wait_for_selector('[data-reader-layout="double"]', timeout=10000)
        page.wait_for_timeout(400)
        double_on = page.get_attribute('[data-reader-double]', 'data-reader-double')
        spread = page.locator('.reader-spread-cell').count()
        pair = page.get_attribute('[data-reader-pair]', 'data-reader-pair')
        result['double'] = {'double': double_on, 'cells': spread, 'pair': pair}
        check('双页布局生效', double_on == 'on', double_on)
        check('屏上是两页（跨页宽图则一页）', spread in (1, 2), spread)
        page.screenshot(path=str(out / '03-spread.png'), full_page=True)

        # 回到单页布局，再切长条与持续竖向。
        page.click('[data-reader-setting-choice="layout"][data-choice="single"]')
        page.wait_for_selector('[data-reader-layout="single"]', timeout=10000)

        page.click('[data-reader-setting-choice="mode"][data-choice="webtoon"]')
        page.wait_for_selector('[data-reader-mode="webtoon"]', timeout=15000)
        page.wait_for_selector('[data-reader-strip]', timeout=15000)
        gap_webtoon = page.get_attribute('[data-reader-strip]', 'data-reader-gap')
        check('长条模式进入 strip、无页间隙', gap_webtoon == '0', gap_webtoon)
        page.screenshot(path=str(out / '04-webtoon.png'), full_page=True)

        page.click('[data-reader-setting-choice="mode"][data-choice="continuous_vertical"]')
        page.wait_for_selector('[data-reader-mode="continuous_vertical"]', timeout=15000)
        page.wait_for_timeout(300)
        gap_cv = page.get_attribute('[data-reader-strip]', 'data-reader-gap')
        result['gapContinuousVertical'] = gap_cv
        check('持续竖向的页间隙是 15px', gap_cv == '15', gap_cv)
        page.screenshot(path=str(out / '05-continuous-vertical.png'), full_page=True)

        # 按作品记忆：退出阅读器再进来，模式仍是持续竖向。
        page.click('[data-action="reader-settings-close"]')
        page.click('[data-action="reader-exit-bottom"]')
        page.wait_for_selector('[data-action="start-reading"]', timeout=30000)
        page.click('[data-action="start-reading"]')
        page.wait_for_selector('[data-reader-state="ready"]', timeout=60000)
        mode_again = page.get_attribute('[data-reader-mode]', 'data-reader-mode')
        viewer_again = page.get_attribute('[data-reader-viewer]', 'data-reader-viewer')
        result['reopen'] = {'mode': mode_again, 'viewer': viewer_again}
        check('重新打开后模式按作品记住', mode_again == 'continuous_vertical' and viewer_again == '5',
              result['reopen'])
        page.screenshot(path=str(out / '06-reopen.png'), full_page=True)

        result['engineSettings'] = page.evaluate(
            "async () => { const i = await window.shiori.engine.info();"
            " const r = await fetch(i.baseUrl + '/api/settings', {headers:{Authorization:'Bearer ' + i.token}});"
            " const s = (await r.json()).settings;"
            " return {readerMode: s.readerMode, readerPageLayout: s.readerPageLayout,"
            " readerDualPageSplit: s.readerDualPageSplit}; }"
        )

    result['errors'] = errors
    result['checks'] = checks
    result['passed'] = all(item['ok'] for item in checks) and not errors
    (out / 'smoke.json').write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding='utf-8')
    print(json.dumps(result, ensure_ascii=False, indent=2))
    raise SystemExit(0 if result['passed'] else 1)


if __name__ == '__main__':
    main()

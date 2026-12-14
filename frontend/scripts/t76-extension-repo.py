"""T76: install an extension from a loopback repository through the packaged UI (native host).

  python -B -X utf8 frontend/scripts/t76-extension-repo.py \
    --package build/release/Shiori --apk "$env:LOCALAPPDATA/Tachidesk/extensions/base(6)-v1.6.76.jar" \
    --out docs/evidence/t76/extension-repo

Serves index.min.json + the real extension jar from a local HTTP server, then uses the real扩展 page:
read the repository, install the entry, and verify the host lists it and the engine exposes its sources.
No external network is involved.
"""
import argparse
import functools
import http.server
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
def app(args, repo_dir, extensions_dir):
    parent = ROOT / 'build/t76-run'
    parent.mkdir(parents=True, exist_ok=True)
    run = Path(tempfile.mkdtemp(dir=parent, prefix='run-'))
    shell, data, home, tmp = (run / name for name in ('desktop-shell', 'data', 'home', 'temp'))
    for d in (shell, data, home / 'AppData/Local', home / 'AppData/Roaming', tmp, run / 'frontend/dist'):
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
        NO_PROXY='127.0.0.1,localhost', SHIORI_JAVA=str(pkg / 'runtime/bin/java.exe'),
        SHIORI_ENGINE_DATA_DIR=str(data), SHIORI_ENGINE_LIB_DIR=str(pkg / 'engine/lib'),
        SHIORI_HOST_DIST=str(pkg / 'host'), SHIORI_SKIP_ENGINE_BUILD='1',
        SHIORI_CONTENT_WIDTH='1160', SHIORI_CONTENT_HEIGHT='780',
        JAVA_TOOL_OPTIONS=f'"-Duser.home={home}" "-Djava.io.tmpdir={tmp}" '
                          f'"-Dshiori.extensionsDir={extensions_dir}" -XX:-UsePerfData',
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
    ws = ready.get(timeout=90)
    assert ws, 'Electron exited before exposing a debugging endpoint'
    with sync_playwright() as pw:
        browser = pw.chromium.connect_over_cdp(ws)
        ctx = browser.contexts[0]
        page = ctx.pages[0] if ctx.pages else ctx.wait_for_event('page', timeout=60000)
        page.set_default_timeout(30000)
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
    ap.add_argument('--apk', required=True, help='real extension .jar/.apk served by the loopback repo')
    ap.add_argument('--out', required=True)
    args = ap.parse_args()
    args.package = Path(args.package).resolve()
    apk = Path(args.apk).resolve()
    assert apk.exists(), apk
    out = Path(args.out)
    if out.exists() and any(out.iterdir()):
        raise SystemExit(f'--out must be new or empty: {out}')
    out.mkdir(parents=True, exist_ok=True)

    repo_dir = out / 'repo'
    repo_dir.mkdir()
    # Upstream naming convention: the host derives the package/version from this name when the jar
    # has no Tachiyomi manifest metadata (the engine keeps the served name for that reason).
    jar_name = 'tachiyomi-all.komga-v1.6.76.jar'
    shutil.copyfile(apk, repo_dir / jar_name)
    index = {
        'name': 'Loopback Repo',
        'extensionList': {'extensions': [{
            'name': 'Komga',
            'pkg': 'eu.kanade.tachiyomi.extension.all.komga',
            'apk': jar_name,
            'version': '1.6.76',
            'code': 10676,
            'lang': 'all',
        }]},
    }
    (repo_dir / 'index.min.json').write_text(json.dumps(index, ensure_ascii=False), encoding='utf-8')

    handler = functools.partial(http.server.SimpleHTTPRequestHandler, directory=str(repo_dir))
    handler.log_message = lambda *a, **k: None
    server = http.server.ThreadingHTTPServer(('127.0.0.1', 0), handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    repo_url = f'http://127.0.0.1:{server.server_address[1]}/index.min.json'

    extensions_dir = (out / 'extensions').resolve()
    extensions_dir.mkdir(exist_ok=True)
    errors = []
    result = {'repoUrl': repo_url}
    try:
        with app(args, repo_dir, extensions_dir) as page:
            page.on('pageerror', lambda e: errors.append(str(e)))
            page.wait_for_selector('[data-library-empty="shelf"], [data-manga-id]', timeout=180000)
            page.click('.rail .rail-item:has-text("更多")')
            page.wait_for_selector('[data-more-entry="extensions"]', timeout=30000)
            page.click('[data-more-entry="extensions"]')
            page.wait_for_selector('[data-extensions-page]', timeout=60000)
            page.fill('[data-repository-url]', repo_url)
            page.click('[data-action="repository-load"]')
            page.wait_for_selector('[data-repository-entry]', timeout=60000)
            result['repoEntries'] = page.locator('[data-repository-entry]').count()
            page.screenshot(path=str(out / '01-repository.png'), full_page=True)

            page.click('[data-action="repository-install"]')
            try:
                page.wait_for_selector('[data-extensions-count="1"]', timeout=180000)
            except Exception:
                page.screenshot(path=str(out / '99-install-failed.png'), full_page=True)
                result['debugText'] = page.inner_text('[data-extensions-page]')[:3000]
                result['debugUrl'] = page.url
                raise
            page.wait_for_timeout(1500)
            result['extensionsCount'] = page.get_attribute('[data-extensions-page]', 'data-extensions-count')
            result['sourcesCount'] = page.get_attribute('[data-extensions-page]', 'data-extensions-sources')
            installed_text = page.inner_text('[data-extensions-page]')
            result['listsVersion'] = '1.6.76' in installed_text
            page.screenshot(path=str(out / '02-installed.png'), full_page=True)
    finally:
        server.shutdown()

    result['rendererErrors'] = errors
    result['passed'] = (result.get('repoEntries') == 1
                        and result.get('extensionsCount') == '1'
                        and int(result.get('sourcesCount') or 0) >= 3
                        and result.get('listsVersion') is True
                        and not errors)
    (out / 'extension-repo.json').write_text(json.dumps(result, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print(json.dumps(result, ensure_ascii=False, indent=2))
    raise SystemExit(0 if result['passed'] else 1)


if __name__ == '__main__':
    main()

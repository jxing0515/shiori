"""T67: exercise the built React UI with a disposable browser, no JVM, ports or live data.

After `npm run build`, run `python -B scripts/t67-source-settings.py` from frontend.
Requires Python Playwright; on Windows uses installed Edge. SHIORI_T67_BROWSER_CHANNEL
may select another installed Chromium channel. All page/engine requests are intercepted.
"""
import base64
import os
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

from playwright.sync_api import expect, sync_playwright

DIST = Path(__file__).resolve().parents[1] / 'dist'
ORIGIN = 'https://shiori-ui.invalid'  # secure context for disabling service workers
A, B = '9007199254740992', '9007199254740993'  # same JavaScript Number, different source IDs
NAMES = {A: 'Fixture', B: 'Fixture (2)'}
ADDRESS = 'http://example.invalid/test-library'
OLD_PASSWORD, API_KEY, NEW_PASSWORD, REJECTED = ('fake-secret-' + part for part in ('old', 'api', 'new', 'rejected'))
PNG = base64.b64decode('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==')


def main():
    prefs = {sid: {'address': '', 'opaque': OLD_PASSWORD, 'myApiKey': API_KEY} for sid in NAMES}
    writes, covers, unexpected, deferred = [], [], [], []
    sources = [dict(id=sid, name=name, lang='all', extension='fixture.ext', supportsLatest=True, iconUrl=None) for sid, name in NAMES.items()]
    assets = {'/assets/' + p.name: p for p in (DIST / 'assets').iterdir() if p.is_file()}
    # Like the shell, grant fetch only to the engine origin; here that origin exists only in Playwright.
    html = (DIST / 'index.html').read_text(encoding='utf-8').replace('connect-src &#39;none&#39;', 'connect-src &#39;self&#39;')

    def screen(sid):
        rows = [dict(key=key, title=title, type='TEXT', enabled=True, visible=True, value=prefs[sid][key],
                     summary='Current: ' + prefs[sid][key], entries=[], values=[], children=[])
                for key, title in [('address', '服务器地址'), ('opaque', 'Password'), ('myApiKey', '自定义字段')]]
        return dict(sourceId=sid, sourceName=NAMES[sid], supported=sid == B, preferences=rows if sid == B else [],
                    readOnlyReason=None if sid == B else 'fixture: settings unavailable', diagnostics=[])

    def respond(route):
        request = route.request
        url = urlsplit(request.url)
        path, query = url.path, parse_qs(url.query)
        if f'{url.scheme}://{url.netloc}' != ORIGIN:
            unexpected.append('foreign origin')
            return route.abort()
        if path == '/':
            return route.fulfill(content_type='text/html; charset=utf-8', body=html)
        if path in assets:
            return route.fulfill(path=assets[path], content_type='text/css' if path.endswith('.css') else 'application/javascript')
        if path == '/favicon.ico':
            return route.fulfill(status=204)
        if path == '/img/cover':
            covers.append((query.get('source'), query.get('token')))
            return route.fulfill(content_type='image/png', body=PNG)
        if request.headers.get('authorization') != 'Bearer renderer-test':
            return route.fulfill(status=401, json={'code': 'test_auth', 'message': 'missing test token'})
        bootstrap = {
            '/api/library': dict(entries=[], total=0, unreadTotal=0), '/api/sources': dict(sources=sources),
            '/api/categories': dict(categories=[], total=0), '/api/sort-tags': dict(tags=[], total=0),
            '/api/settings': dict(settings=dict(themeMode='dark', themePreset='default', librarySort=dict(type='TITLE', ascending=True))),
            '/api/extensions': dict(directory='fixture', total=1, extensions=[dict(packageName='fixture.ext', versionName='1',
                fileName='fixture.jar', displayName='Fixture', lang='all', sourceNames=list(NAMES.values()), sourceIds=list(NAMES),
                isConfigurable=True, loaded=True, loadError=None, iconUrl=None)]),
        }
        if path in bootstrap:
            return route.fulfill(json=bootstrap[path])
        if path == '/api/extensions/preferences':
            if request.method == 'GET':
                return route.fulfill(json=screen(query['source'][0]))
            data = request.post_data_json
            sid, key, value = data['sourceId'], data['key'], data['value']
            writes.append((sid, key))
            if value == 'WAIT_FOR_SWITCH':
                deferred.append(route)
                return
            if sid != B or value == REJECTED:
                return route.fulfill(json=dict(ok=False, code='INVALID_VALUE', message='Rejected: ' + value, preferences=None))
            if value != 'NOT_PERSISTED':  # an HTTP 200 plus ok=true is not readback confirmation
                prefs[sid][key] = value
            return route.fulfill(json=dict(ok=True, code='UPDATED', message='Saved', preferences=screen(sid)))
        parts = path.strip('/').split('/')
        if len(parts) >= 3 and parts[:2] == ['api', 'sources'] and parts[2] in NAMES:
            sid = parts[2]
            if len(parts) == 3:
                return route.fulfill(json=dict(id=sid, displayName=NAMES[sid], isConfigurable=True, supportsLatest=True, lang='all'))
            if parts[3] == 'preferences':
                return route.fulfill(json=screen(sid))
            if parts[3] == 'filters':
                return route.fulfill(json=dict(sourceId=sid, filters=[], unsupportedReason=None))
            if parts[3] == 'browse':
                if prefs[sid]['address'] != ADDRESS:
                    return route.fulfill(status=502, json={'code': 'catalogue_error', 'message': 'Set Address in Settings'})
                return route.fulfill(json=dict(sourceId=sid, page=1, hasNextPage=False, mangas=[dict(sourceId=sid,
                    url='/series/demo', title='Test series', key=sid+'/series/demo', genres=[], categories=[], status='ONGOING',
                    coverPath='/img/cover?source='+sid+'&url=test-cover')]))
        unexpected.append(path)
        return route.fulfill(status=404, json={'code': 'unknown_test_route', 'message': path})

    channel = os.environ.get('SHIORI_T67_BROWSER_CHANNEL', 'msedge' if os.name == 'nt' else None)
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(channel=channel)
        try:
            context = browser.new_context(service_workers='block')
            context.route('**/*', respond)
            context.add_init_script("""window.shiori = {onCommand: () => () => {}, engine: {
                onState: () => () => {}, info: async () => ({status:'ready', baseUrl:location.origin,
                token:'renderer-test', host:'native', port:80, version:'test'})}}""")
            page = context.new_page()
            crashes = []
            page.on('pageerror', lambda error: crashes.append(str(error)))
            page.goto(ORIGIN, wait_until='networkidle')
            page.get_by_role('button', name='源目录', exact=True).click()
            page.locator(f'[data-source-id="{B}"]').click()
            expect(page.locator('[data-browse-error]')).to_contain_text('Set Address in Settings')
            page.locator('[data-action="configure-source"]').click()
            editor = page.locator(f'[data-preference-editor-source="{B}"]')
            expect(editor.locator('[data-ext-pref-rows]')).to_be_visible()
            for key in ('opaque', 'myApiKey'):
                field = editor.locator(f'[data-ext-pref-input="{key}"]')
                expect(field).to_have_attribute('type', 'password')
                expect(field).to_have_value('')
                assert editor.locator(f'[data-ext-pref-key="{key}"]').get_attribute('data-ext-pref-value') is None
            assert OLD_PASSWORD not in page.content() and API_KEY not in page.content()

            def save(key, value, text):
                editor.locator(f'[data-ext-pref-input="{key}"]').fill(value)
                editor.locator(f'[data-ext-pref-save="{key}"]').click()
                expect(editor.locator('[data-ext-pref-readback]')).to_contain_text(text)

            save('opaque', REJECTED, '未保存')
            assert REJECTED not in page.locator('body').inner_text()
            save('opaque', NEW_PASSWORD, '已保存')
            assert NEW_PASSWORD not in page.content()
            save('address', 'NOT_PERSISTED', '回读未确认')
            save('address', ADDRESS, ADDRESS)
            page.locator('[data-action="retry-after-config"]').click()
            expect(page.locator('[data-browse-state]')).to_have_attribute('data-browse-state', 'ready')
            page.wait_for_function("document.querySelector('.cover-img')?.naturalWidth === 1")
            assert covers == [([B], ['renderer-test'])]

            page.locator('[data-action="toggle-source-info"]').click()
            expect(page.locator('[data-source-config-rows]')).to_contain_text('已设置（已隐藏）')
            assert NEW_PASSWORD not in page.content() and API_KEY not in page.content()
            page.locator('[data-action="edit-source-preferences"]').click()
            expect(editor.locator('[data-ext-pref-input="address"]')).to_have_value(ADDRESS)

            page.get_by_role('button', name='更多', exact=True).click()
            page.locator('[data-more-entry="extensions"]').click()
            page.locator('[data-extension-settings="fixture.ext"]').click()
            expect(page.locator(f'[data-preference-editor-source="{A}"] [data-ext-pref-unsupported]')).to_contain_text('fixture: settings unavailable')
            assert not page.locator('[data-ext-pref-input]').count()
            page.locator(f'[data-ext-pref-source="{B}"]').click()
            expect(editor.locator('[data-ext-pref-input="address"]')).to_have_value(ADDRESS)
            editor.locator('[data-ext-pref-input="address"]').fill('WAIT_FOR_SWITCH')
            with page.expect_request(lambda r: r.method == 'PUT'):
                editor.locator('[data-ext-pref-save="address"]').click()
            page.locator(f'[data-ext-pref-source="{A}"]').click()
            expect(page.locator('[data-ext-pref-unsupported]')).to_be_visible()
            assert len(deferred) == 1
            deferred.pop().fulfill(json=dict(ok=True, code='UPDATED', message='Saved', preferences=screen(B)))
            page.wait_for_load_state('networkidle')
            expect(page.locator(f'[data-preference-editor-source="{A}"] [data-ext-pref-unsupported]')).to_be_visible()
            assert not page.locator('[data-ext-pref-readback]').count()
            assert prefs[A]['address'] == '' and writes == [(B, 'opaque'), (B, 'opaque'), (B, 'address'), (B, 'address'), (B, 'address')]
            assert not unexpected and not crashes, (unexpected, crashes)
            print('PASS: source error/info/extension editor; unsupported 200; instance-bound PUT+GET; rejected and mismatched readback; masked secrets; stale completion ignored; browse retry and decoded cover')
        finally:
            browser.close()


if __name__ == '__main__':
    main()

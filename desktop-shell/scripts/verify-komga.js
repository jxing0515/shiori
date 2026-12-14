'use strict';

/**
 * Real Komga v1.6.76 acceptance, Node 18.3+. No Gradle, no UI, no user server/preferences.
 * node desktop-shell/scripts/verify-komga.js (--jar <installed-jar> | --apk <original-apk>) [--package <extracted-Shiori-root>]
 * --apk starts with no extensions and installs the pinned sample through POST /api/extensions/install.
 * --expect-legacy-failure is a separate --jar control for the UNFIXED runtime.
 * Without --package, use the existing dev engine/host distributions. Only code directories are
 * linked; each run gets its own data/, emulated home and temp dir in build/verify-komga-runs/.
 */
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { createHash } = require('node:crypto');
const { parseArgs } = require('node:util');
const { EngineProcess, resolveJava, engineLibDir, hostDistDir, listJars } = require('../engine');
const { startFixture, seriesPath, bookPath, series, book, cover, page } = require('./verify-komga-fixture');

const SHELL = path.resolve(__dirname, '..');
const REPO = path.dirname(SHELL);
const HASHES = {
  jar: '10f6a425b91a77c6e391024067234220e1f0f71b97b1b9dba6b61665cf46b093',
  apk: '4c170d3d4164797c042cde81ececd4e634be4db93369d29e7a3781c799731ef7',
};
// keiyoushi.source.Generated.createSources() passes long IDs to Komga(long); never Number() them.
const IDS = ['4508733312114627536', '8074481155021144106', '5132811728275817394'];
const [primary, secondary, untouched] = IDS;
const keys = ['Address', 'API key', 'Username', 'Password'];
const evidence = (s) => console.log(`[verify-komga] ${s}`);

function sandbox(input, kind, pkg, workParent) {
  assert.equal(path.extname(input).toLowerCase(), `.${kind}`);
  const bytes = fs.readFileSync(input);
  assert.equal(createHash('sha256').update(bytes).digest('hex'), HASHES[kind], `not the pinned Komga v1.6.76 ${kind}`);
  const javaName = process.platform === 'win32' ? 'java.exe' : 'java';
  const java = pkg ? path.join(pkg, 'runtime', 'bin', javaName) : resolveJava().java;
  assert.ok(java && fs.statSync(java).isFile(), 'missing Java runtime (no fallback in package mode)');
  const libs = engineLibDir(REPO, pkg);
  const host = hostDistDir(REPO, pkg).dir;
  assert.ok(listJars(libs).length, `no built engine jars in ${libs}`);
  assert.ok(fs.statSync(path.join(host, 'classpath.txt')).isFile(), `missing host runtime in ${host}`);
  fs.mkdirSync(workParent, { recursive: true });
  const root = fs.mkdtempSync(path.join(workParent, 'run-'));
  const dir = (name) => { const p = path.join(root, name); fs.mkdirSync(p, { recursive: true }); return p; };
  const link = (from, to) => fs.symlinkSync(fs.realpathSync(from), path.join(root, to), process.platform === 'win32' ? 'junction' : 'dir');
  dir('engine');
  link(path.dirname(path.dirname(java)), 'runtime');
  link(libs, 'engine/lib');
  link(host, 'host');
  // Never link/copy real data/. The installer receives only our byte-identical input copy.
  const extensions = dir('data/extensions');
  const apkPath = kind === 'apk' ? path.join(dir('input'), 'base(6).apk') : null;
  fs.writeFileSync(apkPath || path.join(extensions, 'base(6)-v1.6.76.jar'), bytes, { flag: 'wx' });
  if (apkPath) assert.deepEqual(fs.readdirSync(extensions), [], 'APK must start with an empty extensions directory');
  const home = dir('isolated-home');
  const tmp = dir('tmp');
  // SHGetKnownFolderPath validates the canonical Windows layout beneath USERPROFILE;
  // arbitrary 'local'/'config' names fail AppDirs initialization before the jar is loaded.
  const local = dir('isolated-home/AppData/Local');
  const config = dir('isolated-home/AppData/Roaming');
  for (const name of ['_JAVA_OPTIONS', 'JDK_JAVA_OPTIONS', 'SHIORI_DATA_DIR', 'SHIORI_EXTENSIONS_DIR', 'HTTP_PROXY', 'HTTPS_PROXY', 'ALL_PROXY']) delete process.env[name];
  Object.assign(process.env, {
    SHIORI_ENGINE_HOST: 'native', HOME: home, USERPROFILE: home, LOCALAPPDATA: local, APPDATA: config,
    XDG_DATA_HOME: local, XDG_CONFIG_HOME: config, XDG_CACHE_HOME: dir('isolated-home/cache'),
    TMPDIR: tmp, TMP: tmp, TEMP: tmp, NO_PROXY: '127.0.0.1,localhost',
    JAVA_TOOL_OPTIONS: `"-Duser.home=${home}" "-Djava.io.tmpdir=${tmp}" -XX:-UsePerfData`,
  });
  evidence(`runtime=${pkg || 'built development distributions'} ${kind}SHA256=${HASHES[kind]} isolatedRoot=${root}`);
  return { root, apkPath };
}

function flatten(rows) { return rows.flatMap(row => [row, ...flatten(row.children || [])]); }
function rowsOf(screen, expected = keys) {
  assert.equal(screen.supported, true, `real form unsupported: ${String(screen.readOnlyReason || '').split('\n').slice(0, 5).join(' ')}`);
  const fields = new Map(flatten(screen.preferences).map(row => [row.key, row]));
  for (const key of expected) {
    assert.equal(fields.get(key)?.type, 'TEXT', `missing editable text field: ${key}`);
    assert.notEqual(fields.get(key).visible, false, `unexpected hidden field: ${key}`);
  }
  return fields;
}
function fresh(screen) {
  const rows = rowsOf(screen);
  for (const k of keys) assert.ok((rows.get(k).value ?? '') === '', `untouched source has a value for ${k}`);
}

async function verify({ root, apkPath }, mock, legacy) {
  const engine = new EngineProcess({ shellDir: SHELL, userDataDir: root, portableRoot: root });
  let state;
  let stage = '', stageCount = 0, firstEvent = 0;
  function completed() {
    if (!stage) return;
    const events = mock.ledger.slice(firstEvent).map(e => `${e.method} ${e.path}${e.term ? ` [${e.term}]` : ''} -> ${e.status} (${e.auth})`);
    evidence(`OK ${stage}${events.length ? ` | ${events.join('; ')}` : ''}`);
    stage = '';
  }
  function next(label) {
    completed();
    stage = `${++stageCount}. ${label}`;
    firstEvent = mock.ledger.length;
    evidence(`BEGIN ${stage}`);
  }
  // This is exclusively the NEW sandbox's process log, never a real preference file.
  function hostStarts() {
    const text = fs.readFileSync(path.join(root, 'data', 'host', 'host.log'), 'utf8');
    const pids = Array.from(text.matchAll(/^SHIORI_HOST_START pid=(\d+)\b/gm), m => m[1]);
    assert.ok(pids.length, 'missing native host PID evidence');
    return pids;
  }
  async function start() {
    state = await engine.start();
    assert.equal(state.status, 'ready', state.error?.message);
    assert.equal(state.host, 'native');
    assert.equal(state.dataDir, path.join(root, 'data'));
    assert.equal(engine.config.javaSource, 'portable-runtime');
    assert.equal(engine.config.extensionsDir, path.join(root, 'data', 'extensions'));
    evidence(`engine pid=${state.pid} native host ready`);
  }
  function request(route, body, method = body === undefined ? 'GET' : 'PUT') {
    const url = new URL(route, state.baseUrl);
    assert.equal(url.origin, state.baseUrl, 'do not follow an absolute URL out of the engine');
    // Both servers choose free ports. WHATWG fetch can reject a legitimate ephemeral port as
    // "bad port" before a request reaches the engine. Native http never follows redirects.
    return new Promise((resolve, reject) => {
      const req = require('node:http').request(url, { method,
        signal: AbortSignal.timeout(route === '/api/extensions/install' ? 120_000 : 30_000), agent: false,
        headers: { Authorization: `Bearer ${state.token}`,
          ...(body === undefined ? {} : { 'Content-Type': 'application/json' }) } }, async res => {
        try {
          const chunks = [];
          for await (const chunk of res) chunks.push(chunk);
          resolve(new Response(Buffer.concat(chunks), { status: res.statusCode, headers: res.headers }));
        } catch (err) { reject(err); }
      });
      req.once('error', reject);
      req.end(body === undefined ? undefined : JSON.stringify(body));
    });
  }
  async function json(route, body, method) {
    const response = await request(route, body, method);
    const data = await response.json();
    assert.equal(response.status, 200, `${route}: HTTP ${response.status} ${data.code || ''} ${data.message || ''}`);
    return data;
  }
  const prefs = id => json(`/api/sources/${id}/preferences`);
  const browseRoute = (id, order) => `/api/sources/${id}/browse?order=${order}&page=1`;
  async function save(id, key, value) {
    const result = await json('/api/extensions/preferences', { sourceId: id, key, value });
    assert.equal(result.ok, true, `saving ${key}: ${result.code}: ${result.message}`);
    assert.equal(result.code, 'UPDATED');
  }
  async function noAddress(id) {
    const response = await request(browseRoute(id, 'popular'));
    const data = await response.json();
    assert.equal(response.status, 502, `unconfigured browse: ${data.code}`);
    assert.match(data.message, /Set Address in Settings/i);
  }
  function saw(since, realm, method, resource, predicate = () => true) {
    assert.ok(mock.ledger.slice(since).some(e => e.realm === realm && e.method === method &&
      e.resource === resource && e.auth === realm && e.status === 200 && predicate(e)),
    `no authenticated ${realm} ${method} ${resource} since checkpoint`);
  }
  async function browse(id, realm, order = 'popular') {
    const before = mock.ledger.length;
    const list = await json(browseRoute(id, order));
    assert.equal(list.hasNextPage, false);
    assert.equal(list.mangas.length, 1, 'a successful but empty browse is not a pass');
    const item = list.mangas[0];
    assert.equal(item.sourceId, id);
    assert.equal(item.title, series.metadata.title);
    assert.equal(item.url, `${mock.origin}/${realm}${seriesPath}`);
    const sort = order === 'latest' ? 'lastModifiedDate,desc' : 'metadata.titleSort,asc';
    saw(before, realm, 'POST', '/api/v1/series/list', e => new URL(e.path, mock.origin).searchParams.get('sort') === sort);
    evidence(`${realm} ${order} -> ${item.title} (1 authenticated result)`);
    return item;
  }
  async function search(term, expectedCount) {
    const before = mock.ledger.length;
    const qs = new URLSearchParams({ q: term, page: '1' });
    const result = await json(`/api/sources/${primary}/search?${qs}`);
    assert.equal(result.sourceId, primary);
    assert.equal(result.query, term);
    assert.equal(result.mangas.length, expectedCount, `wrong results for ${term}`);
    assert.equal(result.hasNextPage, false);
    if (expectedCount) {
      assert.equal(result.mangas[0].title, series.metadata.title);
      assert.equal(result.mangas[0].url, `${mock.origin}/key${seriesPath}`);
    }
    saw(before, 'key', 'POST', '/api/v1/series/list', e => e.term === term && e.results === expectedCount);
  }
  async function image(route, expected, label) {
    assert.ok(typeof route === 'string' && route.startsWith('/img/'), `${label}: expected engine image route`);
    const res = await request(route);
    if (!res.ok) throw new Error(`${label}: HTTP ${res.status} ${(await res.text()).slice(0, 650)}`);
    assert.match(res.headers.get('content-type') || '', /^image\/png\b/i);
    assert.deepEqual(Buffer.from(await res.arrayBuffer()), expected, `${label}: different bytes from fixture`);
  }
  try {
    next(apkPath ? 'empty native host: install original APK through the real HTTP installer' : 'real native inventory: three IDs from the pinned jar');
    await start();
    if (apkPath) {
      const empty = await json('/api/extensions');
      assert.equal(empty.total, 0, 'an empty native host must not see another installation');
      assert.deepEqual(empty.extensions, []);
      const installed = await json('/api/extensions/install', { path: apkPath }, 'POST');
      assert.equal(installed.ok, true, `APK installer: ${installed.code}: ${installed.message}`);
      assert.equal(installed.code, 'INSTALLED');
      assert.equal(installed.packageName, 'eu.kanade.tachiyomi.extension.all.komga');
      assert.match(installed.versionName || '', /^v?1\.6\.76$/);
      assert.deepEqual([...installed.addedSources].sort(), ['Komga', 'Komga (2)', 'Komga (3)']);
      evidence(`POST /api/extensions/install: ${installed.code} ${installed.packageName} ${installed.versionName} (${installed.addedSources.length} sources)`);
      next('reloaded native inventory: three actual IDs from the APK without restart');
    }
    const inventory = await json('/api/sources');
    assert.deepEqual(inventory.sources.map(s => s.id).sort(), [...IDS].sort(), 'must load only the real three Komga instances');
    const info = await json(`/api/sources/${primary}`);
    if (apkPath) assert.match(info.extensionVersion || '', /^v?1\.6\.76$/);
    else assert.equal(info.extensionVersion, 'v1.6.76');
    assert.equal(info.isConfigurable, true);
    next('unconfigured browse must fail before contacting the service');
    await noAddress(untouched);
    next('read primary source preference screen');
    const first = await prefs(primary);
    if (legacy) {
      next('legacy control: unchanged h2 verifier failure rejects Address writes');
      assert.equal(first.supported, false, 'legacy control requires the original broken host');
      assert.match(first.readOnlyReason || '', /VerifyError/);
      assert.match(first.readOnlyReason || '', /h2\.<clinit>/);
      assert.equal((await json('/api/extensions/preferences', { sourceId: primary, key: 'Address', value: `${mock.origin}/key` })).ok, false);
      assert.equal(mock.ledger.length, 0, 'legacy setup must fail before reaching HTTP');
      completed();
      evidence('LEGACY REPRODUCED: h2.<clinit> VerifyError, Address cannot be saved, zero fixture requests (not a repaired PASS)');
      return;
    }
    next('three independent, initially empty preference screens');
    fresh(first); fresh(await prefs(secondary)); fresh(await prefs(untouched));
    const address = realm => `${mock.origin}/${realm}`;
    const sameEngine = state.pid;
    const sameHosts = hostStarts();
    next('stored wrong API key reaches real POST and is rejected upstream');
    await save(primary, 'Address', address('key'));
    await save(primary, 'API key', mock.wrongKey);
    const wrongStart = mock.ledger.length;
    const denied = await request(browseRoute(primary, 'popular'));
    const deniedBody = await denied.json();
    const basicValue = Buffer.from(`${mock.user}:${mock.password}`).toString('base64');
    const engineReason = `engine HTTP ${denied.status}; code=${deniedBody?.code ?? '(missing)'}; message=${deniedBody?.message ?? '(missing)'}`
      .replaceAll(state.token, '<engine-token>').replaceAll(basicValue, '<test-basic>')
      .replaceAll(mock.key, '<test-key>').replaceAll(mock.wrongKey, '<wrong-test-key>').replaceAll(mock.password, '<test-password>');
    assert.ok(!denied.ok, `wrong credentials unexpectedly accepted; ${engineReason}`);
    assert.ok(deniedBody?.code, `missing engine error code for failed browse; ${engineReason}`);
    assert.ok(mock.ledger.slice(wrongStart).some(e => e.method === 'POST' && e.realm === 'key' &&
      e.resource === '/api/v1/series/list' && e.status === 401 && e.auth === 'wrong-test-key'),
    `no upstream 401 for the specific wrong key; ${engineReason}`);
    next('replace wrong key without restarting; authenticated nonempty browse');
    await save(primary, 'API key', mock.key);
    await browse(primary, 'key');
    assert.equal(engine.snapshot().pid, sameEngine);
    assert.deepEqual(hostStarts(), sameHosts, 'the source host restarted to pick up the corrected key');
    evidence(`credential correction used unchanged engine=${sameEngine} nativeHost=${sameHosts.at(-1)}`);
    next('source search: term reaches real POST, matching series returned');
    await search('Local Series', 1);
    next('source search: different term does not return the same fixture series');
    await search('NoSuchSeries', 0);
    next('isolated Basic credentials for the second instance');
    fresh(await prefs(secondary)); fresh(await prefs(untouched));
    await save(secondary, 'Username', mock.user);
    await save(secondary, 'Password', mock.password);
    await save(secondary, 'Address', address('basic'));
    await browse(secondary, 'basic'); // Fixture rejects this instance's use of the primary API key.
    next('restart into another JVM, recover both preference sets and the untouched third');
    const oldState = state;
    await engine.stop();
    await start();
    assert.notEqual(state.pid, oldState.pid, 'engine did not restart');
    assert.notEqual(state.token, oldState.token, 'old handshake token persisted');
    for (const [id, realm] of [[primary, 'key'], [secondary, 'basic']]) {
      const screen = await json(`/api/extensions/preferences?source=${id}`);
      assert.equal(screen.sourceId, id);
      // Komga.setupPreferenceScreen: Address and API key are unconditional (373/442);
      // h().isBlank() at 486–492 skips adding BOTH Basic rows when an API key is set.
      const rows = rowsOf(screen, realm === 'key' ? ['Address', 'API key'] : keys);
      assert.equal(rows.get('Address').value, address(realm));
      if (realm === 'key') {
        assert.ok(rows.get('API key').value === mock.key, 'primary API key was not retained');
        assert.ok(!rows.has('Username') && !rows.has('Password'), 'Basic rows must be absent in API-key mode');
      } else {
        assert.ok((rows.get('API key').value ?? '') === '', 'secondary unexpectedly inherited an API key');
        assert.ok(rows.get('Username').value === mock.user && rows.get('Password').value === mock.password,
          'secondary Basic credentials were not retained');
      }
    }
    fresh(await prefs(untouched)); await noAddress(untouched);
    next('after restart both tenants still authenticate, latest returns one real series');
    await browse(secondary, 'basic');
    const manga = await browse(primary, 'key', 'latest');
    next('series detail and book list map to the real chapter');
    const before = mock.ledger.length;
    const detail = await json(`/api/manga?${new URLSearchParams({ source: primary, url: manga.url })}`);
    assert.equal(detail.manga.title, series.metadata.title);
    assert.equal(detail.manga.description, series.metadata.summary);
    assert.equal(detail.chapters.length, 1);
    const chapter = detail.chapters[0];
    assert.equal(chapter.url, `${address('key')}${bookPath}`);
    assert.ok(chapter.name.includes(book.metadata.title), 'chapter name not derived from real book metadata');
    saw(before, 'key', 'GET', seriesPath);
    saw(before, 'key', 'GET', `${seriesPath}/books`);
    next('reader pages use 0-based index, 1-based number');
    const pages = await json(`/api/reader/pages?${new URLSearchParams({ source: primary, manga: manga.url, chapter: chapter.url })}`);
    assert.equal(pages.pageCount, 1);
    assert.equal(pages.pages.length, 1);
    assert.deepEqual([pages.pages[0].index, pages.pages[0].number], [0, 1], 'single reader page must be (index=0, number=1)');
    saw(before, 'key', 'GET', `${bookPath}/pages`);
    next('first-page proxy: upstream /pages/1 with credentials and byte-identical PNG');
    await image(pages.pages[0].url, page, 'first page');
    saw(firstEvent, 'key', 'GET', `${bookPath}/pages/1`);
    next('cover proxy: upstream /thumbnail with credentials and a distinct PNG');
    await image(detail.manga.coverPath, cover, 'cover');
    saw(firstEvent, 'key', 'GET', `${seriesPath}/thumbnail`);
    assert.deepEqual(mock.violations, []);
    completed();
    evidence(`PASS: wrong key corrected in-process; isolated API key/Basic after restart; search hit/miss, 1 series, 1 chapter, first page (0,1); authenticated PNGs (page=${page.length}, cover=${cover.length} bytes)`);
  } catch (e) {
    throw new Error(`first failed stage: ${stage || 'startup'}: ${e.message}`);
  } finally {
    await engine.stop();
  }
}

async function main() {
  const { values } = parseArgs({ options: { jar: { type: 'string' }, apk: { type: 'string' }, package: { type: 'string' },
    'work-parent': { type: 'string' }, 'expect-legacy-failure': { type: 'boolean' } } });
  assert.ok(Boolean(values.jar) !== Boolean(values.apk), 'pass exactly one of --jar <installed jar> or --apk <original APK>');
  assert.ok(!values.apk || !values['expect-legacy-failure'], 'the legacy control requires --jar');
  const kind = values.apk ? 'apk' : 'jar';
  const isolated = sandbox(path.resolve(values[kind]), kind, values.package ? path.resolve(values.package) : null,
    path.resolve(values['work-parent'] || path.join(REPO, 'build', 'verify-komga-runs')));
  const mock = await startFixture();
  try { await verify(isolated, mock, values['expect-legacy-failure']); }
  catch (e) {
    const message = String(e.message).replaceAll(mock.key, '<test-key>').replaceAll(mock.wrongKey, '<wrong-test-key>').replaceAll(mock.password, '<test-password>');
    throw new Error(`${message}\nfixture ledger (no credentials): ${JSON.stringify(mock.ledger)}\nfixture errors: ${JSON.stringify(mock.violations)}`);
  } finally { await mock.stop(); }
}
main().catch(e => { console.error(`[verify-komga] FAILED: ${e.message}`); process.exitCode = 1; });

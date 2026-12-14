'use strict';

// v1.6.76's generated serializers (javap -c -p v2 e3 h3 q m j2 t s2) require
// these timestamps, lock flags and Spring page metadata. Only the HTTP service
// is simulated; the extension, engine, IPC transport and image proxy are real.
const assert = require('node:assert/strict');
const http = require('node:http');
const { randomUUID } = require('node:crypto');
const LIB = 'local-library';
const SERIES = 'local-series';
const BOOK = 'local-book';
const TITLE = '有书的一页 · Local Series';
const DATE = '2026-01-02T03:04:05';
const seriesPath = `/api/v1/series/${SERIES}`;
const bookPath = `/api/v1/books/${BOOK}`;
const cover = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGNQDmoHAAGYAP1cjL0+AAAAAElFTkSuQmCC', 'base64');
const page = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGPY9/wKAATgAnp9df0LAAAAAElFTkSuQmCC', 'base64');
const series = {
  id: SERIES, libraryId: LIB, name: 'folder name, not display title',
  created: DATE, lastModified: DATE, fileLastModified: DATE, booksCount: 1,
  metadata: {
    status: 'ONGOING', created: DATE, lastModified: DATE, title: TITLE, titleSort: 'Local Series',
    summary: 'Series details from the loopback service', summaryLock: false,
    readingDirection: 'LEFT_TO_RIGHT', readingDirectionLock: false, publisher: '', publisherLock: false,
    ageRating: 0, ageRatingLock: false, language: 'en', languageLock: false,
    genres: [], genresLock: false, tags: [], tagsLock: false,
  },
  booksMetadata: { releaseDate: '2026-01-02', summary: '', summaryNumber: '1', created: DATE, lastModified: DATE },
};
const book = {
  id: BOOK, seriesId: SERIES, seriesTitle: TITLE, name: 'chapter.cbz', number: 1,
  created: DATE, lastModified: DATE, fileLastModified: DATE, sizeBytes: page.length, size: `${page.length} B`,
  media: { status: 'READY', mediaType: 'application/zip', pagesCount: 1 },
  metadata: {
    title: 'First Chapter', titleLock: false, summary: '', summaryLock: false,
    number: '1', numberLock: false, numberSort: 1, numberSortLock: false,
    releaseDate: '2026-01-02', releaseDateLock: false,
    authors: [], authorsLock: false, tags: [], tagsLock: false,
  },
};
function envelope(content) {
  return { content, empty: !content.length, first: true, last: true, number: 0,
    numberOfElements: content.length, size: 20, totalElements: content.length, totalPages: content.length ? 1 : 0 };
}

async function startFixture() {
  // Generated per run; the ledger records the identity kind, never its value.
  const key = `local-test-${randomUUID()}`;
  const wrongKey = `deliberately-wrong-${randomUUID()}`;
  const user = 'test-reader';
  const password = `local-test-${randomUUID()}`;
  const basic = `Basic ${Buffer.from(`${user}:${password}`).toString('base64')}`;
  const ledger = [];
  const violations = [];
  let origin;
  const server = http.createServer(async (req, res) => {
    const url = new URL(req.url, origin);
    const route = /^\/(key|basic)(\/.*)$/.exec(url.pathname);
    const realm = route?.[1];
    const resource = route?.[2];
    const viaKey = req.headers['x-api-key'] === key && !req.headers.authorization;
    const viaBasic = req.headers.authorization === basic && req.headers['x-api-key'] === undefined;
    const viaWrongKey = req.headers['x-api-key'] === wrongKey && !req.headers.authorization;
    const event = { method: req.method, path: url.pathname + url.search, realm, resource,
      auth: viaKey ? 'key' : viaBasic ? 'basic' : viaWrongKey ? 'wrong-test-key' : 'none-or-other' };
    ledger.push(event);
    const send = (status, value, type = 'application/json') => {
      const bytes = Buffer.isBuffer(value) ? value : Buffer.from(JSON.stringify(value));
      event.status = status;
      res.writeHead(status, { 'Content-Type': type, 'Content-Length': bytes.length, 'Cache-Control': 'no-store',
        ...(status === 401 ? { 'WWW-Authenticate': 'Basic realm="Komga loopback"' } : {}) });
      res.end(bytes);
    };
    try {
      assert.equal(url.origin, origin);
      assert.equal(req.headers.host, new URL(origin).host);
      assert.ok(route, `unexpected resource ${url.pathname}`);
      if (realm !== event.auth) return send(401, { message: 'fixture authentication required' });
      if (resource === '/api/v1/series/list') {
        assert.equal(req.method, 'POST');
        assert.equal(url.searchParams.get('page'), '0', 'client page 1 must be API page 0');
        const sort = url.searchParams.get('sort');
        assert.match(req.headers['content-type'] || '', /^application\/json/i);
        const chunks = [];
        for await (const chunk of req) chunks.push(chunk);
        const body = JSON.parse(Buffer.concat(chunks).toString('utf8'));
        assert.deepEqual(body.condition?.allOf, [{ deleted: { operator: 'isFalse' } }]);
        const term = body.fullTextSearch;
        if (term == null) {
          assert.ok(sort === 'metadata.titleSort,asc' || sort === 'lastModifiedDate,desc', `unexpected browse sort ${sort}`);
        } else {
          // Komga.d constructs k3(null): relevance (index 0), ascending. Komga.f
          // serializes a nonempty regular query as fullTextSearch, not URL ?search=.
          assert.equal(typeof term, 'string');
          assert.ok(term.length, 'missing search term');
          assert.equal(sort, 'relevance,asc', 'wrong default source-search sort');
          assert.equal(url.searchParams.has('search'), false);
        }
        const hits = term == null || TITLE.toLowerCase().includes(term.toLowerCase()) ? [series] : [];
        event.term = term ?? null;
        event.results = hits.length;
        return send(200, envelope(hits));
      }
      assert.equal(req.method, 'GET');
      if (resource === seriesPath) return send(200, series);
      if (resource === `${seriesPath}/books`) {
        assert.deepEqual(Object.fromEntries(url.searchParams), { unpaged: 'true', media_status: 'READY', deleted: 'false' });
        return send(200, envelope([book]));
      }
      if (resource === `${bookPath}/pages`) return send(200, [{ number: 1, fileName: '001.png', mediaType: 'image/png' }]);
      if (resource === `${bookPath}/pages/1`) { assert.equal(url.search, ''); return send(200, page, 'image/png'); }
      if (resource === `${seriesPath}/thumbnail`) return send(200, cover, 'image/png');
      // Settings/filters can issue these separately. None counts as successful browsing.
      if (resource === '/api/v1/libraries') return send(200, [{ id: LIB, name: 'Fixture Library' }]);
      if (resource === '/api/v1/collections') return send(200, envelope([]));
      if (['/api/v1/tags', '/api/v1/publishers', '/api/v1/genres', '/api/v1/authors'].includes(resource)) return send(200, []);
      throw new Error(`unimplemented fixture route ${req.method} ${url.pathname}`);
    } catch (e) {
      violations.push(`${event.method} ${event.path}: ${e.message}`);
      send(422, { message: violations.at(-1) });
    }
  });
  await new Promise((resolve, reject) => { server.once('error', reject); server.listen(0, '127.0.0.1', resolve); });
  origin = `http://127.0.0.1:${server.address().port}`;
  return { origin, key, wrongKey, user, password, ledger, violations,
    stop: () => new Promise((resolve) => { server.close(resolve); server.closeAllConnections(); }) };
}
module.exports = { startFixture, seriesPath, bookPath, series, book, cover, page };

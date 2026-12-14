#!/usr/bin/env node
/**
 * T64 portable-package probe: drives the real packaged Electron window over CDP.
 *
 * Used by tools/verify-package-electron.ps1 (and usable by hand) to prove:
 *   - the window loaded the real app (engine ready, rail present);
 *   - the source list loads from the packaged engine/host (GET /api/sources);
 *   - a setting written through the engine survives a move (PUT + GET read-back);
 *   - /health and /api/storage/usage point at the package-local data/ root.
 *
 * No npm dependencies: Node built-in fetch + WebSocket, exactly like the T54–T63 drivers.
 *
 * Usage (CDP must be on 127.0.0.1:9222):
 *   node tools/portable-cdp-probe.mjs state
 *   node tools/portable-cdp-probe.mjs sources
 *   node tools/portable-cdp-probe.mjs navigate-sources
 *   node tools/portable-cdp-probe.mjs settings-set libraryColumns 4
 *   node tools/portable-cdp-probe.mjs settings-get libraryColumns
 *   node tools/portable-cdp-probe.mjs engine
 *   node tools/portable-cdp-probe.mjs eval "<expr>"
 */

const CDP_BASE = process.env.SHIORI_CDP || 'http://127.0.0.1:9222'
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

async function connect() {
  const response = await fetch(`${CDP_BASE}/json/list`)
  if (!response.ok) throw new Error(`CDP /json/list HTTP ${response.status}`)
  const targets = await response.json()
  const target =
    targets.find((item) => item.type === 'page' && /index\.wired/.test(item.url || '')) ||
    targets.find((item) => item.type === 'page')
  if (!target || !target.webSocketDebuggerUrl) throw new Error('CDP 里没有可用的页面 target')

  const socket = new WebSocket(target.webSocketDebuggerUrl)
  await new Promise((resolve, reject) => {
    socket.addEventListener('open', resolve, { once: true })
    socket.addEventListener('error', () => reject(new Error('CDP WebSocket 连接失败')), { once: true })
  })

  let nextId = 0
  const pending = new Map()
  socket.addEventListener('message', (event) => {
    let message
    try {
      message = JSON.parse(String(event.data))
    } catch {
      return
    }
    if (!message.id || !pending.has(message.id)) return
    const { resolve, reject } = pending.get(message.id)
    pending.delete(message.id)
    if (message.error) reject(new Error(JSON.stringify(message.error)))
    else resolve(message.result)
  })

  const send = (method, params = {}) =>
    new Promise((resolve, reject) => {
      const id = ++nextId
      pending.set(id, { resolve, reject })
      socket.send(JSON.stringify({ id, method, params }))
    })

  const evaluate = async (expression) => {
    const result = await send('Runtime.evaluate', {
      expression,
      awaitPromise: true,
      returnByValue: true,
      userGesture: true,
    })
    if (result.exceptionDetails) {
      throw new Error(result.exceptionDetails.exception?.description || result.exceptionDetails.text || 'evaluate 失败')
    }
    return result.result ? result.result.value : undefined
  }

  return { evaluate, close: () => socket.close(), target: target.url }
}

async function engineInfo(cdp) {
  const raw = await cdp.evaluate(`window.shiori.engine.info().then((i) => JSON.stringify(i))`)
  const info = JSON.parse(raw)
  if (!info || info.status !== 'ready' || !info.baseUrl || !info.token) {
    throw new Error(`引擎未就绪：${JSON.stringify(info)}`)
  }
  return info
}

async function engineFetch(cdp, method, path, body) {
  const info = await engineInfo(cdp)
  const response = await fetch(`${info.baseUrl}${path}`, {
    method,
    headers: {
      Authorization: `Bearer ${info.token}`,
      ...(body ? { 'Content-Type': 'application/json' } : {}),
    },
    body: body ? JSON.stringify(body) : undefined,
  })
  const raw = await response.text()
  let parsed = null
  try {
    parsed = raw ? JSON.parse(raw) : null
  } catch {
    parsed = raw
  }
  return { info, status: response.status, body: parsed }
}

async function waitUntil(cdp, expression, label, timeoutMs = 90000) {
  const deadline = Date.now() + timeoutMs
  while (Date.now() < deadline) {
    if (await cdp.evaluate(expression)) return
    await sleep(150)
  }
  throw new Error(`等待超时：${label}`)
}

async function waitEngineReady(cdp) {
  await waitUntil(
    cdp,
    `document.querySelector('.app') && document.querySelector('.app').getAttribute('data-engine-state') === 'ready'`,
    'engine ready',
  )
}

async function navigateSources(cdp) {
  await waitEngineReady(cdp)
  const clicked = await cdp.evaluate(`(() => {
    const item = [...document.querySelectorAll('.rail-item')].find((el) => (el.textContent || '').includes('源目录'))
    if (!item) return false
    item.click()
    return true
  })()`)
  if (!clicked) throw new Error('rail 里没有「源目录」')
  await waitUntil(
    cdp,
    `(() => { const el = document.querySelector('[data-source-state]'); const s = el && el.getAttribute('data-source-state'); return s === 'ready' || s === 'error' })()`,
    'source catalogue settled',
  )
  await sleep(800)
}

async function sourceSnapshot(cdp) {
  const dom = JSON.parse(
    await cdp.evaluate(`JSON.stringify((() => {
      const el = document.querySelector('[data-source-state]')
      const rows = [...document.querySelectorAll('[data-source-id]')]
      return {
        state: el ? el.getAttribute('data-source-state') : null,
        sourceRows: rows.length,
        names: rows.slice(0, 8).map((row) => (row.textContent || '').trim().replace(/\\s+/g, ' ')),
        countLabel: (document.querySelector('[data-source-count]') || {}).textContent || null,
        host: (document.querySelector('.topbar-meta') || {}).textContent || null,
      }
    })())`),
  )
  const api = await engineFetch(cdp, 'GET', '/api/sources')
  return {
    dom,
    api: {
      status: api.status,
      sources: Array.isArray(api.body?.sources) ? api.body.sources.length : null,
      failures: Array.isArray(api.body?.failures) ? api.body.failures.length : null,
      extensions: [...new Set((api.body?.sources || []).map((s) => s.extension))].length,
    },
  }
}

async function main() {
  const [scenario = 'state', ...args] = process.argv.slice(2)
  const cdp = await connect()
  const js = (expression) => cdp.evaluate(expression)

  let result
  switch (scenario) {
    case 'state': {
      await waitEngineReady(cdp)
      result = JSON.parse(
        await js(`JSON.stringify({
          url: location.href,
          viewport: { width: window.innerWidth, height: window.innerHeight, dpr: window.devicePixelRatio },
          app: {
            screen: document.querySelector('.app')?.getAttribute('data-screen'),
            route: document.querySelector('.app')?.getAttribute('data-route'),
            view: document.querySelector('.app')?.getAttribute('data-view'),
            engine: document.querySelector('.app')?.getAttribute('data-engine-state'),
          },
          title: document.title,
          rail: [...document.querySelectorAll('.rail-item')].map((el) => el.textContent.trim()),
          libraryState: document.querySelector('[data-library-state]')?.getAttribute('data-library-state') || null,
          cards: document.querySelectorAll('[data-manga-id]').length,
        })`),
      )
      break
    }

    case 'navigate-sources': {
      await navigateSources(cdp)
      result = await sourceSnapshot(cdp)
      break
    }

    case 'sources': {
      await navigateSources(cdp)
      result = await sourceSnapshot(cdp)
      break
    }

    case 'engine': {
      const info = await engineInfo(cdp)
      const health = await engineFetch(cdp, 'GET', '/health')
      const usage = await engineFetch(cdp, 'GET', '/api/storage/usage')
      result = {
        info: {
          status: info.status,
          port: info.port,
          version: info.version,
          apiVersion: info.apiVersion,
          host: info.host,
          dataDir: info.dataDir,
          hostDist: info.hostDist,
        },
        health: { status: health.status, body: health.body },
        usage: {
          status: usage.status,
          dataDirectory: usage.body?.dataDirectory,
          cacheDirectory: usage.body?.cacheDirectory,
          logDirectory: usage.body?.logDirectory,
          downloadDirectory: usage.body?.downloadDirectory,
        },
      }
      break
    }

    case 'settings-set': {
      const [key, rawValue] = args
      if (!key) throw new Error('用法：settings-set <key> <json>')
      let value
      try {
        value = JSON.parse(rawValue)
      } catch {
        value = rawValue
      }
      const putResult = await engineFetch(cdp, 'PUT', '/api/settings', { [key]: value })
      const getResult = await engineFetch(cdp, 'GET', '/api/settings')
      result = {
        key,
        wrote: value,
        putStatus: putResult.status,
        putSave: putResult.body?.save ?? null,
        readBack: getResult.body?.settings?.[key],
        matches: JSON.stringify(getResult.body?.settings?.[key]) === JSON.stringify(value),
      }
      break
    }

    case 'settings-get': {
      const [key] = args
      if (!key) throw new Error('用法：settings-get <key>')
      const getResult = await engineFetch(cdp, 'GET', '/api/settings')
      result = { key, status: getResult.status, value: getResult.body?.settings?.[key] }
      break
    }

    case 'api': {
      const [method, path] = args
      if (!method || !path) throw new Error('用法：api <METHOD> <PATH>')
      const r = await engineFetch(cdp, method, path)
      result = { method, path, status: r.status, body: r.body }
      break
    }

    case 'eval': {
      result = await js(args.join(' '))
      break
    }

    default:
      throw new Error(`未知场景：${scenario}`)
  }

  cdp.close()
  console.log(`T64-PROBE ${JSON.stringify(result)}`)
}

main().catch((error) => {
  console.error(`T64-PROBE-FAILED ${error.message}`)
  process.exit(1)
})

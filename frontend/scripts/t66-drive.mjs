#!/usr/bin/env node
/**
 * T66 证据驱动：用 Chrome DevTools Protocol 操作真实 Electron 窗口里的
 * 「更多」「数据与存储」「下载」「设置 · 浏览」「书架」几页，核对清理后的文案。
 *
 * 与 t58/t59/t60/t61/t62-drive.mjs 同一套做法（Node 内置 fetch + WebSocket，Runtime.evaluate；
 * 点击是真实 DOM 事件）。
 *
 *   node scripts/t66-drive.mjs open-more             # 更多 hub
 *   node scripts/t66-drive.mjs open-storage          # 更多 → 数据与存储
 *   node scripts/t66-drive.mjs open-downloads        # 更多 → 下载
 *   node scripts/t66-drive.mjs open-settings-browse  # 更多 → 设置 → 浏览
 *   node scripts/t66-drive.mjs open-library          # rail 书架
 *   node scripts/t66-drive.mjs import                # 点「选择备份文件…」→ 原生打开对话框（PAUSED）
 *   node scripts/t66-drive.mjs arm                   # 点「导入…」（进入二次确认）
 *   node scripts/t66-drive.mjs confirm               # 点「确认导入」，等回读
 *   node scripts/t66-drive.mjs state                 # 打印 T66-STATE {json}
 *   node scripts/t66-drive.mjs api-save GET /api/library <outFile>
 *   node scripts/t66-drive.mjs eval "<expr>"
 *   node scripts/t66-drive.mjs scroll 900 | sleep 800
 *
 * 每个场景结束打印一行 `T66-STATE {json}`。
 */

const CDP_BASE = process.env.SHIORI_CDP || 'http://127.0.0.1:9222'
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

const STATE_EXPR = `JSON.stringify((() => {
  const q = (s) => document.querySelector(s)
  const list = (s) => [...document.querySelectorAll(s)]
  const attr = (s, name) => { const el = q(s); return el ? el.getAttribute(name) : null }
  const text = (s) => { const el = q(s); return el ? el.textContent.trim().replace(/\\s+/g, ' ') : null }
  const texts = (s) => list(s).map((el) => el.textContent.trim().replace(/\\s+/g, ' '))
  const statText = (s) => text(s + ' .stat-value')
  return {
    url: location.href,
    viewport: { width: window.innerWidth, height: window.innerHeight, dpr: window.devicePixelRatio },
    app: {
      screen: attr('.app', 'data-screen'),
      route: attr('.app', 'data-route'),
      view: attr('.app', 'data-view'),
      engine: attr('.app', 'data-engine-state'),
    },
    layout: window.__shioriProbe ? window.__shioriProbe.layout() : null,
    rail: texts('.rail-item'),
    more: q('[data-more-hub]') ? {
      count: attr('[data-more-hub]', 'data-more-count'),
      entries: list('[data-more-entry]').map((el) => ({
        id: el.getAttribute('data-more-entry'),
        label: el.textContent.trim().replace(/\\s+/g, ' '),
      })),
      unimplementedNote: text('[data-more-unimplemented-note]'),
    } : null,
    downloads: q('[data-downloads-page]') ? {
      state: attr('[data-downloads-page]', 'data-downloads-state'),
      implemented: attr('[data-downloads-page]', 'data-downloads-implemented'),
      heading: text('.page-head-title'),
      sub: text('[data-downloads-unavailable]'),
      buttons: texts('[data-downloads-page] button'),
      dir: text('[data-downloads-dir]'),
      concurrency: text('[data-downloads-concurrency]'),
      bytes: text('[data-downloads-bytes]'),
      sections: texts('[data-downloads-page] .data-section h3'),
      notes: texts('[data-downloads-page] .data-section-note'),
    } : null,
    storage: q('[data-storage-page]') ? {
      state: attr('[data-storage-page]', 'data-storage-state'),
      available: attr('[data-storage-page]', 'data-storage-available'),
      total: statText('[data-storage-total]'),
      cache: statText('[data-storage-cache]'),
      downloads: statText('[data-storage-downloads]'),
      logs: statText('[data-storage-logs]'),
      import: q('[data-backup-import-result]') ? {
        mode: attr('[data-backup-import-result]', 'data-import-mode'),
        added: attr('[data-backup-import-result]', 'data-import-added'),
        text: text('[data-backup-import-result]'),
        shelfReadback: text('[data-import-shelf-readback]'),
        taxonomyReadback: text('[data-import-taxonomy-readback]'),
        libraryReadback: text('[data-import-library-readback]'),
        libraryBefore: attr('[data-import-library-readback]', 'data-import-library-before'),
        libraryAfter: attr('[data-import-library-readback]', 'data-import-library-after'),
        shelfNote: text('[data-import-shelf-note]'),
        restartButtons: list('[data-import-restart]').length,
        restartNotes: list('[data-import-restart-note]').length,
      } : null,
      importConfirm: q('[data-backup-import-confirm]') ? text('[data-backup-import-confirm]') : null,
      preview: q('[data-backup-preview]') ? {
        kind: attr('[data-backup-preview]', 'data-preview-kind'),
        mangas: attr('[data-backup-preview]', 'data-preview-mangas'),
        newMangas: attr('[data-backup-preview]', 'data-preview-new-mangas'),
        shelfTotal: attr('[data-backup-preview]', 'data-preview-shelf-total'),
      } : null,
      notes: texts('[data-storage-notes] p'),
      reconnectButtons: list('[data-storage-page] button[data-import-restart]').length,
    } : null,
    settings: q('[data-settings-page]') ? {
      category: attr('[data-settings-page]', 'data-settings-category'),
      state: attr('[data-settings-page]', 'data-settings-state'),
      nav: texts('[data-settings-nav]'),
      navIds: list('[data-settings-nav]').map((el) => el.getAttribute('data-settings-nav')),
      browseRow: text('[data-setting-row="searchConcurrency"]'),
      browseNote: text('[data-setting-note="searchConcurrency"]'),
      paneHead: text('.settings-pane-head'),
    } : null,
    library: q('[data-library-state]') ? {
      state: attr('[data-library-state]', 'data-library-state'),
      cards: list('[data-manga-id]').length,
      ids: list('[data-manga-id]').map((el) => el.getAttribute('data-manga-id')),
      empty: text('[data-library-empty]'),
    } : null,
    toasts: texts('.toast'),
  }
})())`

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
      throw new Error(
        result.exceptionDetails.exception?.description || result.exceptionDetails.text || 'evaluate 失败',
      )
    }
    return result.result ? result.result.value : undefined
  }

  return { evaluate, close: () => socket.close(), target: target.url }
}

async function engineFetch(cdp, method, path, body) {
  const infoRaw = await cdp.evaluate(`window.shiori.engine.info().then((i) => JSON.stringify(i))`)
  const info = JSON.parse(infoRaw)
  if (!info || info.status !== 'ready' || !info.baseUrl || !info.token) {
    throw new Error(`引擎未就绪：${JSON.stringify(info)}`)
  }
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
  return { status: response.status, body: parsed, baseUrl: info.baseUrl, port: info.port, dataDir: info.dataDir }
}

async function main() {
  const [scenario = 'state', ...args] = process.argv.slice(2)
  const cdp = await connect()
  const js = (expression) => cdp.evaluate(expression)

  const waitUntil = async (expression, label, timeoutMs = 45000) => {
    const deadline = Date.now() + timeoutMs
    while (Date.now() < deadline) {
      if (await js(expression)) return true
      await sleep(150)
    }
    throw new Error(`等待超时：${label}`)
  }

  const click = async (selector) => {
    const ok = await js(`(() => {
      const el = document.querySelector(${JSON.stringify(selector)})
      if (!el) return false
      el.scrollIntoView({ block: 'center' })
      el.click()
      return true
    })()`)
    if (!ok) throw new Error(`找不到可点击元素：${selector}`)
  }

  const waitEngineReady = async () => {
    await waitUntil(
      `document.querySelector('.app') && document.querySelector('.app').getAttribute('data-engine-state') === 'ready'`,
      'engine ready',
      60000,
    )
  }

  const gotoRail = async (label) => {
    await waitEngineReady()
    const ok = await js(`(() => {
      const item = [...document.querySelectorAll('.rail-item')]
        .find((el) => (el.textContent || '').includes(${JSON.stringify(label)}))
      if (!item) return false
      item.click()
      return true
    })()`)
    if (!ok) throw new Error(`rail 里没有「${label}」`)
    await sleep(600)
  }

  const openMore = async (entry, rootSelector) => {
    await waitEngineReady()
    if (await js(`!!document.querySelector(${JSON.stringify(rootSelector)})`)) return
    if (!(await js(`!!document.querySelector('[data-more-entry="${entry}"]')`))) {
      await gotoRail('更多')
      await waitUntil(`!!document.querySelector('[data-more-entry="${entry}"]')`, 'more hub')
    }
    await click(`[data-more-entry="${entry}"]`)
    await waitUntil(`!!document.querySelector(${JSON.stringify(rootSelector)})`, `${entry} page`)
  }

  const openStorage = async () => {
    await openMore('storage', '[data-storage-page]')
    await waitUntil(
      `(() => { const el = document.querySelector('[data-storage-page]'); const s = el && el.getAttribute('data-storage-state'); return s === 'ready' || s === 'error' })()`,
      'storage settled',
      60000,
    )
    await sleep(900)
  }

  const openDownloads = async () => {
    await openMore('downloads', '[data-downloads-page]')
    await waitUntil(
      `(() => { const el = document.querySelector('[data-downloads-page]'); const s = el && el.getAttribute('data-downloads-state'); return s === 'ready' || s === 'error' })()`,
      'downloads settled',
      60000,
    )
    await sleep(900)
  }

  const openSettings = async (category) => {
    await openMore('settings', '[data-settings-page]')
    await waitUntil(
      `(() => { const el = document.querySelector('[data-settings-page]'); const s = el && el.getAttribute('data-settings-state'); return s === 'ready' || s === 'error' })()`,
      'settings settled',
      60000,
    )
    if (category) {
      await click(`[data-settings-nav="${category}"]`)
      await waitUntil(`!!document.querySelector('[data-settings-pane="${category}"]')`, `settings pane ${category}`)
    }
    await sleep(700)
  }

  const openLibrary = async () => {
    await gotoRail('书架')
    await waitUntil(`!!document.querySelector('[data-library-state]')`, 'library host')
    await waitUntil(
      `(() => { const el = document.querySelector('[data-library-state]'); const s = el && el.getAttribute('data-library-state'); return s === 'ready' || s === 'error' })()`,
      'library settled',
      60000,
    )
    await sleep(900)
  }

  const print = async () => {
    const value = JSON.parse(await js(STATE_EXPR))
    console.log(`T66-STATE ${JSON.stringify(value)}`)
  }

  switch (scenario) {
    case 'state':
      await sleep(300)
      await print()
      break

    case 'open-more':
      await gotoRail('更多')
      await waitUntil(`!!document.querySelector('[data-more-entry]')`, 'more hub')
      await sleep(600)
      await print()
      break

    case 'open-storage':
      await openStorage()
      await print()
      break

    case 'open-downloads':
      await openDownloads()
      await print()
      break

    case 'open-settings-browse':
      await openSettings('browse')
      await print()
      break

    case 'open-library':
      await openLibrary()
      await print()
      break

    case 'import':
      await openStorage()
      await click('[data-backup-import-pick]')
      console.log('T66-PAUSED 点击「选择备份文件…」：等待原生打开对话框')
      await sleep(1800)
      break

    case 'arm':
      await click('[data-backup-import-arm]')
      await waitUntil(`!!document.querySelector('[data-backup-import-confirm]')`, 'import confirm bar')
      await sleep(400)
      await print()
      break

    case 'confirm':
      await click('[data-backup-import-run]')
      await waitUntil(`!!document.querySelector('[data-backup-import-readback]')`, 'import readback', 120000)
      await sleep(1800)
      await print()
      break

    case 'wait':
      await waitUntil(`!!document.querySelector(${JSON.stringify(args[0])})`, args[0])
      await sleep(250)
      break

    case 'sleep':
      await sleep(Number.parseInt(args[0] || '500', 10))
      break

    case 'scroll': {
      const top = Number.parseInt(args[0] || '0', 10)
      await js(`(() => {
        const el = document.querySelector('.scroll-body')
        if (!el) return false
        el.scrollTop = ${Number.isFinite(top) ? top : 0}
        return true
      })()`)
      await sleep(500)
      break
    }

    case 'eval': {
      const value = await js(args.join(' '))
      console.log(`T66-EVAL ${JSON.stringify(value)}`)
      await sleep(200)
      break
    }

    case 'api-save': {
      const { writeFileSync, mkdirSync } = await import('node:fs')
      const { dirname } = await import('node:path')
      const [method, path, outPath] = args
      if (!method || !path || !outPath) throw new Error('用法：api-save <METHOD> <PATH> <outFile>')
      const result = await engineFetch(cdp, method, path, undefined)
      mkdirSync(dirname(outPath), { recursive: true })
      writeFileSync(
        outPath,
        `${JSON.stringify({ method, path, status: result.status, baseUrl: result.baseUrl, body: result.body }, null, 2)}\n`,
        'utf8',
      )
      console.log(`T66-API-SAVED ${outPath} status=${result.status}`)
      cdp.close()
      return
    }

    default:
      throw new Error(`未知场景：${scenario}`)
  }

  cdp.close()
}

main().catch((error) => {
  console.error(`T66-DRIVE-FAILED ${error.message}`)
  process.exit(1)
})

#!/usr/bin/env node
/**
 * T62 证据驱动：用 Chrome DevTools Protocol 操作真实 Electron 窗口里的
 * 「更多 → 数据与存储」与「更多 → 统计」两页。
 *
 * 与 `t55/t58/t59/t60/t61-drive.mjs` 同一套做法（Node 内置 fetch + WebSocket，走 Runtime.evaluate；
 * 点击是真实 DOM 事件）。本文件多出来的场景都是这三件事的真实动作：
 *
 *   node scripts/t62-drive.mjs open-storage      # 更多 → 数据与存储，等 usage ready
 *   node scripts/t62-drive.mjs open-statistics   # 更多 → 统计，等 statistics ready
 *   node scripts/t62-drive.mjs open-library      # rail 书架（导入后/重启后看条目）
 *   node scripts/t62-drive.mjs state             # 打印 T62-STATE {json}
 *   node scripts/t62-drive.mjs clear             # 点「清理缓存」，等回读条
 *   node scripts/t62-drive.mjs export            # 点「导出到…」→ 原生保存对话框弹出（PAUSED）
 *   node scripts/t62-drive.mjs import            # 点「选择备份文件…」→ 原生打开对话框（PAUSED）
 *   node scripts/t62-drive.mjs mode overwrite    # 预览面板里切模式
 *   node scripts/t62-drive.mjs arm               # 点「导入…」（进入二次确认）
 *   node scripts/t62-drive.mjs confirm           # 点「确认导入」，等回读
 *   node scripts/t62-drive.mjs restart           # 调 window.shiori.engine.restart()
 *   node scripts/t62-drive.mjs api GET /api/storage/usage
 *   node scripts/t62-drive.mjs api-save GET /api/backup/import <outFile>   # 只存 GET 形状
 *   node scripts/t62-drive.mjs wait "[data-backup-preview]"
 *   node scripts/t62-drive.mjs wait-readback "回读"
 *   node scripts/t62-drive.mjs scroll 900 | sleep 800 | eval "<expr>"
 *
 * 每个场景结束打印一行 `T62-STATE {json}`（或 T62-API / T62-EVAL / T62-PAUSED）。
 */

const CDP_BASE = process.env.SHIORI_CDP || 'http://127.0.0.1:9222'
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

const STATE_EXPR = `JSON.stringify((() => {
  const q = (s) => document.querySelector(s)
  const list = (s) => [...document.querySelectorAll(s)]
  const attr = (s, name) => { const el = q(s); return el ? el.getAttribute(name) : null }
  const text = (s) => { const el = q(s); return el ? el.textContent.trim().replace(/\\s+/g, ' ') : null }
  const statText = (s) => text(s + ' .stat-value')
  const dirs = {}
  list('[data-storage-dir]').forEach((el) => { dirs[el.getAttribute('data-storage-dir')] = el.textContent.trim().replace(/\\s+/g, ' ') })
  const statCells = {}
  list('[data-stat]').forEach((el) => { statCells[el.getAttribute('data-stat')] = (el.querySelector('.stat-value') || {}).textContent })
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
    storage: q('[data-storage-page]') ? {
      state: attr('[data-storage-page]', 'data-storage-state'),
      available: attr('[data-storage-page]', 'data-storage-available'),
      bridge: attr('[data-storage-page]', 'data-storage-bridge'),
      total: statText('[data-storage-total]'),
      cache: statText('[data-storage-cache]'),
      downloads: statText('[data-storage-downloads]'),
      logs: statText('[data-storage-logs]'),
      shellCache: statText('[data-storage-shell-cache]'),
      shellCacheBytes: attr('[data-storage-shell-cache]', 'data-shell-cache-bytes'),
      combined: attr('[data-storage-combined]', 'data-storage-combined'),
      dirs,
      cacheClear: {
        buttonDisabled: (() => { const el = q('[data-cache-clear-run]'); return el ? el.disabled : null })(),
        error: text('[data-cache-clear-error]'),
        freed: attr('[data-cache-freed]', 'data-cache-freed-bytes'),
        freedText: text('[data-cache-freed]'),
        readback: text('[data-cache-readback-line]'),
      },
      export: {
        dialog: text('[data-backup-export-dialog]'),
        error: text('[data-backup-export-error]'),
        bytes: attr('[data-backup-export-result]', 'data-export-bytes'),
        result: text('[data-backup-export-result]'),
        readback: text('[data-export-readback]'),
        busy: (() => { const el = q('[data-backup-export-pick]'); return el ? el.textContent.trim() : null })(),
      },
      import: {
        dialog: text('[data-backup-import-dialog]'),
        error: text('[data-backup-import-error]'),
        failure: attr('[data-backup-import-failure]', 'data-failure-code'),
        failureText: text('[data-backup-import-failure]'),
        preview: q('[data-backup-preview]') ? {
          kind: attr('[data-backup-preview]', 'data-preview-kind'),
          format: attr('[data-backup-preview]', 'data-preview-format'),
          bytes: attr('[data-backup-preview]', 'data-preview-bytes'),
          mangas: attr('[data-backup-preview]', 'data-preview-mangas'),
          chapters: attr('[data-backup-preview]', 'data-preview-chapters'),
          categories: attr('[data-backup-preview]', 'data-preview-categories'),
          newMangas: attr('[data-backup-preview]', 'data-preview-new-mangas'),
          keptMangas: attr('[data-backup-preview]', 'data-preview-kept-mangas'),
          newCategories: attr('[data-backup-preview]', 'data-preview-new-categories'),
          shelfTotal: attr('[data-backup-preview]', 'data-preview-shelf-total'),
          head: text('[data-backup-preview] .preview-head'),
          warnings: list('[data-preview-warnings] li').map((el) => el.textContent.trim()),
          mode: (() => { const el = q('[data-backup-import-mode]'); return el ? el.value : null })(),
          confirmText: text('[data-backup-import-confirm]'),
          result: null,
        } : null,
        result: q('[data-backup-import-result]') ? {
          mode: attr('[data-backup-import-result]', 'data-import-mode'),
          added: attr('[data-backup-import-result]', 'data-import-added'),
          overwritten: attr('[data-backup-import-result]', 'data-import-overwritten'),
          kept: attr('[data-backup-import-result]', 'data-import-kept'),
          duration: attr('[data-backup-import-result]', 'data-import-duration'),
          text: text('[data-backup-import-result]'),
          shelfReadback: text('[data-import-shelf-readback]'),
          taxonomyReadback: text('[data-import-taxonomy-readback]'),
          delta: attr('[data-import-shelf-delta]', 'data-import-shelf-delta'),
          restartNote: text('[data-import-restart-note]'),
        } : null,
      },
    } : null,
    statistics: q('[data-statistics-page]') ? {
      state: attr('[data-statistics-page]', 'data-statistics-state'),
      empty: attr('[data-statistics-page]', 'data-statistics-empty'),
      loadedAt: attr('[data-statistics-page]', 'data-statistics-loaded-at'),
      cells: statCells,
      emptyNote: text('[data-statistics-empty-note]'),
      recent: q('[data-recent-entry]') ? {
        title: attr('[data-recent-entry]', 'data-recent-title'),
        chapter: attr('[data-recent-entry]', 'data-recent-chapter'),
        page: attr('[data-recent-entry]', 'data-recent-page'),
        read: attr('[data-recent-entry]', 'data-recent-read'),
        time: attr('[data-recent-entry]', 'data-recent-time'),
        head: text('.recent-card'),
      } : null,
      recentEmpty: text('[data-recent-empty]'),
      sourceRows: list('[data-statistics-source]').map((el) => el.textContent.trim().replace(/\\s+/g, ' ')),
      categoryRows: list('[data-statistics-category]').map((el) => el.textContent.trim().replace(/\\s+/g, ' ')),
    } : null,
    library: q('[data-library-state]') ? {
      state: attr('[data-library-state]', 'data-library-state'),
      cards: list('[data-manga-id]').length,
      ids: list('[data-manga-id]').map((el) => el.getAttribute('data-manga-id')),
      empty: text('[data-library-empty]'),
    } : null,
    toasts: list('.toast').map((el) => el.textContent.trim()),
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

  return { evaluate, send, close: () => socket.close(), target: target.url }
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

  const openMore = async (entry, rootSelector) => {
    await waitEngineReady()
    if (await js(`!!document.querySelector(${JSON.stringify(rootSelector)})`)) return
    const onMoreHub = await js(`!!document.querySelector('[data-more-entry="${entry}"]')`)
    if (!onMoreHub) {
      const rail = await js(`(() => {
        const item = [...document.querySelectorAll('.rail-item')]
          .find((el) => (el.textContent || '').includes('更多'))
        if (!item) return false
        item.click()
        return true
      })()`)
      if (!rail) throw new Error('rail 里没有「更多」')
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

  const openStatistics = async () => {
    await openMore('statistics', '[data-statistics-page]')
    await waitUntil(
      `(() => { const el = document.querySelector('[data-statistics-page]'); const s = el && el.getAttribute('data-statistics-state'); return s === 'ready' || s === 'error' })()`,
      'statistics settled',
      60000,
    )
    await sleep(900)
  }

  const openLibrary = async () => {
    await waitEngineReady()
    const rail = await js(`(() => {
      const item = [...document.querySelectorAll('.rail-item')]
        .find((el) => (el.textContent || '').includes('书架'))
      if (!item) return false
      item.click()
      return true
    })()`)
    if (!rail) throw new Error('rail 里没有「书架」')
    await waitUntil(`!!document.querySelector('.library-state-host')`, 'library host')
    await waitUntil(
      `(() => { const el = document.querySelector('[data-library-state]'); const s = el && el.getAttribute('data-library-state'); return s === 'ready' || s === 'error' })()`,
      'library settled',
      60000,
    )
    await sleep(900)
  }

  const print = async () => {
    const value = JSON.parse(await js(STATE_EXPR))
    console.log(`T62-STATE ${JSON.stringify(value)}`)
  }

  switch (scenario) {
    case 'state':
      await sleep(300)
      await print()
      break

    case 'open-storage':
      await openStorage()
      await print()
      break

    case 'open-statistics':
      await openStatistics()
      await print()
      break

    case 'open-library':
      await openLibrary()
      await print()
      break

    case 'click':
      await click(args[0])
      await sleep(900)
      await print()
      break

    case 'clear':
      await openStorage()
      await click('[data-cache-clear-run]')
      await waitUntil(`!!document.querySelector('[data-cache-readback]')`, 'cache clear readback', 60000)
      await sleep(1200)
      await print()
      break

    case 'export':
      await openStorage()
      await click('[data-backup-export-pick]')
      console.log('T62-PAUSED 点击「导出到…」：等待原生保存对话框')
      await sleep(1800)
      break

    case 'import':
      await openStorage()
      await click('[data-backup-import-pick]')
      console.log('T62-PAUSED 点击「选择备份文件…」：等待原生打开对话框')
      await sleep(1800)
      break

    case 'mode': {
      const mode = args[0] === 'overwrite' ? 'overwrite' : 'merge'
      const ok = await js(`(() => {
        const el = document.querySelector('[data-backup-import-mode]')
        if (!el) return false
        const setter = Object.getOwnPropertyDescriptor(window.HTMLSelectElement.prototype, 'value').set
        setter.call(el, ${JSON.stringify(mode)})
        el.dispatchEvent(new Event('change', { bubbles: true }))
        return true
      })()`)
      if (!ok) throw new Error('没有导入模式选择框')
      await sleep(500)
      await print()
      break
    }

    case 'arm':
      await click('[data-backup-import-arm]')
      await waitUntil(`!!document.querySelector('[data-backup-import-confirm]')`, 'import confirm bar')
      await sleep(400)
      await print()
      break

    case 'confirm':
      await click('[data-backup-import-run]')
      await waitUntil(`!!document.querySelector('[data-backup-import-readback]')`, 'import readback', 120000)
      await sleep(1500)
      await print()
      break

    case 'restart': {
      const result = await js(`window.shiori.engine.restart().then((r) => JSON.stringify(r))`)
      console.log(`T62-RESTART ${result}`)
      await sleep(1200)
      break
    }

    case 'wait':
      await waitUntil(`!!document.querySelector(${JSON.stringify(args[0])})`, args[0])
      await sleep(250)
      break

    case 'wait-readback': {
      const needle = args.join(' ')
      await waitUntil(
        `(() => { const el = document.querySelector('[data-cache-readback]') || document.querySelector('[data-backup-import-result]'); return !!el && el.textContent.includes(${JSON.stringify(needle)}) })()`,
        `readback contains ${needle}`,
        120000,
      )
      await sleep(400)
      break
    }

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
      console.log(`T62-EVAL ${JSON.stringify(value)}`)
      await sleep(200)
      break
    }

    case 'api': {
      const [method, path, payload] = args
      if (!method || !path) throw new Error('用法：api <METHOD> <PATH> [json]')
      const result = await engineFetch(cdp, method, path, payload ? JSON.parse(payload) : undefined)
      console.log(`T62-API ${JSON.stringify({ method, path, ...result })}`)
      cdp.close()
      return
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
      console.log(`T62-API-SAVED ${outPath} status=${result.status}`)
      cdp.close()
      return
    }

    default:
      throw new Error(`未知场景：${scenario}`)
  }

  cdp.close()
}

main().catch((error) => {
  console.error(`T62-DRIVE-FAILED ${error.message}`)
  process.exit(1)
})

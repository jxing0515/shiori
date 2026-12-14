#!/usr/bin/env node
/**
 * T54 证据驱动：用 Chrome DevTools Protocol 操作真实 Electron 窗口里的页面。
 *
 * 为什么不用 Playwright：本机 Playwright 的 greenlet C 扩展在 Python 3.14 下不可用。
 * 这里只用 Node 内置的 fetch + WebSocket（Node 24+），走 CDP 的 Runtime.evaluate，
 * 点击/输入都是页面里真实 DOM 事件（React 的合成事件照常触发），不是「直接改状态」。
 *
 * 用法（窗口必须先启动并带 --remote-debugging-port=9222）：
 *   node scripts/t54-drive.mjs snapshot
 *   node scripts/t54-drive.mjs catalogue
 *   node scripts/t54-drive.mjs catalogue-lang zh
 *   node scripts/t54-drive.mjs open-source-index 0
 *   node scripts/t54-drive.mjs browse-more
 *   node scripts/t54-drive.mjs browse-order latest
 *   node scripts/t54-drive.mjs search 示例
 *   node scripts/t54-drive.mjs open-first-manga [browse|search]
 *   node scripts/t54-drive.mjs add-library
 *   node scripts/t54-drive.mjs remove-library
 *   node scripts/t54-drive.mjs go-library
 *   node scripts/t54-drive.mjs back
 *
 * 每个场景结束打印一行 `T54-STATE {json}`（viewport / 布局读数 / 各状态 attr / 条目），
 * 外层 PowerShell 用 `capture-window.ps1 -KeepOpen` 抓真实屏幕像素。
 */

const CDP_BASE = process.env.SHIORI_CDP || 'http://127.0.0.1:9222'
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

const SNAPSHOT_EXPR = `JSON.stringify((() => {
  const q = (s) => document.querySelector(s)
  const attrs = (s, names) => {
    const el = q(s)
    if (!el) return null
    const out = {}
    for (const name of names) out[name.replace(/^data-/, '')] = el.getAttribute(name)
    return out
  }
  const pager = q('[data-browse-page]')
  const chapterRows = [...document.querySelectorAll('[data-chapter-url]')]
  return {
    url: location.href,
    viewport: { width: window.innerWidth, height: window.innerHeight, dpr: window.devicePixelRatio },
    app: attrs('.app', ['data-screen', 'data-route', 'data-view', 'data-engine-state']),
    title: q('.page-title') ? q('.page-title').textContent.trim() : null,
    layout: window.__shioriProbe ? window.__shioriProbe.layout() : null,
    catalogue: (() => {
      const el = q('[data-source-state]')
      if (!el) return null
      return {
        state: el.getAttribute('data-source-state'),
        count: el.getAttribute('data-source-count'),
        visible: el.getAttribute('data-source-visible'),
        lang: el.getAttribute('data-source-lang'),
        query: el.getAttribute('data-source-query'),
        summary: q('[data-source-summary]') ? q('[data-source-summary]').textContent.trim() : null,
        groups: [...document.querySelectorAll('[data-source-group]')].map((g) =>
          g.getAttribute('data-source-group') + ':' + g.querySelectorAll('[data-source-id]').length,
        ),
      }
    })(),
    source: (() => {
      const el = q('[data-source-page]')
      if (!el) return null
      return {
        id: el.getAttribute('data-source-page'),
        tab: el.getAttribute('data-source-tab'),
        order: el.getAttribute('data-source-order'),
        browseState: el.getAttribute('data-browse-state'),
        browseCount: el.getAttribute('data-browse-count'),
        searchState: el.getAttribute('data-search-state'),
        searchQuery: el.getAttribute('data-search-query'),
        searchCount: el.getAttribute('data-search-count'),
        cards: document.querySelectorAll('.manga-card').length,
        rows: document.querySelectorAll('.shelf-row').length,
        tabs: [...document.querySelectorAll('[data-source-tab-button]')].map((b) =>
          b.getAttribute('data-source-tab-button') +
          (b.disabled ? '(disabled)' : '') +
          (b.getAttribute('aria-pressed') === 'true' ? '*' : ''),
        ),
        pager: pager ? {
          page: pager.getAttribute('data-browse-page'),
          hasNext: pager.getAttribute('data-browse-has-next'),
          items: pager.getAttribute('data-browse-items'),
          truncated: pager.getAttribute('data-browse-truncated'),
          text: pager.textContent.trim().slice(0, 240),
        } : null,
        blocks: [...document.querySelectorAll('[data-browse-error],[data-browse-empty],[data-search-error],[data-search-empty],[data-search-idle]')]
          .map((e) => e.textContent.trim().slice(0, 260)),
      }
    })(),
    detail: (() => {
      const el = q('[data-detail-state]')
      if (!el) return null
      return {
        state: el.getAttribute('data-detail-state'),
        source: el.getAttribute('data-detail-source'),
        inLibrary: el.getAttribute('data-detail-in-library'),
        chapterCount: el.getAttribute('data-detail-chapters'),
        title: q('[data-detail-title]') ? q('[data-detail-title]').textContent.trim() : null,
        progress: q('[data-detail-progress]') ? q('[data-detail-progress]').textContent.trim() : null,
        synopsis: q('[data-detail-synopsis]') ? q('[data-detail-synopsis]').textContent.trim().slice(0, 160) : null,
        chapters: chapterRows.map((row) => ({
          read: row.getAttribute('data-chapter-read'),
          pages: row.getAttribute('data-chapter-pages'),
          name: row.querySelector('.chapter-name') ? row.querySelector('.chapter-name').textContent.trim() : null,
          state: row.querySelector('.chapter-state') ? row.querySelector('.chapter-state').textContent.trim() : null,
        })),
        error: q('[data-detail-error]') ? q('[data-detail-error]').textContent.trim().slice(0, 320) : null,
      }
    })(),
    library: (() => {
      const el = q('[data-library-state]')
      if (!el) return null
      return {
        state: el.getAttribute('data-library-state'),
        cards: document.querySelectorAll('.manga-card, .shelf-row').length,
        titles: [...document.querySelectorAll('.card-title, .row-title')].slice(0, 8).map((t) => t.textContent.trim()),
        summary: [...document.querySelectorAll('.shelf-meta span')].slice(0, 8).map((s) => s.textContent.trim()),
      }
    })(),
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
  const events = []
  const eventWaiters = []
  socket.addEventListener('message', (event) => {
    let message
    try {
      message = JSON.parse(String(event.data))
    } catch {
      return
    }
    if (!message.id) {
      if (message.method) {
        const index = eventWaiters.findIndex((waiter) => waiter.method === message.method)
        if (index >= 0) {
          const [waiter] = eventWaiters.splice(index, 1)
          clearTimeout(waiter.timer)
          waiter.resolve(message.params)
        } else {
          events.push(message)
        }
      }
      return
    }
    if (!pending.has(message.id)) return
    const { resolve, reject } = pending.get(message.id)
    pending.delete(message.id)
    if (message.error) reject(new Error(JSON.stringify(message.error)))
    else resolve(message.result)
  })

  const waitEvent = (method, timeoutMs = 15000) =>
    new Promise((resolve, reject) => {
      const existing = events.findIndex((item) => item.method === method)
      if (existing >= 0) {
        const [item] = events.splice(existing, 1)
        resolve(item.params)
        return
      }
      const waiter = {
        method,
        resolve: (params) => {
          clearTimeout(waiter.timer)
          resolve(params)
        },
        timer: setTimeout(() => {
          const index = eventWaiters.indexOf(waiter)
          if (index >= 0) eventWaiters.splice(index, 1)
          reject(new Error(`等待 CDP 事件超时：${method}`))
        }, timeoutMs),
      }
      eventWaiters.push(waiter)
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

  return {
    evaluate,
    send,
    waitEvent,
    close: () => socket.close(),
    target: target.url,
  }
}

async function main() {
  const [scenario = 'snapshot', ...args] = process.argv.slice(2)
  const cdp = await connect()
  const js = (expression) => cdp.evaluate(expression)

  const waitUntil = async (expression, label, timeoutMs = 20000) => {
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
      el.click()
      return true
    })()`)
    if (!ok) throw new Error(`找不到可点击元素：${selector}`)
  }

  const clickByText = async (selector, text) => {
    const ok = await js(`(() => {
      const el = [...document.querySelectorAll(${JSON.stringify(selector)})]
        .find((item) => (item.textContent || '').includes(${JSON.stringify(text)}))
      if (!el) return false
      el.click()
      return true
    })()`)
    if (!ok) throw new Error(`找不到包含「${text}」的 ${selector}`)
  }

  const setInput = async (selector, value) => {
    const actual = await js(`(() => {
      const el = document.querySelector(${JSON.stringify(selector)})
      if (!el) return null
      const setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set
      setter.call(el, ${JSON.stringify(value)})
      el.dispatchEvent(new Event('input', { bubbles: true }))
      return el.value
    })()`)
    if (actual === null) throw new Error(`找不到输入框：${selector}`)
    return actual
  }

  const snapshot = async () => {
    const raw = await js(SNAPSHOT_EXPR)
    return JSON.parse(raw)
  }

  const waitEngine = () =>
    waitUntil(
      `document.querySelector('.app') && document.querySelector('.app').getAttribute('data-engine-state') === 'ready'`,
      'engine ready',
      40000,
    )

  const waitCatalogue = async () => {
    await waitUntil(`!!document.querySelector('[data-source-state]')`, 'catalogue mounted')
    await waitUntil(
      `(() => { const el = document.querySelector('[data-source-state]'); return el && el.getAttribute('data-source-state') !== 'loading' })()`,
      'catalogue loaded',
    )
  }

  const openRail = async (label) => {
    const ok = await js(`(() => {
      const item = [...document.querySelectorAll('.rail-item')]
        .find((el) => (el.textContent || '').includes(${JSON.stringify(label)}))
      if (!item) return false
      item.click()
      return true
    })()`)
    if (!ok) throw new Error(`rail 里没有「${label}」`)
  }

  const waitSourceSettled = () =>
    waitUntil(
      `(() => {
        const el = document.querySelector('[data-source-page]')
        if (!el) return false
        const browse = el.getAttribute('data-browse-state')
        const search = el.getAttribute('data-search-state')
        const tab = el.getAttribute('data-source-tab')
        const settled = (value) => value === 'ready' || value === 'empty' || value === 'error'
        return tab === 'search' ? settled(search) : settled(browse)
      })()`,
      'source page settled',
      30000,
    )

  const waitDetail = () =>
    waitUntil(
      `(() => { const el = document.querySelector('[data-detail-state]'); return el && (el.getAttribute('data-detail-state') === 'ready' || el.getAttribute('data-detail-state') === 'error') })()`,
      'detail settled',
      30000,
    )

  switch (scenario) {
    case 'snapshot':
      await waitEngine()
      await sleep(200)
      break

    case 'catalogue':
      await waitEngine()
      await openRail('源目录')
      await waitCatalogue()
      break

    case 'catalogue-lang': {
      const lang = args[0] || 'all'
      await waitCatalogue()
      await click(`[data-filter-lang="${lang}"]`)
      await sleep(250)
      break
    }

    case 'catalogue-name': {
      const name = args[0] || ''
      await waitCatalogue()
      await setInput('[data-source-name-filter]', name)
      await sleep(250)
      break
    }

    case 'open-source-index': {
      const index = Number.parseInt(args[0] || '0', 10)
      await waitCatalogue()
      const ok = await js(`(() => {
        const rows = [...document.querySelectorAll('[data-source-id]')]
        const row = rows[${Number.isFinite(index) ? index : 0}]
        if (!row) return false
        row.click()
        return true
      })()`)
      if (!ok) throw new Error('源目录里没有可点击的源行')
      await waitUntil(`!!document.querySelector('[data-source-page]')`, 'source page mounted')
      await waitSourceSettled()
      break
    }

    case 'open-source-id': {
      const id = args[0]
      await waitCatalogue()
      await click(`[data-source-id="${id}"]`)
      await waitUntil(`!!document.querySelector('[data-source-page]')`, 'source page mounted')
      await waitSourceSettled()
      break
    }

    case 'browse-more': {
      await waitSourceSettled()
      const before = Number(await js(`Number(document.querySelector('[data-browse-page]')?.getAttribute('data-browse-page') || 0)`))
      await click('[data-action="browse-load-more"]')
      await waitUntil(
        `(() => {
          const pager = document.querySelector('[data-browse-page]')
          if (!pager) return false
          const page = Number(pager.getAttribute('data-browse-page'))
          const button = document.querySelector('[data-action="browse-load-more"]')
          return page > ${before} || !button
        })()`,
        'browse next page',
        30000,
      )
      await sleep(200)
      break
    }

    case 'browse-order': {
      const order = args[0] || 'latest'
      await waitSourceSettled()
      await click(`[data-source-tab-button="${order}"]`)
      await waitSourceSettled()
      break
    }

    case 'browse-jump': {
      const target = String(args[0] || '1')
      await waitSourceSettled()
      await setInput('[data-browse-page-input]', target)
      await click('[data-action="browse-jump"]')
      await waitUntil(
        `(() => {
          const el = document.querySelector('[data-source-page]')
          if (!el) return false
          const state = el.getAttribute('data-browse-state')
          return state === 'ready' || state === 'empty' || state === 'error'
        })()`,
        'browse jump settled',
        40000,
      )
      await sleep(250)
      break
    }

    case 'search': {
      const keyword = args[0] || ''
      await waitSourceSettled()
      await click('[data-source-tab-button="search"]')
      await waitUntil(`!!document.querySelector('[data-source-search-input]')`, 'search form')
      await setInput('[data-source-search-input]', keyword)
      await click('[data-action="source-search-submit"]')
      await waitUntil(
        `(() => {
          const el = document.querySelector('[data-search-state]')
          if (!el) return false
          const state = el.getAttribute('data-search-state')
          return state === 'ready' || state === 'empty' || state === 'error'
        })()`,
        'search settled',
        40000,
      )
      await sleep(200)
      break
    }

    case 'open-first-manga': {
      const scope = args[0] === 'search' ? '[data-search-results]' : null
      if (args[0] === 'search') {
        await waitUntil(`!!document.querySelector('[data-search-results]')`, 'search results')
      }
      await waitSourceSettled()
      const selector = scope ? `${scope} .shelf-row` : '.manga-card'
      await js(`(() => { const el = document.querySelector(${JSON.stringify(selector)}); if (el) el.click() })()`)
      await waitUntil(`!!document.querySelector('[data-detail-state]')`, 'detail mounted')
      await waitDetail()
      break
    }

    case 'add-library':
      await waitDetail()
      await click('[data-action="add-library"]')
      await waitUntil(
        `document.querySelector('[data-detail-state]')?.getAttribute('data-detail-in-library') === 'true'`,
        'inLibrary true',
        30000,
      )
      break

    case 'remove-library':
      await waitDetail()
      await click('[data-action="remove-library"]')
      await waitUntil(
        `document.querySelector('[data-detail-state]')?.getAttribute('data-detail-in-library') === 'false'`,
        'inLibrary false',
        30000,
      )
      break

    case 'go-library':
      await openRail('书架')
      await waitUntil(`!!document.querySelector('[data-library-state]')`, 'library mounted')
      await waitUntil(
        `(() => { const el = document.querySelector('[data-library-state]'); return el && el.getAttribute('data-library-state') !== 'loading' })()`,
        'library loaded',
      )
      break

    case 'back':
      await js(`(() => {
        const el = document.querySelector('[data-action="back-from-detail"]') || document.querySelector('[data-action="back-to-catalogue"]')
        if (el) el.click()
      })()`)
      await sleep(350)
      break

    case 'click':
      await click(args[0] || '')
      await sleep(450)
      break

    case 'latency': {
      // 用 CDP 给渲染进程加固定网络延迟：抓「真实请求在途」的加载态截图。
      const latency = Number.parseInt(args[0] || '2000', 10)
      await cdp.send('Network.enable')
      await cdp.send('Network.emulateNetworkConditions', {
        offline: false,
        latency: Number.isFinite(latency) ? latency : 2000,
        downloadThroughput: -1,
        uploadThroughput: -1,
        connectionType: latency > 0 ? 'cellular3g' : 'wifi',
      })
      console.log(`T54-LATENCY ${latency}`)
      await sleep(120)
      break
    }

    case 'eval': {
      const value = await js(args.join(' '))
      console.log(`T54-EVAL ${JSON.stringify(value)}`)
      break
    }

    case 'pause-browse': {
      // 用 CDP Fetch 拦截把 /browse 请求按在「请求已发出、响应未回」的状态，
      // 让外部截图能稳定抓到 loading 态；holdMs 之后放行，页面继续用真实响应。
      const holdMs = Number.parseInt(args[0] || '9000', 10)
      await waitCatalogue()
      await cdp.send('Fetch.enable', {
        patterns: [{ urlPattern: '*/api/sources/*/browse*', requestStage: 'Request' }],
      })
      const clicked = await js(`(() => {
        const row = document.querySelector('[data-source-id]')
        if (!row) return false
        row.click()
        return true
      })()`)
      if (!clicked) throw new Error('源目录里没有可点击的源行')
      const paused = await cdp.waitEvent('Fetch.requestPaused', 25000)
      console.log(`T54-PAUSED ${String(paused.request?.url || '').replace(/token=[^&]+/, 'token=***')}`)
      await sleep(holdMs)
      await cdp.send('Fetch.continueRequest', { requestId: paused.requestId })
      await cdp.send('Fetch.disable')
      await waitUntil(`!!document.querySelector('[data-source-page]')`, 'source page mounted')
      await waitSourceSettled()
      break
    }

    default:
      throw new Error(`未知场景：${scenario}`)
  }

  await sleep(150)
  const state = await snapshot()
  console.log(`T54-STATE ${JSON.stringify(state)}`)
  cdp.close()
}

main().catch((error) => {
  console.error(`T54-ERROR ${error && error.stack ? error.stack : error}`)
  process.exit(1)
})

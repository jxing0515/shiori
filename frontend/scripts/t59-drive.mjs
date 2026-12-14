#!/usr/bin/env node
/**
 * T59 证据驱动：用 Chrome DevTools Protocol 操作真实 Electron 窗口里的「更新 / 历史」两页。
 *
 * 与 `frontend/scripts/t58-drive.mjs`、`desktop-shell/scripts/t54-drive.mjs` 同一套做法
 * （Node 内置 fetch + WebSocket，走 Runtime.evaluate；点击是真实 DOM 事件）。多出来的一件事：
 * 用 CDP `Fetch` 域把真实请求按在「已发出、未回」的状态，从而抓到加载态 / 检查进度，
 * 或者直接 failRequest 抓错误态 —— 这两种状态都不是前端假造的。
 *
 * 用法（窗口必须先启动并带 --remote-debugging-port=9222）：
 *   node scripts/t59-drive.mjs state
 *   node scripts/t59-drive.mjs rail 更新
 *   node scripts/t59-drive.mjs click "[data-update-row]"
 *   node scripts/t59-drive.mjs wait "[data-updates-page][data-updates-state=ready]"
 *   node scripts/t59-drive.mjs sleep 800
 *   node scripts/t59-drive.mjs scroll 0
 *   node scripts/t59-drive.mjs api GET /api/updates
 *   node scripts/t59-drive.mjs hold "*api/updates?page=*" 6000 rail:更新
 *   node scripts/t59-drive.mjs fail "*api/updates?page=*" rail:更新
 *   node scripts/t59-drive.mjs hold "*api/history?page=*" 6000 rail:历史
 *   node scripts/t59-drive.mjs fail "*api/history?page=*" rail:历史
 *   node scripts/t59-drive.mjs check-hold 5000
 *   node scripts/t59-drive.mjs read 0          # 从更新列表第 0 行进详情 → 读第一章
 *   node scripts/t59-drive.mjs delete-error 1
 *   node scripts/t59-drive.mjs clear-errors
 *   node scripts/t59-drive.mjs delete-history 1
 *   node scripts/t59-drive.mjs clear-history
 *
 * 每个场景结束打印一行 `T59-STATE {json}`（或 T59-API / T59-PAUSED / T59-FAILED）。
 */

const CDP_BASE = process.env.SHIORI_CDP || 'http://127.0.0.1:9222'
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

const STATE_EXPR = `JSON.stringify((() => {
  const q = (s) => document.querySelector(s)
  const attr = (s, name) => { const el = q(s); return el ? el.getAttribute(name) : null }
  const text = (s) => { const el = q(s); return el ? el.textContent.trim().replace(/\\s+/g, ' ') : null }
  const list = (s) => [...document.querySelectorAll(s)]
  const updatesRoot = q('[data-updates-page]')
  const historyRoot = q('[data-history-page]')
  return {
    url: location.href,
    viewport: { width: window.innerWidth, height: window.innerHeight, dpr: window.devicePixelRatio },
    app: {
      screen: attr('.app', 'data-screen'),
      route: attr('.app', 'data-route'),
      view: attr('.app', 'data-view'),
      engine: attr('.app', 'data-engine-state'),
    },
    title: text('.page-title'),
    layout: window.__shioriProbe ? window.__shioriProbe.layout() : null,
    updates: updatesRoot ? {
      state: attr('[data-updates-page]', 'data-updates-state'),
      count: attr('[data-updates-page]', 'data-updates-count'),
      total: attr('[data-updates-page]', 'data-updates-total'),
      loadedAt: attr('[data-updates-page]', 'data-updates-loaded-at'),
      sourcesState: attr('[data-updates-page]', 'data-updates-sources-state'),
      historyState: attr('[data-updates-page]', 'data-updates-history-state'),
      rows: list('[data-update-row]').map((el) => ({
        sourceId: el.getAttribute('data-source-id'),
        source: el.getAttribute('data-source-name'),
        current: el.getAttribute('data-current-chapter-text'),
        latest: el.getAttribute('data-latest-chapter-text'),
        enrich: el.getAttribute('data-enrich-state'),
        unread: el.getAttribute('data-unread'),
        title: (el.querySelector('.data-title') || {}).textContent,
      })),
      check: {
        phase: attr('[data-update-check-panel]', 'data-update-check-panel-phase'),
        label: text('[data-update-check-phase-label]'),
        meta: text('[data-update-check-meta]'),
        result: text('[data-update-check-result]'),
        error: text('[data-update-check-error]'),
        steps: list('.check-steps li').map((li) => (li.className || 'plain') + '|' + li.textContent.trim().slice(0, 8)),
      },
      failures: {
        state: attr('[data-update-errors]', 'data-update-errors-state'),
        total: attr('[data-update-errors]', 'data-update-errors-total'),
        count: attr('[data-update-errors]', 'data-update-errors-count'),
        readback: attr('[data-update-errors]', 'data-update-errors-readback'),
        empty: text('[data-update-errors-empty]'),
        rows: list('[data-update-error-row]').map((el) => ({
          id: el.getAttribute('data-error-id'),
          reason: (el.querySelector('[data-error-reason]') || {}).textContent,
          message: (el.querySelector('[data-error-message]') || {}).textContent,
        })),
      },
      empty: text('.page-state-empty .empty-title'),
      pageError: text('[data-page-error-text]'),
      loading: text('.page-state-loading'),
    } : null,
    history: historyRoot ? {
      state: attr('[data-history-page]', 'data-history-state'),
      count: attr('[data-history-page]', 'data-history-count'),
      total: attr('[data-history-page]', 'data-history-total'),
      loadedAt: attr('[data-history-page]', 'data-history-loaded-at'),
      readback: attr('[data-history-page]', 'data-history-readback'),
      readbackLine: text('[data-history-readback-line]'),
      groups: list('[data-history-group]').map((g) => g.getAttribute('data-history-group') + ':' + g.querySelectorAll('[data-history-row]').length),
      rows: list('[data-history-row]').map((el) => ({
        id: el.getAttribute('data-history-id'),
        chapter: el.getAttribute('data-history-chapter'),
        page: el.getAttribute('data-history-page'),
        read: el.getAttribute('data-history-read'),
        time: el.getAttribute('data-history-time'),
        progress: (el.querySelector('[data-history-progress]') || {}).textContent,
        when: (el.querySelector('.data-time') || {}).textContent,
        title: (el.querySelector('.data-title') || {}).textContent,
      })),
      clearDisabled: (() => { const el = q('[data-history-clear]'); return el ? el.disabled : null })(),
      empty: text('.page-state-empty .empty-title'),
      pageError: text('[data-page-error-text]'),
      loading: text('.page-state-loading'),
    } : null,
    detail: q('[data-detail-state]') ? {
      state: attr('[data-detail-state]', 'data-detail-state'),
      title: text('[data-detail-title]'),
      chapters: list('[data-chapter-url]').length,
    } : null,
    reader: q('.reader-shell') ? {
      state: attr('.reader-shell', 'data-reader-state'),
      index: attr('.reader-shell', 'data-reader-index'),
      pages: attr('.reader-shell', 'data-reader-page-count'),
      saved: attr('.reader-shell', 'data-reader-saved'),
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
      if (!message.method) return
      const index = eventWaiters.findIndex((waiter) => waiter.method === message.method)
      if (index >= 0) {
        const [waiter] = eventWaiters.splice(index, 1)
        clearTimeout(waiter.timer)
        waiter.resolve(message.params)
      } else {
        events.push(message)
      }
      return
    }
    if (!pending.has(message.id)) return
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
      }
      waiter.timer = setTimeout(() => {
        const index = eventWaiters.indexOf(waiter)
        if (index >= 0) eventWaiters.splice(index, 1)
        reject(new Error(`等待 CDP 事件超时：${method}`))
      }, timeoutMs)
      eventWaiters.push(waiter)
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

  return { evaluate, send, waitEvent, close: () => socket.close(), target: target.url }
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
  const text = await response.text()
  let parsed = null
  try {
    parsed = text ? JSON.parse(text) : null
  } catch {
    parsed = text
  }
  return { status: response.status, body: parsed, baseUrl: info.baseUrl, port: info.port }
}

async function main() {
  const [scenario = 'state', ...args] = process.argv.slice(2)
  const cdp = await connect()
  const js = (expression) => cdp.evaluate(expression)

  const waitUntil = async (expression, label, timeoutMs = 25000) => {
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

  const clickRail = async (label) => {
    const ok = await js(`(() => {
      const item = [...document.querySelectorAll('.rail-item')]
        .find((el) => (el.textContent || '').includes(${JSON.stringify(label)}))
      if (!item) return false
      item.click()
      return true
    })()`)
    if (!ok) throw new Error(`rail 里没有「${label}」`)
  }

  /** 触发动作：`rail:更新` 点 rail，`sel:xxx` 点选择器，空则什么都不做（调用方自己已触发）。 */
  const trigger = async (spec) => {
    if (!spec) return
    if (spec.startsWith('rail:')) {
      await clickRail(spec.slice(5))
      return
    }
    if (spec.startsWith('sel:')) {
      await click(spec.slice(4))
      return
    }
    await click(spec)
  }

  const waitEngine = () =>
    waitUntil(
      `document.querySelector('.app') && document.querySelector('.app').getAttribute('data-engine-state') === 'ready'`,
      'engine ready',
      60000,
    )

  const print = async () => {
    const value = JSON.parse(await js(STATE_EXPR))
    console.log(`T59-STATE ${JSON.stringify(value)}`)
  }

  const maskUrl = (url) => String(url || '').replace(/token=[^&]+/, 'token=***')

  switch (scenario) {
    case 'state':
      await waitEngine()
      await sleep(400)
      break

    case 'rail':
      await waitEngine()
      await clickRail(args[0])
      await sleep(900)
      break

    case 'click':
      await click(args[0])
      await sleep(700)
      break

    case 'wait':
      await waitUntil(`!!document.querySelector(${JSON.stringify(args[0])})`, args[0])
      await sleep(200)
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
      await sleep(400)
      break
    }

    case 'eval': {
      const value = await js(args.join(' '))
      console.log(`T59-EVAL ${JSON.stringify(value)}`)
      await sleep(200)
      break
    }

    case 'api': {
      const [method, path, payload] = args
      if (!method || !path) throw new Error('用法：api <METHOD> <PATH> [json]')
      const result = await engineFetch(cdp, method, path, payload ? JSON.parse(payload) : undefined)
      console.log(`T59-API ${JSON.stringify({ method, path, ...result })}`)
      cdp.close()
      return
    }

    case 'hold': {
      // 把真实请求按在「已发出、未回」：页面因此进入真实的加载/进行中状态。
      const [pattern, holdMsRaw, action] = args
      const holdMs = Number.parseInt(holdMsRaw || '6000', 10)
      await waitEngine()
      await cdp.send('Fetch.enable', { patterns: [{ urlPattern: pattern, requestStage: 'Request' }] })
      await trigger(action)
      const paused = await cdp.waitEvent('Fetch.requestPaused', 40000)
      console.log(`T59-PAUSED ${maskUrl(paused.request?.url)}`)
      await sleep(holdMs)
      await cdp.send('Fetch.continueRequest', { requestId: paused.requestId })
      await cdp.send('Fetch.disable')
      await sleep(1200)
      break
    }

    case 'fail': {
      // 让真实请求失败（渲染进程拿到的是真实的网络错误），页面进入错误态。
      const [pattern, action] = args
      await waitEngine()
      await cdp.send('Fetch.enable', { patterns: [{ urlPattern: pattern, requestStage: 'Request' }] })
      await trigger(action)
      const paused = await cdp.waitEvent('Fetch.requestPaused', 40000)
      console.log(`T59-FAILED ${maskUrl(paused.request?.url)}`)
      await cdp.send('Fetch.failRequest', { requestId: paused.requestId, errorReason: 'Failed' })
      await cdp.send('Fetch.disable')
      await sleep(1200)
      break
    }

    case 'check-hold': {
      // 按住 POST /api/updates/check 本身：按钮已点、请求在途、进度面板在跑真实计时。
      const holdMs = Number.parseInt(args[0] || '6000', 10)
      await waitUntil(
        `(() => { const el = document.querySelector('[data-updates-page]'); return el && el.getAttribute('data-updates-state') === 'ready' })()`,
        'updates ready',
        30000,
      )
      await cdp.send('Fetch.enable', { patterns: [{ urlPattern: '*/api/updates/check*', requestStage: 'Request' }] })
      await click('[data-update-check]')
      const paused = await cdp.waitEvent('Fetch.requestPaused', 40000)
      console.log(`T59-PAUSED ${maskUrl(paused.request?.url)}`)
      await sleep(holdMs)
      await cdp.send('Fetch.continueRequest', { requestId: paused.requestId })
      await cdp.send('Fetch.disable')
      await waitUntil(
        `(() => { const el = document.querySelector('[data-update-check-panel]'); return el && el.getAttribute('data-update-check-panel-phase') === 'done' })()`,
        'check done',
        120000,
      )
      await sleep(800)
      break
    }

    case 'read': {
      // 从更新列表第 N 行进入详情 → 打开第一章 → 翻一页 → Esc（写进度）→ Esc（回更新页）。
      const index = Number.parseInt(args[0] || '0', 10)
      await waitUntil(
        `document.querySelectorAll('[data-update-row]').length > ${index}`,
        'update rows',
        30000,
      )
      const opened = await js(`(() => {
        const rows = document.querySelectorAll('[data-update-row]')
        const row = rows[${index}]
        if (!row) return false
        row.click()
        return true
      })()`)
      if (!opened) throw new Error(`没有第 ${index} 行`)
      await waitUntil(`!!document.querySelector('[data-detail-state]')`, 'detail mounted')
      await waitUntil(
        `(() => { const el = document.querySelector('[data-detail-state]'); const s = el && el.getAttribute('data-detail-state'); return s === 'ready' || s === 'error' })()`,
        'detail settled',
        40000,
      )
      const clickedChapter = await js(`(() => {
        const el = document.querySelector('[data-chapter-url] .chapter-hit, .chapter-hit')
        if (!el) return false
        el.click()
        return true
      })()`)
      if (!clickedChapter) throw new Error('详情里没有章节行')
      await waitUntil(`!!document.querySelector('.reader-shell')`, 'reader mounted')
      await waitUntil(
        `(() => { const el = document.querySelector('.reader-shell'); const s = el && el.getAttribute('data-reader-state'); return s === 'ready' || s === 'empty' || s === 'error' })()`,
        'reader settled',
        40000,
      )
      await sleep(500)
      await js(`window.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowRight', bubbles: true }))`)
      await sleep(600)
      await js(`window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))`)
      await sleep(900)
      await js(`window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))`)
      await sleep(900)
      break
    }

    case 'delete-error': {
      const id = args[0]
      await waitUntil(`!!document.querySelector('[data-update-error-dismiss="${id}"]')`, `error row ${id}`)
      await click(`[data-update-error-dismiss="${id}"]`)
      await waitUntil(
        `(() => { const el = document.querySelector('[data-update-errors]'); return el && (el.getAttribute('data-update-errors-readback') || '').includes('删除失败记录') })()`,
        'failures readback',
        30000,
      )
      break
    }

    case 'clear-errors': {
      await waitUntil(`!!document.querySelector('[data-update-errors-clear]')`, 'clear button')
      await click('[data-update-errors-clear]')
      await waitUntil(`!!document.querySelector('[data-update-errors-confirm]')`, 'confirm strip')
      await click('[data-update-errors-confirm] .btn-primary')
      await waitUntil(
        `(() => { const el = document.querySelector('[data-update-errors]'); return el && (el.getAttribute('data-update-errors-readback') || '').includes('清空失败列表') })()`,
        'failures readback',
        30000,
      )
      break
    }

    case 'delete-history': {
      const id = args[0]
      await waitUntil(`!!document.querySelector('[data-history-delete="${id}"]')`, `history row ${id}`)
      await click(`[data-history-delete="${id}"]`)
      await waitUntil(
        `(() => { const el = document.querySelector('[data-history-page]'); return el && (el.getAttribute('data-history-readback') || '').includes('删除历史') })()`,
        'history readback',
        30000,
      )
      break
    }

    case 'clear-history': {
      await waitUntil(`!!document.querySelector('[data-history-clear]')`, 'clear button')
      await click('[data-history-clear]')
      await waitUntil(`!!document.querySelector('[data-history-confirm]')`, 'confirm strip')
      await click('[data-history-confirm] .btn-primary')
      await waitUntil(
        `(() => { const el = document.querySelector('[data-history-page]'); return el && (el.getAttribute('data-history-readback') || '').includes('清空历史') })()`,
        'history readback',
        30000,
      )
      break
    }

    case 'esc': {
      await js(`window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))`)
      await sleep(800)
      break
    }

    case 'key': {
      await js(`window.dispatchEvent(new KeyboardEvent('keydown', { key: ${JSON.stringify(args[0])}, bubbles: true }))`)
      await sleep(800)
      break
    }

    default:
      throw new Error(`未知场景：${scenario}`)
  }

  await print()
  cdp.close()
}

main().catch((error) => {
  console.error(`[t59-drive] ${error.message}`)
  process.exit(1)
})

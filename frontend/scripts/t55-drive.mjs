#!/usr/bin/env node
/**
 * T55 阅读器证据驱动（CDP）。
 *
 * 为什么不用 Playwright：T54 已经确认本机 Playwright 的 greenlet 在 Python 3.14 下不可用；
 * 这里只用 Node 内置的 fetch + WebSocket，走 CDP 的 Runtime.evaluate / Input.dispatch*，
 * 键盘与滚轮都是真实输入事件（会经过页面的 keydown / wheel 监听），不是直接改 React 状态。
 *
 * 用法（窗口需带 --remote-debugging-port=9222 启动）：
 *   node scripts/t55-drive.mjs nav-reader        # 源目录 → 源 → 第一本漫画 → 详情 → 第一章 → 阅读器
 *   node scripts/t55-drive.mjs state             # 打印一行 T55-STATE {json}
 *   node scripts/t55-drive.mjs key ArrowRight 3  # 真实键事件（Escape/ArrowLeft/ArrowRight/PageUp/PageDown）
 *   node scripts/t55-drive.mjs wheel 600 20 30   # 真实滚轮事件（deltaY、次数、间隔 ms）
 *   node scripts/t55-drive.mjs mode continuous   # 点「单页/长条」按钮
 *   node scripts/t55-drive.mjs exit              # 真实 Escape → 等待回到详情页
 *   node scripts/t55-drive.mjs memory            # GC 后读 performance.memory + DOM 页数
 *   node scripts/t55-drive.mjs storm 240 600     # 连续滚轮压测，采样 DOM 页数峰值与 GC 后堆大小
 *   node scripts/t55-drive.mjs reenter           # 详情页再次点第一章
 *   node scripts/t55-drive.mjs detail            # 只打印详情页状态（已读标记）
 *   node scripts/t55-drive.mjs hold-pages        # CDP Fetch 按住 /api/reader/pages（加载态取证，T55_HOLD_MS）
 *   node scripts/t55-drive.mjs fail-pages        # 让第一次页列表请求失败（错误态 + 重试按钮）
 *   node scripts/t55-drive.mjs retry-pages       # 点错误页的「重试」
 *
 * 每个场景结束打印一行 `T55-STATE {json}`；外层 PowerShell 用 capture-window.ps1 抓真实屏幕像素。
 */

const CDP_BASE = process.env.SHIORI_CDP || 'http://127.0.0.1:9222'
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

const STATE_EXPR = `JSON.stringify((() => {
  const q = (selector) => document.querySelector(selector)
  const attr = (selector, name) => {
    const el = q(selector)
    return el ? el.getAttribute(name) : null
  }
  const numbers = (selector, name) => [...document.querySelectorAll(selector)].map((el) => ({
    [name]: el.getAttribute(name),
  }))
  const strip = q('[data-reader-strip]')
  const reader = q('.reader-shell')
  return {
    url: location.href,
    viewport: { width: window.innerWidth, height: window.innerHeight, dpr: window.devicePixelRatio },
    app: {
      screen: attr('.app', 'data-screen'),
      route: attr('.app', 'data-route'),
      engine: attr('.app', 'data-engine-state'),
    },
    reader: reader ? {
      state: reader.getAttribute('data-reader-state'),
      mode: reader.getAttribute('data-reader-mode'),
      index: Number(reader.getAttribute('data-reader-index')),
      pageCount: Number(reader.getAttribute('data-reader-page-count')),
      domPages: Number(reader.getAttribute('data-reader-dom-pages')),
      windowFirst: Number(reader.getAttribute('data-reader-window-first')),
      windowLast: Number(reader.getAttribute('data-reader-window-last')),
      saved: reader.getAttribute('data-reader-saved'),
      chapter: reader.getAttribute('data-reader-chapter'),
      counter: q('[data-reader-counter]') ? q('[data-reader-counter]').textContent.trim() : null,
      saveText: q('[data-reader-save-state]') ? q('[data-reader-save-state]').textContent.trim() : null,
      chapterName: q('[data-reader-chapter-name]') ? q('[data-reader-chapter-name]').textContent.trim() : null,
      renderedPages: [...document.querySelectorAll('[data-reader-page-index]')].map((el) => Number(el.getAttribute('data-reader-page-index'))),
      images: document.querySelectorAll('.reader-single img, .reader-strip-page img').length,
      strip: strip ? {
        scrollTop: Math.round(strip.scrollTop),
        clientHeight: strip.clientHeight,
        scrollHeight: strip.scrollHeight,
      } : null,
      error: q('[data-reader-error]') ? q('[data-reader-error]').textContent.trim().slice(0, 300) : null,
      empty: !!q('[data-reader-empty]'),
    } : null,
    detail: q('[data-detail-state]') ? {
      state: attr('[data-detail-state]', 'data-detail-state'),
      source: attr('[data-detail-state]', 'data-detail-source'),
      inLibrary: attr('[data-detail-state]', 'data-detail-in-library'),
      title: q('[data-detail-title]') ? q('[data-detail-title]').textContent.trim() : null,
      progress: q('[data-detail-progress]') ? q('[data-detail-progress]').textContent.trim() : null,
      chapters: [...document.querySelectorAll('[data-chapter-url]')].slice(0, 4).map((row) => ({
        url: row.getAttribute('data-chapter-url'),
        read: row.getAttribute('data-chapter-read'),
        pages: row.getAttribute('data-chapter-pages'),
        state: row.querySelector('.chapter-state') ? row.querySelector('.chapter-state').textContent.trim() : null,
      })),
      note: q('[data-detail-progress]') ? null : null,
    } : null,
  }
})())`

const KEY_CODES = {
  Escape: 27,
  ArrowLeft: 37,
  ArrowUp: 38,
  ArrowRight: 39,
  ArrowDown: 40,
  PageUp: 33,
  PageDown: 34,
  Home: 36,
  End: 35,
}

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
    const entry = pending.get(message.id)
    if (!entry) return
    pending.delete(message.id)
    if (message.error) entry.reject(new Error(JSON.stringify(message.error)))
    else entry.resolve(message.result)
  })

  const waitEvent = (method, timeoutMs = 20000) =>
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

  return { send, evaluate, waitEvent, close: () => socket.close(), target: target.url }
}

async function main() {
  const [scenario = 'state', ...args] = process.argv.slice(2)
  const cdp = await connect()
  const js = (expression) => cdp.evaluate(expression)

  const waitUntil = async (expression, label, timeoutMs = 30000) => {
    const deadline = Date.now() + timeoutMs
    while (Date.now() < deadline) {
      if (await js(expression)) return true
      await sleep(120)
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

  const waitEngine = () =>
    waitUntil(
      `document.querySelector('.app') && document.querySelector('.app').getAttribute('data-engine-state') === 'ready'`,
      'engine ready',
      40000,
    )

  const waitReaderSettled = () =>
    waitUntil(
      `(() => {
        const el = document.querySelector('[data-reader-state]')
        if (!el) return false
        const state = el.getAttribute('data-reader-state')
        return state === 'ready' || state === 'error' || state === 'empty'
      })()`,
      'reader settled',
      30000,
    )

  const waitReaderReady = () =>
    waitUntil(
      `(() => {
        const el = document.querySelector('[data-reader-state]')
        return el && el.getAttribute('data-reader-state') === 'ready'
      })()`,
      'reader ready',
      30000,
    )

  const waitDetail = () =>
    waitUntil(
      `(() => {
        const el = document.querySelector('[data-detail-state]')
        const state = el && el.getAttribute('data-detail-state')
        return state === 'ready' || state === 'error'
      })()`,
      'detail settled',
      30000,
    )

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

  const key = async (name, times = 1, intervalMs = 120) => {
    const code = KEY_CODES[name]
    if (code == null) throw new Error(`不支持的按键：${name}`)
    for (let i = 0; i < times; i += 1) {
      const base = { key: name, code: name, windowsVirtualKeyCode: code, nativeVirtualKeyCode: code }
      await cdp.send('Input.dispatchKeyEvent', { type: 'keyDown', ...base })
      await cdp.send('Input.dispatchKeyEvent', { type: 'keyUp', ...base })
      await sleep(intervalMs)
    }
  }

  const wheel = async (deltaY, times = 1, intervalMs = 40) => {
    const size = await js(`({ width: window.innerWidth, height: window.innerHeight })`)
    const x = Math.round(size.width / 2)
    const y = Math.round(size.height / 2)
    for (let i = 0; i < times; i += 1) {
      await cdp.send('Input.dispatchMouseEvent', {
        type: 'mouseWheel',
        x,
        y,
        deltaX: 0,
        deltaY,
        modifiers: 0,
      })
      await sleep(intervalMs)
    }
  }

  const memory = async () => {
    await cdp.send('HeapProfiler.enable').catch(() => undefined)
    await cdp.send('HeapProfiler.collectGarbage').catch(() => undefined)
    await cdp.send('Performance.enable').catch(() => undefined)
    await sleep(150)
    // `performance.memory` 在 Chromium 里被量化（常见 10 MB 一档），对「有没有持续增长」不够用；
    // CDP 的 Runtime.getHeapUsage 是未量化的 usedSize，两组一起给出。
    const heapUsage = await cdp.send('Runtime.getHeapUsage').catch(() => null)
    const metrics = await cdp.send('Performance.getMetrics').catch(() => null)
    const metricValue = (name) => {
      const found = metrics && metrics.metrics ? metrics.metrics.find((item) => item.name === name) : null
      return found ? found.value : null
    }
    const dom = await js(`(() => {
      const reader = document.querySelector('.reader-shell')
      const strip = document.querySelector('[data-reader-strip]')
      const memory = performance.memory
      return {
        usedJSHeapSize: memory ? memory.usedJSHeapSize : null,
        totalJSHeapSize: memory ? memory.totalJSHeapSize : null,
        mode: reader ? reader.getAttribute('data-reader-mode') : null,
        index: reader ? Number(reader.getAttribute('data-reader-index')) : null,
        domPages: document.querySelectorAll('[data-reader-page-index]').length,
        domImages: document.querySelectorAll('.reader-strip-page img, .reader-single img').length,
        stripScrollTop: strip ? Math.round(strip.scrollTop) : null,
        stripScrollHeight: strip ? strip.scrollHeight : null,
      }
    })()`)
    return {
      ...dom,
      cdpHeapUsedSize: heapUsage ? heapUsage.usedSize : null,
      cdpHeapTotalSize: heapUsage ? heapUsage.totalSize : null,
      cdpEmbedderHeapUsedSize: heapUsage ? heapUsage.embedderHeapUsedSize : null,
      performanceMetricJSHeapUsedSize: metricValue('JSHeapUsedSize'),
      performanceMetricNodes: metricValue('Nodes'),
      performanceMetricDocuments: metricValue('Documents'),
    }
  }

  const navigateToReader = async () => {
    await waitEngine()
    await openRail('源目录')
    await waitUntil(
      `(() => {
        const el = document.querySelector('[data-source-state]')
        return el && el.getAttribute('data-source-state') !== 'loading'
      })()`,
      'catalogue loaded',
    )
    const sourceId = await js(`(() => {
      const el = document.querySelector('[data-source-id]')
      if (!el) return null
      el.click()
      return el.getAttribute('data-source-id')
    })()`)
    if (!sourceId) throw new Error('源目录里没有源')
    await waitUntil(
      `(() => {
        const el = document.querySelector('[data-source-page]')
        const state = el && el.getAttribute('data-browse-state')
        return state === 'ready' || state === 'error' || state === 'empty'
      })()`,
      'browse settled',
    )
    await click('[data-manga-id]')
    await waitDetail()
    await click('[data-action="open-chapter"]')
    await waitReaderSettled()
    return { sourceId }
  }

  const printState = async (extra = {}) => {
    const raw = await js(STATE_EXPR)
    console.log(`T55-STATE ${JSON.stringify({ ...JSON.parse(raw), ...extra })}`)
  }

  switch (scenario) {
    case 'state':
      await printState()
      break

    case 'nav-reader': {
      const info = await navigateToReader()
      await printState({ action: 'nav-reader', sourceId: info.sourceId })
      break
    }

    case 'key': {
      const name = args[0] || 'ArrowRight'
      const times = Number.parseInt(args[1] || '1', 10)
      await key(name, times)
      await sleep(400)
      await printState({ action: `key ${name} x${times}` })
      break
    }

    case 'wheel': {
      const deltaY = Number.parseInt(args[0] || '600', 10)
      const times = Number.parseInt(args[1] || '1', 10)
      const interval = Number.parseInt(args[2] || '40', 10)
      await wheel(deltaY, times, interval)
      await sleep(400)
      await printState({ action: `wheel ${deltaY} x${times}` })
      break
    }

    case 'mode': {
      const target = args[0] === 'continuous' ? 'continuous' : 'single'
      await click(`[data-reader-mode-button="${target}"]`)
      await sleep(650)
      await printState({ action: `mode ${target}` })
      break
    }

    case 'exit': {
      await key('Escape')
      await waitDetail()
      await sleep(500)
      await printState({ action: 'exit' })
      break
    }

    case 'detail':
      await waitDetail()
      await printState({ action: 'detail' })
      break

    case 'reenter': {
      await click('[data-action="open-chapter"]')
      await waitReaderReady()
      await sleep(350)
      await printState({ action: 'reenter' })
      break
    }

    case 'memory': {
      const reading = await memory()
      console.log(`T55-MEMORY ${JSON.stringify(reading)}`)
      break
    }

    case 'storm': {
      const events = Number.parseInt(args[0] || '240', 10)
      const deltaY = Number.parseInt(args[1] || '600', 10)
      const before = await memory()
      let maxDomPages = 0
      let maxDomImages = 0
      for (let i = 0; i < events; i += 1) {
        await wheel(deltaY, 1, 0)
        if (i % 10 === 0) {
          const sample = await js(`({
            domPages: document.querySelectorAll('[data-reader-page-index]').length,
            domImages: document.querySelectorAll('.reader-strip-page img, .reader-single img').length,
          })`)
          maxDomPages = Math.max(maxDomPages, sample.domPages)
          maxDomImages = Math.max(maxDomImages, sample.domImages)
        }
      }
      await sleep(600)
      const after = await memory()
      const heapDelta =
        before.cdpHeapUsedSize != null && after.cdpHeapUsedSize != null
          ? after.cdpHeapUsedSize - before.cdpHeapUsedSize
          : null
      console.log(
        `T55-STORM ${JSON.stringify({
          events,
          deltaY,
          maxDomPages,
          maxDomImages,
          before,
          after,
          heapDelta,
        })}`,
      )
      break
    }

    case 'hold-pages': {
      // 首屏加载态取证：CDP Fetch 把 /api/reader/pages 按在请求阶段，页面显示骨架屏；
      // 外部脚本截图后本进程继续放行（T55_HOLD_MS 控制按住时长）。
      await cdp.send('Fetch.enable', {
        patterns: [{ urlPattern: '*api/reader/pages*', requestStage: 'Request' }],
      })
      await click('[data-action="open-chapter"]')
      const paused = await cdp.waitEvent('Fetch.requestPaused', 20000)
      console.log(`T55-PAUSED ${paused.request.url}`)
      const holdMs = Number.parseInt(process.env.T55_HOLD_MS || '7000', 10)
      await sleep(holdMs)
      await cdp.send('Fetch.continueRequest', { requestId: paused.requestId })
      await cdp.send('Fetch.disable').catch(() => undefined)
      await waitReaderSettled()
      await printState({ action: 'hold-pages' })
      break
    }

    case 'fail-pages': {
      // 失败态取证：第一个页列表请求直接失败 → 阅读器错误页；然后点「重试」（Fetch 已关闭）。
      await cdp.send('Fetch.enable', {
        patterns: [{ urlPattern: '*api/reader/pages*', requestStage: 'Request' }],
      })
      await click('[data-action="open-chapter"]')
      const paused = await cdp.waitEvent('Fetch.requestPaused', 20000)
      await cdp.send('Fetch.failRequest', {
        requestId: paused.requestId,
        errorReason: 'Failed',
      })
      await cdp.send('Fetch.disable').catch(() => undefined)
      await waitUntil(
        `(() => {
          const el = document.querySelector('[data-reader-state]')
          return el && el.getAttribute('data-reader-state') === 'error'
        })()`,
        'reader error',
        20000,
      )
      await printState({ action: 'fail-pages' })
      break
    }

    case 'retry-pages': {
      await click('[data-action="reader-retry"]')
      await waitReaderSettled()
      await sleep(350)
      await printState({ action: 'retry-pages' })
      break
    }

    case 'raw': {
      const value = await js(args.join(' '))
      console.log(`T55-RAW ${JSON.stringify(value)}`)
      break
    }

    default:
      throw new Error(`未知场景：${scenario}`)
  }

  cdp.close()
}

main().catch((error) => {
  console.error(`T55-ERROR ${error.message}`)
  process.exit(1)
})

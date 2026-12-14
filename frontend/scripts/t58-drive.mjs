#!/usr/bin/env node
/**
 * T58 证据驱动：用 Chrome DevTools Protocol 操作真实 Electron 窗口里的「更多 / 设置 / 关于」。
 *
 * 与 `desktop-shell/scripts/t54-drive.mjs` 同一套做法（Node 内置 fetch + WebSocket，走
 * `Runtime.evaluate`）；差别只在场景集合与状态字段：
 *  - 设置页的每个控件都有 `data-setting-*` 属性，这里点的是真实 DOM；
 *  - `api` 场景直接用渲染进程拿到的握手信息向引擎发 HTTP 请求，所以「设置写进引擎」是
 *    从引擎读回来的，不是前端内存里的回显。
 *
 * 用法（窗口必须先启动并带 --remote-debugging-port=9222）：
 *   node scripts/t58-drive.mjs state
 *   node scripts/t58-drive.mjs rail more
 *   node scripts/t58-drive.mjs more settings
 *   node scripts/t58-drive.mjs settings-nav appearance
 *   node scripts/t58-drive.mjs setting-choice themeMode light
 *   node scripts/t58-drive.mjs toggle amoledDark
 *   node scripts/t58-drive.mjs select libraryColumns 4
 *   node scripts/t58-drive.mjs setting-text downloadDirectory "D:\\x"
 *   node scripts/t58-drive.mjs setting-save downloadDirectory
 *   node scripts/t58-drive.mjs click "[data-more-entry=about]"
 *   node scripts/t58-drive.mjs wait "[data-about-body][data-about-state=ready]"
 *   node scripts/t58-drive.mjs sleep 500
 *   node scripts/t58-drive.mjs esc
 *   node scripts/t58-drive.mjs library
 *   node scripts/t58-drive.mjs open-first-manga
 *   node scripts/t58-drive.mjs open-first-chapter
 *   node scripts/t58-drive.mjs exit-reader
 *   node scripts/t58-drive.mjs api GET /api/settings
 *   node scripts/t58-drive.mjs api PUT /api/settings {"themeMode":"light"}
 *
 * 每个场景结束打印一行 `T58-STATE {json}`。
 */

const CDP_BASE = process.env.SHIORI_CDP || 'http://127.0.0.1:9222'
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

const STATE_EXPR = `JSON.stringify((() => {
  const q = (s) => document.querySelector(s)
  const attr = (s, name) => { const el = q(s); return el ? el.getAttribute(name) : null }
  const text = (s) => { const el = q(s); return el ? el.textContent.trim() : null }
  const checked = (s) => { const el = q(s); return el ? !!el.checked : null }
  const settingsValues = {}
  for (const el of document.querySelectorAll('[data-setting-row]')) {
    const key = el.getAttribute('data-setting-row')
    const toggle = el.querySelector('[data-setting-toggle]')
    const select = el.querySelector('[data-setting-select]')
    const active = el.querySelector('[data-setting-choice].is-active')
    const color = el.querySelector('[data-setting-color]')
    const inputText = el.querySelector('[data-setting-text]')
    if (toggle) settingsValues[key] = !!toggle.checked
    else if (select) settingsValues[key] = select.value
    else if (active) settingsValues[key] = active.getAttribute('data-choice')
    else if (color) settingsValues[key] = color.value
    else if (inputText) settingsValues[key] = inputText.value
  }
  const reader = q('.reader-shell')
  return {
    url: location.href,
    viewport: { width: window.innerWidth, height: window.innerHeight, dpr: window.devicePixelRatio },
    theme: {
      mode: document.documentElement.dataset.theme,
      preset: document.documentElement.dataset.preset,
      amoled: document.documentElement.dataset.amoled,
      accent: getComputedStyle(document.documentElement).getPropertyValue('--accent').trim(),
    },
    app: {
      screen: attr('.app', 'data-screen'),
      route: attr('.app', 'data-route'),
      view: attr('.app', 'data-view'),
      engine: attr('.app', 'data-engine-state'),
    },
    title: text('.page-title'),
    layout: window.__shioriProbe ? window.__shioriProbe.layout() : null,
    more: q('[data-more-hub]') ? {
      count: attr('[data-more-hub]', 'data-more-count'),
      entries: [...document.querySelectorAll('[data-more-entry]')].map((el) => el.getAttribute('data-more-entry')),
    } : null,
    settings: q('[data-settings-page]') ? {
      category: attr('[data-settings-page]', 'data-settings-category'),
      state: attr('[data-settings-page]', 'data-settings-state'),
      nav: [...document.querySelectorAll('[data-settings-nav]')].map((el) => el.getAttribute('data-settings-nav')),
      save: attr('[data-settings-save]', 'data-settings-save'),
      values: settingsValues,
      readonly: [...document.querySelectorAll('[data-setting-readonly]')].map((el) => el.textContent.trim()),
      endpoint: text('.settings-endpoint'),
    } : null,
    about: q('[data-about-body]') ? {
      state: attr('[data-about-body]', 'data-about-state'),
      facts: [...document.querySelectorAll('[data-about]')].map((el) => ({
        key: el.getAttribute('data-about'),
        value: (el.querySelector('dd') || {}).textContent ? el.querySelector('dd').textContent.trim() : null,
      })),
    } : null,
    library: q('[data-library-state]') ? {
      state: attr('[data-library-state]', 'data-library-state'),
      cards: document.querySelectorAll('.manga-card').length,
      columnsAttr: attr('[data-columns]', 'data-columns'),
      gridTemplate: q('[data-columns]') ? getComputedStyle(q('[data-columns]')).gridTemplateColumns : null,
      badges: {
        unread: document.querySelectorAll('.badge-unread').length,
        local: document.querySelectorAll('.badge-local').length,
        language: document.querySelectorAll('.cover-lang').length,
        download: document.querySelectorAll('[data-card-badge=download]').length,
        categories: document.querySelectorAll('[data-card-categories]').length,
        sourceSub: [...document.querySelectorAll('.card-sub')].slice(0, 2).map((el) => el.textContent.trim()),
      },
    } : null,
    updates: q('[data-updates-page]') ? {
      state: attr('[data-updates-page]', 'data-updates-state'),
      count: attr('[data-updates-page]', 'data-updates-count'),
      total: attr('[data-updates-page]', 'data-updates-total'),
      rows: document.querySelectorAll('[data-update-row]').length,
      errors: attr('[data-update-errors]', 'data-update-errors-state'),
    } : null,
    history: q('[data-history-page]') ? {
      state: attr('[data-history-page]', 'data-history-state'),
      count: attr('[data-history-page]', 'data-history-count'),
      rows: document.querySelectorAll('[data-history-row]').length,
      clearDisabled: (() => { const el = q('[data-history-clear]'); return el ? el.disabled : null })(),
    } : null,
    categories: q('[data-categories-page]') ? {
      state: attr('[data-categories-page]', 'data-categories-state'),
      count: attr('[data-categories-page]', 'data-categories-count'),
      rows: document.querySelectorAll('[data-category-row]').length,
      names: [...document.querySelectorAll('.category-name')].map((el) => el.textContent.trim()),
    } : null,
    statistics: q('[data-statistics-page]') ? {
      state: attr('[data-statistics-page]', 'data-statistics-state'),
      empty: attr('[data-statistics-page]', 'data-statistics-empty'),
      values: [...document.querySelectorAll('[data-stat]')].map((el) => el.getAttribute('data-stat') + '=' + (el.querySelector('.stat-value') || {}).textContent),
    } : null,
    storage: q('[data-storage-page]') ? {
      state: attr('[data-storage-page]', 'data-storage-state'),
      available: attr('[data-storage-page]', 'data-storage-available'),
      dirs: [...document.querySelectorAll('[data-storage-dir]')].map((el) => el.getAttribute('data-storage-dir') + '=' + el.querySelector('code').textContent),
    } : null,
    extensions: q('[data-extensions-page]') ? {
      state: attr('[data-extensions-page]', 'data-extensions-state'),
      count: attr('[data-extensions-page]', 'data-extensions-count'),
      rows: document.querySelectorAll('[data-extension-row]').length,
    } : null,
    downloads: q('[data-downloads-page]') ? {
      state: attr('[data-downloads-page]', 'data-downloads-state'),
      implemented: attr('[data-downloads-page]', 'data-downloads-implemented'),
    } : null,
    reader: reader ? {
      mode: reader.getAttribute('data-reader-mode'),
      direction: reader.getAttribute('data-reader-direction'),
      index: reader.getAttribute('data-reader-index'),
      pages: reader.getAttribute('data-reader-page-count'),
      state: reader.getAttribute('data-reader-state'),
      saved: reader.getAttribute('data-reader-saved'),
    } : null,
    detail: q('[data-detail-state]') ? {
      state: attr('[data-detail-state]', 'data-detail-state'),
      title: text('[data-detail-title]'),
      chapters: document.querySelectorAll('[data-chapter-url]').length,
    } : null,
    toasts: [...document.querySelectorAll('.toast')].map((el) => el.textContent.trim()),
  }
})())`

async function connect() {
  const response = await fetch(`${CDP_BASE}/json/list`)
  if (!response.ok) throw new Error(`CDP /json/list HTTP ${response.status}`)
  const targets = await response.json()
  const target =
    targets.find((item) => item.type === 'page' && /index\.wired-\d+\.html/.test(item.url || '')) ||
    targets.find((item) => item.type === 'page' && /index\./.test(item.url || '')) ||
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
  const text = await response.text()
  let parsed = null
  try {
    parsed = text ? JSON.parse(text) : null
  } catch {
    parsed = text
  }
  return { status: response.status, body: parsed, baseUrl: info.baseUrl, port: info.port, version: info.version }
}

async function main() {
  const [scenario = 'state', ...args] = process.argv.slice(2)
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
      el.scrollIntoView({ block: 'center' })
      el.click()
      return true
    })()`)
    if (!ok) throw new Error(`找不到可点击元素：${selector}`)
  }

  const state = async () => JSON.parse(await js(STATE_EXPR))

  const print = async () => {
    const value = await state()
    console.log(`T58-STATE ${JSON.stringify(value)}`)
  }

  const waitEngine = () =>
    waitUntil(
      `document.querySelector('.app') && document.querySelector('.app').getAttribute('data-engine-state') === 'ready'`,
      'engine ready',
      60000,
    )

  switch (scenario) {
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

    case 'state':
      await waitEngine()
      await sleep(300)
      break

    case 'rail': {
      const label = args[0]
      await waitEngine()
      const ok = await js(`(() => {
        const item = [...document.querySelectorAll('.rail-item')]
          .find((el) => (el.textContent || '').includes(${JSON.stringify(label)}))
        if (!item) return false
        item.click()
        return true
      })()`)
      if (!ok) throw new Error(`rail 里没有「${label}」`)
      await sleep(600)
      break
    }

    case 'more': {
      const entry = args[0]
      await waitEngine()
      await click(`[data-more-entry="${entry}"]`)
      await waitUntil(`!!document.querySelector('[data-more-entry="${entry}"]') === false || true`, 'after more click', 3000)
      await sleep(900)
      break
    }

    case 'click': {
      await click(args[0])
      await sleep(600)
      break
    }

    case 'wait': {
      await waitUntil(`!!document.querySelector(${JSON.stringify(args[0])})`, `selector ${args[0]}`, 20000)
      await sleep(200)
      break
    }

    case 'sleep':
      await sleep(Number.parseInt(args[0] || '500', 10))
      break

    case 'settings-nav': {
      const id = args[0]
      await waitUntil(`!!document.querySelector('[data-settings-page]')`, 'settings page', 20000)
      await click(`[data-settings-nav="${id}"]`)
      await waitUntil(
        `document.querySelector('[data-settings-page]').getAttribute('data-settings-category') === ${JSON.stringify(id)}`,
        `settings category ${id}`,
      )
      break
    }

    case 'setting-choice': {
      const [key, choice] = args
      await click(`[data-setting-choice="${key}"][data-choice="${choice}"]`)
      await sleep(700)
      break
    }

    case 'toggle': {
      const key = args[0]
      await click(`[data-setting-toggle="${key}"]`)
      await sleep(700)
      break
    }

    case 'select': {
      const [key, value] = args
      const ok = await js(`(() => {
        const el = document.querySelector('[data-setting-select="${key}"]')
        if (!el) return false
        const setter = Object.getOwnPropertyDescriptor(window.HTMLSelectElement.prototype, 'value').set
        setter.call(el, ${JSON.stringify(value)})
        el.dispatchEvent(new Event('change', { bubbles: true }))
        return true
      })()`)
      if (!ok) throw new Error(`找不到下拉框：${key}`)
      await sleep(700)
      break
    }

    case 'text': {
      const [selector, value] = args
      const ok = await js(`(() => {
        const el = document.querySelector(${JSON.stringify(selector)})
        if (!el) return false
        const setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set
        setter.call(el, ${JSON.stringify(value || '')})
        el.dispatchEvent(new Event('input', { bubbles: true }))
        return true
      })()`)
      if (!ok) throw new Error(`找不到输入框：${selector}`)
      await sleep(200)
      break
    }

    case 'setting-text': {
      const [key, value] = args
      const ok = await js(`(() => {
        const el = document.querySelector('[data-setting-text="${key}"]')
        if (!el) return false
        const setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set
        setter.call(el, ${JSON.stringify(value || '')})
        el.dispatchEvent(new Event('input', { bubbles: true }))
        return true
      })()`)
      if (!ok) throw new Error(`找不到设置输入框：${key}`)
      await sleep(200)
      break
    }

    case 'setting-save':
      await click(`[data-setting-save="${args[0]}"]`)
      await sleep(900)
      break

    case 'library': {
      await waitEngine()
      await js(`(() => {
        const item = [...document.querySelectorAll('.rail-item')]
          .find((el) => (el.textContent || '').includes('书架'))
        if (item) item.click()
        return !!item
      })()`)
      await waitUntil(`!!document.querySelector('[data-library-state]')`, 'library page', 20000)
      await waitUntil(
        `(() => { const el = document.querySelector('[data-library-state]'); return el && el.getAttribute('data-library-state') === 'ready' })()`,
        'library ready',
        30000,
      )
      await sleep(400)
      break
    }

    case 'open-first-manga': {
      await click('.manga-card')
      await waitUntil(`!!document.querySelector('[data-detail-state]')`, 'detail', 20000)
      await waitUntil(
        `(() => { const el = document.querySelector('[data-detail-state]'); const s = el && el.getAttribute('data-detail-state'); return s === 'ready' || s === 'error' })()`,
        'detail settled',
        30000,
      )
      break
    }

    case 'open-first-chapter': {
      await click('[data-chapter-url] .chapter-hit, .chapter-hit')
      await waitUntil(`!!document.querySelector('.reader-shell')`, 'reader', 20000)
      await waitUntil(
        `(() => { const el = document.querySelector('.reader-shell'); const s = el && el.getAttribute('data-reader-state'); return s === 'ready' || s === 'empty' || s === 'error' })()`,
        'reader settled',
        30000,
      )
      await sleep(600)
      break
    }

    case 'exit-reader':
      await click('[data-action="reader-exit"]')
      await sleep(700)
      break

    case 'key': {
      const key = args[0]
      await js(`window.dispatchEvent(new KeyboardEvent('keydown', { key: ${JSON.stringify(key)}, bubbles: true }))`)
      await sleep(900)
      break
    }

    case 'esc':
      await js(`window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))`)
      await sleep(700)
      break

    case 'api': {
      const [method, path, payload] = args
      if (!method || !path) throw new Error('用法：api <METHOD> <PATH> [json]')
      const result = await engineFetch(cdp, method, path, payload ? JSON.parse(payload) : undefined)
      console.log(`T58-API ${JSON.stringify({ method, path, ...result })}`)
      cdp.close()
      return
    }

    default:
      throw new Error(`未知场景：${scenario}`)
  }

  await print()
  cdp.close()
}

main().catch((error) => {
  console.error(`[t58-drive] ${error.message}`)
  process.exit(1)
})

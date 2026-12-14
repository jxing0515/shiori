#!/usr/bin/env node
/**
 * T61 证据驱动：用 Chrome DevTools Protocol 操作真实 Electron 窗口里的
 * 「分类管理 / 排序标签 / 书架筛选 / 排序持久化」。
 *
 * 与 `t58-drive.mjs` 同一套做法（Node 内置 fetch + WebSocket，走 `Runtime.evaluate`）：
 *  - 所有点击/输入都是真实 DOM 事件（不是直接改 React state）；
 *  - `api` 场景用渲染进程里的握手信息直接向引擎发 HTTP，证明写操作落库、GET 回读来自引擎；
 *  - 每步打印一行 `T61-STATE {json}`，由 evidence 脚本落成 states.jsonl。
 *
 * 用法（窗口必须先带 --remote-debugging-port=9222）：
 *   node scripts/t61-drive.mjs state
 *   node scripts/t61-drive.mjs library
 *   node scripts/t61-drive.mjs more categories
 *   node scripts/t61-drive.mjs tab tags
 *   node scripts/t61-drive.mjs category-create 在看
 *   node scripts/t61-drive.mjs category-rename 1 补番
 *   node scripts/t61-drive.mjs category-delete 2 true
 *   node scripts/t61-drive.mjs category-manage 1
 *   node scripts/t61-drive.mjs membership-check "1/fixture://manga/1" true
 *   node scripts/t61-drive.mjs membership-save
 *   node scripts/t61-drive.mjs tag-create 示例
 *   node scripts/t61-drive.mjs tag-up 示例
 *   node scripts/t61-drive.mjs tag-delete 示例
 *   node scripts/t61-drive.mjs filter all | 0 | <categoryId>
 *   node scripts/t61-drive.mjs downloaded on|off
 *   node scripts/t61-drive.mjs sort recent|title|unread|dateAdded|tag
 *   node scripts/t61-drive.mjs view grid|list
 *   node scripts/t61-drive.mjs api GET /api/categories
 *   node scripts/t61-drive.mjs api GET "/api/library/1%2Ffixture%3A%2F%2Fmanga%2F1/categories"
 *   node scripts/t61-drive.mjs api PUT /api/settings '{"librarySort":{"type":"ALPHABETICAL","ascending":true}}'
 */

import fs from 'node:fs'
import path from 'node:path'

const CDP_BASE = process.env.SHIORI_CDP || 'http://127.0.0.1:9222'
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

const STATE_EXPR = `JSON.stringify((() => {
  const q = (s) => document.querySelector(s)
  const all = (s) => [...document.querySelectorAll(s)]
  const attr = (s, name) => { const el = q(s); return el ? el.getAttribute(name) : null }
  const text = (s) => { const el = q(s); return el ? el.textContent.trim() : null }
  const settingValues = {}
  for (const el of all('[data-setting-row]')) {
    const key = el.getAttribute('data-setting-row')
    const toggle = el.querySelector('[data-setting-toggle]')
    const select = el.querySelector('[data-setting-select]')
    const active = el.querySelector('[data-setting-choice].is-active')
    if (toggle) settingValues[key] = !!toggle.checked
    else if (select) settingValues[key] = select.value
    else if (active) settingValues[key] = active.getAttribute('data-choice')
  }
  const toolbar = q('[data-library-toolbar]')
  const sortSelect = q('[data-library-sort]')
  const local = {}
  try {
    for (const key of ['shiori.library.sort', 'shiori.library.category', 'shiori.library.view']) {
      local[key] = window.localStorage.getItem(key)
    }
  } catch (error) { local.error = String(error) }
  return {
    url: location.href,
    viewport: { width: window.innerWidth, height: window.innerHeight, dpr: window.devicePixelRatio },
    app: {
      screen: attr('.app', 'data-screen'),
      route: attr('.app', 'data-route'),
      view: attr('.app', 'data-view'),
      engine: attr('.app', 'data-engine-state'),
    },
    theme: { mode: document.documentElement.dataset.theme, preset: document.documentElement.dataset.preset },
    layout: window.__shioriProbe ? window.__shioriProbe.layout() : null,
    localStorage: local,
    toolbar: toolbar ? {
      filter: toolbar.getAttribute('data-category-filter'),
      filterName: toolbar.getAttribute('data-category-filter-name'),
      downloadedOnly: toolbar.getAttribute('data-downloaded-only'),
      sort: toolbar.getAttribute('data-sort-mode'),
      chips: all('[data-category-filter-chip]').map((el) => ({
        id: el.getAttribute('data-category-filter-chip'),
        label: el.textContent.trim(),
        active: el.classList.contains('is-active'),
      })),
      engineSort: text('[data-engine-library-sort]'),
      tagOrder: text('[data-tag-order]'),
      readback: text('[data-library-readback]'),
      note: text('.toolbar-note'),
      width: toolbar.getBoundingClientRect().width,
      maxWidth: getComputedStyle(toolbar).maxWidth,
    } : null,
    library: q('[data-library-state]') ? {
      state: attr('[data-library-state]', 'data-library-state'),
      filter: attr('[data-library-state]', 'data-library-filter'),
      filterName: attr('[data-library-state]', 'data-library-filter-name'),
      downloadedOnly: attr('[data-library-state]', 'data-library-downloaded-only'),
      sort: attr('[data-library-state]', 'data-library-sort'),
      emptyKind: attr('[data-library-empty]', 'data-library-empty'),
      cards: all('.manga-card').length,
      rows: all('.shelf-row').length,
      order: all('[data-manga-id]').map((el) => el.getAttribute('data-manga-id')),
      titles: all('.card-title, .row-title').map((el) => el.textContent.trim()),
      sortValue: sortSelect ? sortSelect.value : null,
      sortOptions: sortSelect ? [...sortSelect.options].map((option) => option.value) : [],
    } : null,
    categories: q('[data-categories-page]') ? {
      tab: attr('[data-categories-page]', 'data-categories-tab'),
      state: attr('[data-categories-page]', 'data-categories-state'),
      count: attr('[data-categories-page]', 'data-categories-count'),
      tagsState: attr('[data-categories-page]', 'data-tags-state'),
      tagsCount: attr('[data-categories-page]', 'data-tags-count'),
      readback: text('[data-categories-readback]'),
      rows: all('[data-category-row]').map((el) => ({
        id: el.getAttribute('data-category-id'),
        system: el.getAttribute('data-category-system'),
        text: el.querySelector('.category-sub') ? el.querySelector('.category-sub').textContent.trim() : null,
      })),
      membership: q('[data-category-membership]') ? {
        id: attr('[data-category-membership]', 'data-category-membership'),
        checked: all('[data-membership-checkbox]').filter((el) => el.checked).map((el) => el.getAttribute('data-membership-checkbox')),
        rows: all('[data-membership-checkbox]').map((el) => el.getAttribute('data-membership-checkbox')),
        saveDisabled: (() => { const el = q('[data-membership-save]'); return el ? el.disabled : null })(),
        saveLabel: text('[data-membership-save]'),
      } : null,
      tags: all('[data-tag-row]').map((el) => ({
        name: el.getAttribute('data-tag-row'),
        text: el.querySelector('.category-sub') ? el.querySelector('.category-sub').textContent.trim() : null,
      })),
      tagReadback: text('[data-categories-readback]'),
    } : null,
    settings: q('[data-settings-page]') ? {
      category: attr('[data-settings-page]', 'data-settings-category'),
      values: settingValues,
    } : null,
    toasts: all('.toast').map((el) => el.textContent.trim()),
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
    await sleep(350)
  }

  const fill = async (selector, value) => {
    const ok = await js(`(() => {
      const el = document.querySelector(${JSON.stringify(selector)})
      if (!el) return false
      const proto = el instanceof HTMLTextAreaElement ? window.HTMLTextAreaElement.prototype
        : el instanceof HTMLSelectElement ? window.HTMLSelectElement.prototype
        : window.HTMLInputElement.prototype
      const setter = Object.getOwnPropertyDescriptor(proto, 'value').set
      setter.call(el, ${JSON.stringify(value)})
      el.dispatchEvent(new Event('input', { bubbles: true }))
      el.dispatchEvent(new Event('change', { bubbles: true }))
      return true
    })()`)
    if (!ok) throw new Error(`找不到输入元素：${selector}`)
    await sleep(120)
  }

  const setChecked = async (selector, checked) => {
    const found = await js(`(() => {
      const el = document.querySelector(${JSON.stringify(selector)})
      if (!el) return false
      if (!!el.checked !== ${checked ? 'true' : 'false'}) el.click()
      return true
    })()`)
    if (!found) throw new Error(`找不到复选框：${selector}`)
    // 受控组件（仅下载开关）要等 React 收下写入后的回读值，不能点完立刻断言。
    const deadline = Date.now() + 5000
    while (Date.now() < deadline) {
      const now = await js(`(() => {
        const el = document.querySelector(${JSON.stringify(selector)})
        return el ? !!el.checked : null
      })()`)
      if (now === checked) {
        await sleep(250)
        return
      }
      await sleep(150)
    }
    throw new Error(`复选框状态没设成 ${checked}：${selector}`)
  }

  const state = async () => JSON.parse(await js(STATE_EXPR))
  const print = async () => {
    const value = await state()
    console.log(`T61-STATE ${JSON.stringify(value)}`)
  }

  const waitEngine = () =>
    waitUntil(
      `document.querySelector('.app') && document.querySelector('.app').getAttribute('data-engine-state') === 'ready'`,
      'engine ready',
      60000,
    )

  const waitLibraryReady = () =>
    waitUntil(
      `(() => { const el = document.querySelector('[data-library-state]'); const s = el && el.getAttribute('data-library-state'); return s === 'ready' || s === 'empty' })()`,
      'library settled',
      30000,
    )

  switch (scenario) {
    case 'state':
      await waitEngine()
      await sleep(300)
      break

    case 'set-prefs': {
      // 仅用于把视图偏好复位到确定值（localStorage）；不是数据写入 —— 分类/标签仍走接口。
      const [sortValue, categoryValue, viewValue] = args
      await js(`(() => {
        const pairs = [
          ['shiori.library.sort', ${JSON.stringify(sortValue || 'recent')}],
          ['shiori.library.category', ${JSON.stringify(categoryValue || 'all')}],
          ['shiori.library.view', ${JSON.stringify(viewValue || 'grid')}],
        ]
        for (const [key, value] of pairs) window.localStorage.setItem(key, value)
        return true
      })()`)
      // location.reload() 在本窗口里不会真的重载（Electron 的导航守卫），改用 CDP Page.reload。
      await cdp.send('Page.reload', { ignoreCache: false })
      await sleep(1500)
      await waitEngine()
      await sleep(1200)
      break
    }

    case 'reload': {
      await cdp.send('Page.reload', { ignoreCache: false })
      await sleep(1500)
      await waitEngine()
      await sleep(1200)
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
      await sleep(400)
      break
    }

    case 'library': {
      await waitEngine()
      await js(`(() => {
        const item = [...document.querySelectorAll('.rail-item')]
          .find((el) => (el.textContent || '').includes('书架'))
        if (item) item.click()
        return !!item
      })()`)
      await waitLibraryReady()
      await sleep(400)
      break
    }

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
      await sleep(800)
      break
    }

    case 'more': {
      const entry = args[0]
      await waitEngine()
      await click(`[data-more-entry="${entry}"]`)
      await waitUntil(`!!document.querySelector('[data-categories-page]')`, 'categories page', 20000)
      await sleep(600)
      break
    }

    case 'click':
      await click(args[0])
      await sleep(400)
      break

    case 'wait':
      await waitUntil(`!!document.querySelector(${JSON.stringify(args[0])})`, `selector ${args[0]}`, 20000)
      await sleep(200)
      break

    case 'esc':
      await js(`window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))`)
      await sleep(700)
      break

    case 'view': {
      const label = args[0] === 'list' ? '列表' : '网格'
      const ok = await js(`(() => {
        const el = [...document.querySelectorAll('.view-toggle .seg')].find((node) => node.textContent.trim() === ${JSON.stringify(label)})
        if (!el) return false
        el.click()
        return true
      })()`)
      if (!ok) throw new Error(`找不到视图按钮：${label}`)
      await sleep(350)
      break
    }

    case 'filter': {
      const value = args[0]
      await waitLibraryReady()
      await click(`[data-category-filter-chip="${value}"]`)
      await sleep(400)
      break
    }

    case 'downloaded': {
      const desired = args[0] === 'on'
      await waitEngine()
      await waitUntil(
        `(() => { const el = document.querySelector('[data-downloaded-only-toggle]'); return el && !el.disabled })()`,
        'downloaded toggle enabled',
        30000,
      )
      await setChecked('[data-downloaded-only-toggle]', desired)
      await sleep(1000)
      break
    }

    case 'sort': {
      const mode = args[0]
      await waitLibraryReady()
      await fill('[data-library-sort]', mode)
      await sleep(1100)
      break
    }

    case 'tab': {
      const id = args[0]
      await click(`[data-categories-tab-button="${id}"]`)
      await waitUntil(
        `document.querySelector('[data-categories-page]').getAttribute('data-categories-tab') === ${JSON.stringify(id)}`,
        `tab ${id}`,
      )
      await sleep(300)
      break
    }

    case 'category-create': {
      const name = args[0]
      await fill('[data-category-new-name]', name)
      await click('[data-category-create]')
      await sleep(900)
      break
    }

    case 'category-rename': {
      const [id, name] = args
      await click(`[data-category-rename="${id}"]`)
      await fill('[data-category-edit-input]', name)
      await click('.category-edit .btn-primary')
      await sleep(900)
      break
    }

    case 'category-delete': {
      const [id, flag] = args
      await click(`[data-category-delete="${id}"]`)
      if (flag === 'true') await setChecked('[data-category-delete-manga]', true)
      await click('[data-category-delete-confirm]')
      await sleep(900)
      break
    }

    case 'category-manage': {
      const id = args[0]
      await click(`[data-category-manage="${id}"]`)
      await waitUntil(`!!document.querySelector('[data-category-membership="${id}"]')`, `membership ${id}`)
      await sleep(700)
      break
    }

    case 'membership-check': {
      const [mangaKey, flag] = args
      const ok = await js(`(() => {
        const el = [...document.querySelectorAll('[data-membership-checkbox]')]
          .find((node) => node.getAttribute('data-membership-checkbox') === ${JSON.stringify(mangaKey)})
        if (!el) return 'missing'
        if (!!el.checked !== ${flag !== 'false' ? 'true' : 'false'}) el.click()
        return !!el.checked === ${flag !== 'false' ? 'true' : 'false'} ? 'ok' : 'unchanged'
      })()`)
      if (ok !== 'ok') throw new Error(`归属复选框 ${mangaKey} 设置为 ${flag} 失败：${ok}`)
      await sleep(250)
      break
    }

    case 'membership-save': {
      await click('[data-membership-save]')
      await sleep(1400)
      break
    }

    case 'tag-create': {
      const name = args[0]
      await fill('[data-tag-new-name]', name)
      await click('[data-tag-create]')
      await sleep(900)
      break
    }

    case 'tag-up': {
      await click(`[data-tag-up="${args[0]}"]`)
      await sleep(900)
      break
    }

    case 'tag-down': {
      await click(`[data-tag-down="${args[0]}"]`)
      await sleep(900)
      break
    }

    case 'tag-delete': {
      const name = args[0]
      await click(`[data-tag-delete="${name}"]`)
      await click('[data-tag-delete-confirm]')
      await sleep(900)
      break
    }

    case 'eval': {
      const result = await js(args.join(' '))
      console.log(`T61-EVAL ${JSON.stringify(result)}`)
      cdp.close()
      return
    }

    case 'api-dump': {
      const [outDir, label] = args
      if (!outDir) throw new Error('用法：api-dump <outDir> [label]')
      fs.mkdirSync(outDir, { recursive: true })
      const info = JSON.parse(await js(`window.shiori.engine.info().then((i) => JSON.stringify(i))`))
      if (!info || info.status !== 'ready' || !info.baseUrl || !info.token) {
        throw new Error(`引擎未就绪：${JSON.stringify(info)}`)
      }
      const headers = { Authorization: `Bearer ${info.token}` }
      const call = async (path) => {
        const response = await fetch(`${info.baseUrl}${path}`, { headers, cache: 'no-store' })
        const text = await response.text()
        let body = null
        try {
          body = text ? JSON.parse(text) : null
        } catch {
          body = text
        }
        return { status: response.status, body }
      }
      const categories = await call('/api/categories')
      const sortTags = await call('/api/sort-tags')
      const library = await call('/api/library')
      const settings = await call('/api/settings')
      const memberships = {}
      const entries = (library.body && library.body.entries) || []
      for (const entry of entries.slice(0, 20)) {
        memberships[entry.key] = await call(`/api/library/${encodeURIComponent(entry.key)}/categories`)
      }
      const dump = {
        capturedAt: new Date().toISOString(),
        engine: {
          baseUrl: info.baseUrl,
          port: info.port,
          version: info.version,
          host: info.host,
          dataDir: info.dataDir || null,
        },
        categories,
        sortTags,
        library,
        settings,
        memberships,
      }
      const file = path.join(outDir, `api-dump-${label || 'current'}.json`)
      fs.writeFileSync(file, `${JSON.stringify(dump, null, 2)}\n`)
      console.log(`T61-API-DUMP ${file} entries=${entries.length} categories=${(categories.body && categories.body.categories || []).length} tags=${(sortTags.body && sortTags.body.tags || []).length}`)
      cdp.close()
      return
    }

    case 'api': {
      const [method, path, payload] = args
      if (!method || !path) throw new Error('用法：api <METHOD> <PATH> [json]')
      const result = await engineFetch(cdp, method, path, payload ? JSON.parse(payload) : undefined)
      console.log(`T61-API ${JSON.stringify({ method, path, ...result })}`)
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
  console.error(`[t61-drive] ${error.message}`)
  process.exit(1)
})

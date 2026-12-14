#!/usr/bin/env node
/**
 * T60 证据驱动：用 Chrome DevTools Protocol 操作真实 Electron 窗口里的「更多 → 扩展」页。
 *
 * 与 `frontend/scripts/t59-drive.mjs`、`t58-drive.mjs` 同一套做法（Node 内置 fetch + WebSocket，
 * 走 Runtime.evaluate；点击是真实 DOM 事件）。本文件多出来的场景都是扩展管理页的真实动作：
 *
 *   node scripts/t60-drive.mjs open                        # 更多 → 扩展，等到清单 ready
 *   node scripts/t60-drive.mjs state                       # 打印 T60-STATE {json}
 *   node scripts/t60-drive.mjs api GET /api/extensions      # 用 renderer 的 token 直连引擎
 *   node scripts/t60-drive.mjs api POST /api/extensions/install '{"path":"C:/…x.jar"}'
 *   node scripts/t60-drive.mjs click "[data-extensions-refresh]"
 *   node scripts/t60-drive.mjs wait "[data-extensions-manual]"
 *   node scripts/t60-drive.mjs scroll 1200
 *   node scripts/t60-drive.mjs sleep 800
 *   node scripts/t60-drive.mjs pick                        # 点「安装扩展…」→ 原生对话框弹出
 *   node scripts/t60-drive.mjs install "C:\…\x.jar"        # 走「手动安装」输入框（同一个 POST）
 *   node scripts/t60-drive.mjs uninstall "eu.kanade.…"     # 行内二次确认 → DELETE
 *   node scripts/t60-drive.mjs settings "eu.kanade.…"      # 展开扩展设置（第一个源）
 *   node scripts/t60-drive.mjs pref-source "<sourceId>"
 *   node scripts/t60-drive.mjs pref-text "<key>" "<value>" # TEXT 输入 + 保存
 *   node scripts/t60-drive.mjs pref-toggle "<key>"         # BOOLEAN 勾选（立即写入）
 *   node scripts/t60-drive.mjs wait-readback "code=INSTALLED"
 *
 * 每个场景结束打印一行 `T60-STATE {json}`（或 T60-API / T60-EVAL / T60-PAUSED）。
 */

const CDP_BASE = process.env.SHIORI_CDP || 'http://127.0.0.1:9222'
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

const STATE_EXPR = `JSON.stringify((() => {
  const q = (s) => document.querySelector(s)
  const list = (s) => [...document.querySelectorAll(s)]
  const attr = (s, name) => { const el = q(s); return el ? el.getAttribute(name) : null }
  const text = (s) => { const el = q(s); return el ? el.textContent.trim().replace(/\\s+/g, ' ') : null }
  const root = q('[data-extensions-page]')
  const prefRows = list('[data-ext-pref-key]').map((el) => ({
    key: el.getAttribute('data-ext-pref-key'),
    type: el.getAttribute('data-ext-pref-type'),
    value: el.getAttribute('data-ext-pref-value'),
    values: el.getAttribute('data-ext-pref-values'),
    current: (el.querySelector('.ext-pref-current') || {}).textContent,
    control: el.querySelector('input, select') ? el.querySelector('input, select').tagName : null,
  }))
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
    extensions: root ? {
      state: attr('[data-extensions-page]', 'data-extensions-state'),
      count: attr('[data-extensions-page]', 'data-extensions-count'),
      sources: attr('[data-extensions-page]', 'data-extensions-sources'),
      declaredSources: attr('[data-extensions-page]', 'data-extensions-declared-sources'),
      readback: attr('[data-extensions-page]', 'data-extensions-readback'),
      readbackLine: text('[data-extensions-readback-line]'),
      directory: text('[data-extensions-directory]'),
      dialogNote: text('[data-extensions-dialog-note]'),
      installResult: attr('[data-install-result]', 'data-install-code'),
      installResultLine: text('[data-install-result]'),
      installError: text('[data-install-error] .source-error-title'),
      pickDisabled: (() => { const el = q('[data-extensions-install-pick]'); return el ? el.disabled : null })(),
      manualPath: (() => { const el = q('[data-extensions-manual-path]'); return el ? el.value : null })(),
      diag: {
        summary: text('[data-ext-diag-summary]'),
        failures: attr('[data-ext-diag-summary]', 'data-ext-diag-failures'),
        duplicates: attr('[data-ext-diag-duplicates]', 'data-ext-diag-duplicates'),
        prefState: attr('[data-ext-diag-pref-state]', 'data-ext-diag-pref-state'),
        failureRows: list('[data-ext-diag-failure]').map((el) => ({
          packageName: el.getAttribute('data-ext-diag-failure'),
          text: el.textContent.trim().replace(/\\s+/g, ' ').slice(0, 260),
        })),
        prefRows: list('[data-ext-diag-pref]').map((el) => ({
          sourceId: el.getAttribute('data-ext-diag-pref'),
          text: el.textContent.trim().replace(/\\s+/g, ' ').slice(0, 160),
        })),
      },
      rows: list('[data-extension-row]').map((el) => ({
        packageName: el.getAttribute('data-extension-package'),
        version: el.getAttribute('data-extension-version'),
        lang: el.getAttribute('data-extension-lang'),
        loaded: el.getAttribute('data-extension-loaded'),
        sources: el.getAttribute('data-extension-sources'),
        title: (el.querySelector('.ext-title') || {}).textContent,
        sub: (el.querySelector('.ext-sub') || {}).textContent,
        sourcesText: (el.querySelector('.ext-sources') || {}).textContent,
        error: (el.querySelector('[data-extension-error]') || {}).textContent,
        uninstallConfirm: !!el.querySelector('[data-extension-uninstall-confirm]'),
        settingsOpen: !!el.querySelector('[data-ext-settings]'),
      })),
      prefs: q('[data-ext-settings]') ? {
        packageName: attr('[data-ext-settings]', 'data-ext-settings'),
        state: attr('[data-ext-pref-state]', 'data-ext-pref-state'),
        head: text('[data-ext-pref-state="ready"]'),
        unsupported: text('[data-ext-pref-unsupported]'),
        readback: text('[data-ext-pref-readback]'),
        saveError: text('[data-ext-pref-save-error] .source-error-title'),
        sources: list('[data-ext-pref-source]').map((el) => el.getAttribute('data-ext-pref-source')),
        rows: prefRows,
      } : null,
      loading: text('.page-state-loading'),
      pageError: text('[data-page-error-text]'),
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

  const waitUntil = async (expression, label, timeoutMs = 40000) => {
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

  const openExtensions = async () => {
    await waitUntil(
      `document.querySelector('.app') && document.querySelector('.app').getAttribute('data-engine-state') === 'ready'`,
      'engine ready',
      60000,
    )
    const already = await js(`!!document.querySelector('[data-extensions-page]')`)
    if (already) return
    const rail = await js(`(() => {
      const item = [...document.querySelectorAll('.rail-item')]
        .find((el) => (el.textContent || '').includes('更多'))
      if (!item) return false
      item.click()
      return true
    })()`)
    if (!rail) throw new Error('rail 里没有「更多」')
    await waitUntil(`!!document.querySelector('[data-more-entry="extensions"]')`, 'more hub')
    await click('[data-more-entry="extensions"]')
    await waitUntil(`!!document.querySelector('[data-extensions-page]')`, 'extensions page')
    await waitUntil(
      `(() => { const el = document.querySelector('[data-extensions-page]'); const s = el && el.getAttribute('data-extensions-state'); return s === 'ready' || s === 'error' })()`,
      'extensions settled',
      60000,
    )
    await sleep(1200)
  }

  const print = async () => {
    const value = JSON.parse(await js(STATE_EXPR))
    console.log(`T60-STATE ${JSON.stringify(value)}`)
  }

  switch (scenario) {
    case 'state':
      await sleep(300)
      break

    case 'open':
      await openExtensions()
      break

    case 'click':
      await click(args[0])
      await sleep(900)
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
      console.log(`T60-EVAL ${JSON.stringify(value)}`)
      await sleep(200)
      break
    }

    case 'api': {
      const [method, path, payload] = args
      if (!method || !path) throw new Error('用法：api <METHOD> <PATH> [json]')
      const result = await engineFetch(cdp, method, path, payload ? JSON.parse(payload) : undefined)
      console.log(`T60-API ${JSON.stringify({ method, path, ...result })}`)
      cdp.close()
      return
    }

    case 'api-save': {
      // 引擎侧原始 JSON 证据：把真实响应体按 pretty 写盘（不含 token）。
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
      console.log(`T60-API-SAVED ${outPath} status=${result.status}`)
      cdp.close()
      return
    }

    case 'pick': {
      await openExtensions()
      await click('[data-extensions-install-pick]')
      console.log('T60-PAUSED 点击「安装扩展…」：等待原生文件对话框')
      await sleep(1500)
      break
    }

    case 'install': {
      await openExtensions()
      const target = args[0]
      if (!target) throw new Error('用法：install <绝对路径>')
      const filled = await js(`(() => {
        const el = document.querySelector('[data-extensions-manual-path]')
        if (!el) return false
        const setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set
        setter.call(el, ${JSON.stringify(target)})
        el.dispatchEvent(new Event('input', { bubbles: true }))
        return true
      })()`)
      if (!filled) throw new Error('没有手动安装路径输入框')
      await sleep(250)
      await click('[data-extensions-manual-run]')
      await waitUntil(
        `(() => { const el = document.querySelector('[data-extensions-readback-line]'); return !!el && el.textContent.includes('code=') })()`,
        'install readback',
        120000,
      )
      await sleep(1200)
      break
    }

    case 'uninstall': {
      await openExtensions()
      const packageName = args[0]
      if (!packageName) throw new Error('用法：uninstall <packageName>')
      await click(`[data-extension-uninstall="${packageName}"]`)
      await waitUntil(`!!document.querySelector('[data-extension-uninstall-run="${packageName}"]')`, 'confirm strip')
      await sleep(400)
      await click(`[data-extension-uninstall-run="${packageName}"]`)
      await waitUntil(
        `(() => { const el = document.querySelector('[data-extensions-readback-line]'); return !!el && el.textContent.includes('DELETE /api/extensions') })()`,
        'uninstall readback',
        120000,
      )
      await sleep(1200)
      break
    }

    case 'settings': {
      await openExtensions()
      const packageName = args[0]
      if (!packageName) throw new Error('用法：settings <packageName>')
      await click(`[data-extension-settings="${packageName}"]`)
      await waitUntil(
        `(() => { const el = document.querySelector('[data-ext-pref-state]'); const s = el && el.getAttribute('data-ext-pref-state'); return s === 'ready' || s === 'error' })()`,
        'preference screen settled',
        120000,
      )
      await sleep(600)
      break
    }

    case 'pref-source': {
      const sourceId = args[0]
      if (!sourceId) throw new Error('用法：pref-source <sourceId>')
      await click(`[data-ext-pref-source="${sourceId}"]`)
      await waitUntil(
        `(() => { const el = document.querySelector('[data-ext-pref-state]'); const s = el && el.getAttribute('data-ext-pref-state'); return s === 'ready' || s === 'error' })()`,
        'preference screen settled',
        120000,
      )
      await sleep(600)
      break
    }

    case 'pref-text': {
      const [key, value] = args
      if (!key) throw new Error('用法：pref-text <key> <value>')
      const filled = await js(`(() => {
        const el = document.querySelector('[data-ext-pref-input="${key}"]')
        if (!el) return false
        const setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set
        setter.call(el, ${JSON.stringify(value ?? '')})
        el.dispatchEvent(new Event('input', { bubbles: true }))
        return true
      })()`)
      if (!filled) throw new Error(`没有 TEXT 设置行：${key}`)
      await sleep(250)
      await click(`[data-ext-pref-save="${key}"]`)
      await waitUntil(`!!document.querySelector('[data-ext-pref-readback]')`, 'preference readback', 120000)
      await sleep(800)
      break
    }

    case 'pref-toggle': {
      const key = args[0]
      if (!key) throw new Error('用法：pref-toggle <key>')
      const ok = await js(`(() => {
        const el = document.querySelector('[data-ext-pref-toggle="${key}"]')
        if (!el) return false
        el.click()
        return true
      })()`)
      if (!ok) throw new Error(`没有 BOOLEAN 设置行：${key}`)
      await waitUntil(`!!document.querySelector('[data-ext-pref-readback]')`, 'preference readback', 120000)
      await sleep(800)
      break
    }

    case 'wait-readback': {
      const needle = args[0] || ''
      await waitUntil(
        `(() => { const el = document.querySelector('[data-extensions-readback-line]'); return !!el && el.textContent.includes(${JSON.stringify(needle)}) })()`,
        `readback contains ${needle}`,
        120000,
      )
      break
    }

    default:
      throw new Error(`未知场景：${scenario}`)
  }

  await print()
  cdp.close()
}

main().catch((error) => {
  console.error(`[t60-drive] ${error.message}`)
  process.exit(1)
})

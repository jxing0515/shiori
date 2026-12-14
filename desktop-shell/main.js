'use strict';

/**
 * Shiori 桌面外壳 —— Electron 主进程（阶段 2-B，接 JVM 引擎）。
 *
 * 职责边界：
 *  - 窗口与原生外壳：frame:true、原生菜单、单实例锁、窗口几何记忆、深色标题栏；
 *  - 去网页化：拦截刷新/打印/缩放/开发者工具、自定义右键菜单、外链走系统浏览器；
 *  - 引擎生命周期：spawn JVM（Gradle installDist 的 runtime classpath）、读 stdout 握手拿
 *    { port, token }、崩溃检测、重拉子进程再握手、退出时 stdin EOF 优雅关闭；
 *  - CSP：启动时把前端构建产物里的 CSP meta 改写成「自身协议 + http://127.0.0.1:<真实端口>」，
 *    端口只来自握手行，不猜端口、不写死；
 *  - 窄接口：preload 只暴露白名单方法；renderer 没有 Node、没有 ipcRenderer，只能直连
 *    127.0.0.1:<port> + Bearer token。
 *
 * 不做的事：不启动静态文件服务器、不加载远程内容、不把 token 写进日志或 URL。
 *
 * 验收辅助环境变量（正常启动一律不触发，详见 README 与 docs/tasks/T46-wire-up.md）：
 *  SHIORI_PROBE=layout|layout-list|list|grid|checklist|detail|context-menu|external
 *              |wire|wire-empty|wire-loading|wire-crash|wire-recover|wire-failure
 *              |wire-sources|wire-komga（T52：真实扩展源列表 / Komga 源详情+配置+浏览失败）
 *  SHIORI_PROBE_DELAY=毫秒   SHIORI_PROBE_EXIT=1   SHIORI_PROBE_HOLD_MS=毫秒
 *  SHIORI_CONTENT_WIDTH / SHIORI_CONTENT_HEIGHT / SHIORI_CONTENT_X / SHIORI_CONTENT_Y
 *  SHIORI_FORCE_TOP=1        SHIORI_ZOOM=0.6        SHIORI_ALLOW_DEVTOOLS=1
 *  SHIORI_ENGINE_HOST=native|fixture   默认 native（真实扩展宿主）；fixture = 离线夹具
 *  SHIORI_HOST_DIST=<dir>   host-dist 运行时目录（缺省 source-host-native/build/host-dist）
 *  SHIORI_ENGINE_DATA_DIR=...   SHIORI_ENGINE_LIB_DIR=...
 *  SHIORI_JAVA=...           SHIORI_ENGINE_HANDSHAKE_TIMEOUT_MS=毫秒
 */

const { app, BrowserWindow, Menu, ipcMain, dialog, shell, nativeTheme, screen, clipboard, session } = require('electron');
const path = require('node:path');
const fs = require('node:fs');
const zlib = require('node:zlib');
const { EngineProcess } = require('./engine');

const APP_TITLE = 'Shiori';
const MIN_WINDOW_WIDTH = 360;
const MIN_WINDOW_HEIGHT = 420;
const APP_ID = 'app.shiori.desktop.shell';
const COMMAND_CHANNEL = 'shiori:command';
const ENGINE_STATE_CHANNEL = 'shiori:engine-state';

/**
 * T64 便携包：打包后的 exe 永远把数据写在 `<exe 所在目录>/data` 下，不写 `%APPDATA%`；
 * dev（`npm start` / `electron .`）仍用 `desktop-shell/.userdata`，既有验收路径不变。
 *
 * 布局（打包后）：
 *   <pkg>/data/electron/   Electron userData（窗口状态、HTTP 缓存）
 *   <pkg>/data/           引擎数据根（databases/、logs/、host/、extensions/、downloads/、cache/）
 */
const PACKAGE_ROOT = app.isPackaged ? path.dirname(process.execPath) : null;
const PORTABLE_DATA_ROOT = PACKAGE_ROOT ? path.join(PACKAGE_ROOT, 'data') : null;
const SHELL_USER_DATA_DIR = PORTABLE_DATA_ROOT
  ? path.join(PORTABLE_DATA_ROOT, 'electron')
  : path.join(__dirname, '.userdata');

app.setName(APP_TITLE);
try {
  fs.mkdirSync(SHELL_USER_DATA_DIR, { recursive: true });
} catch (error) {
  console.error(`[shell] 无法创建数据目录 ${SHELL_USER_DATA_DIR}：${error.message}`);
}
app.setPath('userData', SHELL_USER_DATA_DIR);

/**
 * 便携模式下把主进程/引擎日志同时落到 `<pkg>/data/logs/shell.log`：
 * 双击 exe 时没有控制台，验收与用户排障都要能从文件里读到握手、java 来源、数据目录与源清单。
 * 返回日志路径；dev 模式返回 null（不改变既有行为）。
 */
function installPortableShellLog() {
  if (!PORTABLE_DATA_ROOT) return null;
  const logFile = path.join(PORTABLE_DATA_ROOT, 'logs', 'shell.log');
  try {
    fs.mkdirSync(path.dirname(logFile), { recursive: true });
    fs.appendFileSync(
      logFile,
      `\n===== Shiori shell start ${new Date().toISOString()} =====\n` +
        `===== package=${PACKAGE_ROOT} data=${PORTABLE_DATA_ROOT} =====\n`,
    );
  } catch (error) {
    process.stderr.write(`[shell] 无法写便携日志 ${logFile}：${error.message}\n`);
    return null;
  }
  const format = (value) => {
    if (typeof value === 'string') return value;
    if (value instanceof Error) return value.stack || value.message;
    try {
      return JSON.stringify(value);
    } catch {
      return String(value);
    }
  };
  for (const level of ['log', 'warn', 'error']) {
    const original = console[level].bind(console);
    console[level] = (...args) => {
      try {
        fs.appendFileSync(
          logFile,
          `[${new Date().toISOString()}] ${level} ${args.map(format).join(' ')}\n`,
        );
      } catch {
        /* 日志写失败不能影响主流程 */
      }
      original(...args);
    };
  }
  return logFile;
}
const PORTABLE_SHELL_LOG = installPortableShellLog();
if (PACKAGE_ROOT) {
  console.log(
    `[shell] portable package root=${PACKAGE_ROOT} data=${PORTABLE_DATA_ROOT} log=${PORTABLE_SHELL_LOG}`,
  );
}

let win = null;
let saveTimer = null;
let loadCount = 0;
/** 最近一次「非最大化」时的内容区尺寸，最大化期间保存状态时沿用它 */
let lastContentSize = null;

/** 引擎子进程管理器（阶段 2-B）；窗口与它解耦：崩溃只影响数据，不影响窗口。 */
let engine = null;
/** 最近一次引擎快照（含 port/token；token 绝不写日志、绝不进 URL）。 */
let engineSnapshot = null;
let engineRestarting = false;
/** 当前窗口里加载的是前端应用（而不是 splash）；只有此时才向 renderer 推事件。 */
let appLoaded = false;
let appQuitting = false;


// ---------------------------------------------------------------------------
// 环境变量（只用于验收取证；不设置时全部走正常路径）
// ---------------------------------------------------------------------------
function envInt(name) {
  const raw = process.env[name];
  if (!raw) return undefined;
  const value = Number.parseInt(raw, 10);
  return Number.isFinite(value) && value > 0 ? value : undefined;
}

function envNumber(name) {
  const raw = process.env[name];
  if (!raw) return undefined;
  const value = Number.parseFloat(raw);
  return Number.isFinite(value) && value > 0 ? value : undefined;
}

const forcedSize = {
  width: envInt('SHIORI_CONTENT_WIDTH'),
  height: envInt('SHIORI_CONTENT_HEIGHT'),
  x: Number.isFinite(Number.parseInt(process.env.SHIORI_CONTENT_X || '', 10))
    ? Number.parseInt(process.env.SHIORI_CONTENT_X, 10)
    : undefined,
  y: Number.isFinite(Number.parseInt(process.env.SHIORI_CONTENT_Y || '', 10))
    ? Number.parseInt(process.env.SHIORI_CONTENT_Y, 10)
    : undefined,
};
const forceTop = process.env.SHIORI_FORCE_TOP === '1';
const probeName = process.env.SHIORI_PROBE || '';
const probeDelay = envInt('SHIORI_PROBE_DELAY') || 900;
const probeExit = process.env.SHIORI_PROBE_EXIT === '1';
const probeHoldMs = envInt('SHIORI_PROBE_HOLD_MS') || 8000;
const allowDevTools = process.env.SHIORI_ALLOW_DEVTOOLS === '1';
const zoomFactor = envNumber('SHIORI_ZOOM');

// ---------------------------------------------------------------------------
// 单实例锁：第二次启动只聚焦已有窗口
// ---------------------------------------------------------------------------
const gotLock = app.requestSingleInstanceLock();
if (!gotLock) {
  console.log('[shell] single-instance: 已有 Shiori 正在运行，本次启动退出');
  app.quit();
} else {
  bootstrap();
}

function bootstrap() {
  app.on('second-instance', () => {
    console.log('[shell] single-instance: 第二次启动被拦截，聚焦已有窗口');
    if (!win || win.isDestroyed()) return;
    if (win.isMinimized()) win.restore();
    win.show();
    win.focus();
  });

  app.whenReady().then(onReady);
  app.on('window-all-closed', () => {
    if (process.platform !== 'darwin') app.quit();
  });
}

// ---------------------------------------------------------------------------
// 窗口几何：位置 / 尺寸 / 最大化状态持久化
// ---------------------------------------------------------------------------
function stateFilePath() {
  return path.join(app.getPath('userData'), 'window-state.json');
}

function defaultBounds() {
  const area = screen.getPrimaryDisplay().workArea;
  const width = Math.min(1280, Math.max(720, area.width - 120));
  const height = Math.min(860, Math.max(520, area.height - 120));
  return {
    x: area.x + Math.round((area.width - width) / 2),
    y: area.y + Math.round((area.height - height) / 2),
    width,
    height,
  };
}

function isVisibleOnSomeDisplay(bounds) {
  const minVisible = 120;
  return screen.getAllDisplays().some((display) => {
    const area = display.workArea;
    const overlapX =
      Math.min(bounds.x + bounds.width, area.x + area.width) - Math.max(bounds.x, area.x);
    const overlapY =
      Math.min(bounds.y + bounds.height, area.y + area.height) - Math.max(bounds.y, area.y);
    return overlapX >= minVisible && overlapY >= minVisible;
  });
}

function loadWindowState() {
  const fallback = { ...defaultBounds(), contentWidth: undefined, contentHeight: undefined, maximized: false };
  let raw;
  try {
    raw = JSON.parse(fs.readFileSync(stateFilePath(), 'utf8'));
  } catch {
    return fallback;
  }
  if (!raw || typeof raw !== 'object') return fallback;

  const clamp = (value, min, max, def) => {
    const n = Number(value);
    if (!Number.isFinite(n)) return def;
    return Math.min(max, Math.max(min, Math.round(n)));
  };

  const candidate = {
    x: clamp(raw.x, -20000, 20000, fallback.x),
    y: clamp(raw.y, -20000, 20000, fallback.y),
    width: clamp(raw.width, MIN_WINDOW_WIDTH, 10000, fallback.width),
    height: clamp(raw.height, 480, 10000, fallback.height),
    // 外层尺寸会因 Windows 对非整数 DIP 边框取整而每次漂 1–4px；
    // 内容区尺寸才是稳定的记忆口径（见 saveWindowState 的注释）
    contentWidth: Number.isFinite(Number(raw.contentWidth))
      ? clamp(raw.contentWidth, 560, 10000, undefined)
      : undefined,
    contentHeight: Number.isFinite(Number(raw.contentHeight))
      ? clamp(raw.contentHeight, 400, 10000, undefined)
      : undefined,
    maximized: raw.maximized === true,
  };

  if (!isVisibleOnSomeDisplay(candidate)) {
    console.log('[shell] window-state: 上次的窗口位置已不在任何显示器上，回退到居中');
    return fallback;
  }
  return candidate;
}

function saveWindowState(reason) {
  if (!win || win.isDestroyed()) return;
  const maximized = win.isMaximized();
  const bounds = maximized || win.isFullScreen() ? win.getNormalBounds() : win.getBounds();
  const currentContent = win.getContentSize();
  if (!maximized) lastContentSize = currentContent;
  const [contentWidth, contentHeight] = maximized ? lastContentSize ?? [undefined, undefined] : currentContent;
  const state = {
    x: bounds.x,
    y: bounds.y,
    width: bounds.width,
    height: bounds.height,
    // 恢复时用内容区尺寸而不是外层尺寸：后者的 frame 取整会随每次启动累积漂移。
    // 最大化时沿用最近一次正常尺寸（lastContentSize），下次取消最大化才能回到原大小。
    contentWidth,
    contentHeight,
    maximized,
  };
  try {
    fs.mkdirSync(path.dirname(stateFilePath()), { recursive: true });
    fs.writeFileSync(stateFilePath(), `${JSON.stringify(state, null, 2)}\n`);
    if (reason) console.log(`[shell] window-state: saved (${reason}) ${JSON.stringify(state)}`);
  } catch (error) {
    console.log(`[shell] window-state: save failed: ${error.message}`);
  }
}

function scheduleSaveState(reason) {
  if (saveTimer) clearTimeout(saveTimer);
  saveTimer = setTimeout(() => {
    saveTimer = null;
    saveWindowState(reason);
  }, 400);
}

// ---------------------------------------------------------------------------
// 外链：唯一出口。renderer 的 window.open / 导航 / IPC 都收敛到这里。
// ---------------------------------------------------------------------------
async function openExternal(url) {
  const value = String(url || '');
  if (!/^https?:\/\//i.test(value)) {
    console.log(`[shell] openExternal: 拒绝非 http(s) 地址 ${value}`);
    return false;
  }
  try {
    await shell.openExternal(value);
    console.log(`[shell] openExternal: ${value}`);
    return true;
  } catch (error) {
    console.log(`[shell] openExternal failed: ${value}: ${error.message}`);
    return false;
  }
}

// ---------------------------------------------------------------------------
// 快捷键：按 PLAN-desktop-shell-migration §7 屏蔽浏览器快捷键
// ---------------------------------------------------------------------------
function isBlockedShortcut(input) {
  const key = String(input.key || '').toLowerCase();
  if (key === 'f5' || key === 'f12') return true;

  const withCtrl = input.control || input.meta;
  if (!withCtrl) return false;

  if (key === 'r' || key === 'p' || key === '=' || key === '+' || key === '-' || key === '_' || key === '0') {
    return true;
  }
  if (input.shift && (key === 'i' || key === 'j' || key === 'c')) return true;
  if (key === 'u') return true; // 查看源代码：浏览器行为，桌面应用不需要
  return false;
}

// ---------------------------------------------------------------------------
// 原生菜单（不是网页自绘导航）
// ---------------------------------------------------------------------------
function sendCommand(command) {
  if (!win || win.isDestroyed()) return;
  win.webContents.send(COMMAND_CHANNEL, command);
}

function showAboutDialog() {
  dialog.showMessageBox(win, {
    type: 'info',
    title: '关于 Shiori',
    message: `Shiori ${app.getVersion()}`,
    detail:
      '桌面漫画阅读器。' +
      '漫画来自你安装的第三方扩展，Shiori 本身不提供、不托管任何漫画内容。\n\n' +
      `Electron ${process.versions.electron} · Chromium ${process.versions.chrome}\n` +
      `数据目录：${PACKAGE_ROOT ? path.join(PACKAGE_ROOT, 'data') : SHELL_USER_DATA_DIR}`,
    buttons: ['好'],
    noLink: true,
  });
}

function buildApplicationMenu() {
  const template = [
    {
      label: '文件',
      submenu: [
        { label: '关闭窗口', accelerator: 'CmdOrCtrl+W', role: 'close' },
        { type: 'separator' },
        { label: '退出 Shiori', accelerator: 'CmdOrCtrl+Q', role: 'quit' },
      ],
    },
    {
      label: '视图',
      submenu: [
        { label: '书架', accelerator: 'CmdOrCtrl+1', click: () => sendCommand({ type: 'navigate', route: 'library' }) },
        { label: '更新', accelerator: 'CmdOrCtrl+2', click: () => sendCommand({ type: 'navigate', route: 'updates' }) },
        { label: '历史', accelerator: 'CmdOrCtrl+3', click: () => sendCommand({ type: 'navigate', route: 'history' }) },
        { label: '浏览', accelerator: 'CmdOrCtrl+4', click: () => sendCommand({ type: 'navigate', route: 'browse' }) },
        { label: '更多', accelerator: 'CmdOrCtrl+5', click: () => sendCommand({ type: 'navigate', route: 'more' }) },
        { type: 'separator' },
        { label: '网格视图', accelerator: 'CmdOrCtrl+G', click: () => sendCommand({ type: 'view', view: 'grid' }) },
        { label: '列表视图', accelerator: 'CmdOrCtrl+Shift+G', click: () => sendCommand({ type: 'view', view: 'list' }) },
        { type: 'separator' },
        { role: 'togglefullscreen', label: '全屏' },
      ],
    },
    {
      label: '帮助',
      submenu: [
        { label: '运行诊断', accelerator: 'F1', click: () => sendCommand({ type: 'checklist' }) },
        { type: 'separator' },
        { label: '关于 Shiori', click: showAboutDialog },
      ],
    },
  ];
  Menu.setApplicationMenu(Menu.buildFromTemplate(template));
}

function contextMenuItems(ctx) {
  const target = ctx && ctx.target === 'manga' ? 'manga' : 'background';
  const id = typeof ctx?.id === 'string' ? ctx.id : null;
  const title = typeof ctx?.title === 'string' && ctx.title ? ctx.title : '未命名';

  if (target === 'manga' && id) {
    return [
      { label: title, enabled: false },
      { type: 'separator' },
      { label: '开始阅读', click: () => sendCommand({ type: 'read', id }) },
      { label: '查看详情', click: () => sendCommand({ type: 'details', id }) },
      { label: '在浏览器打开来源', click: () => sendCommand({ type: 'open-source', id }) },
      { type: 'separator' },
      {
        label: '复制标题',
        click: () => {
          clipboard.writeText(title);
          sendCommand({ type: 'toast', text: `已复制标题：${title}` });
        },
      },
    ];
  }

  return [
    { label: '刷新书架', click: () => sendCommand({ type: 'refresh' }) },
    { label: '网格视图', click: () => sendCommand({ type: 'view', view: 'grid' }) },
    { label: '列表视图', click: () => sendCommand({ type: 'view', view: 'list' }) },
    { type: 'separator' },
    { label: '运行诊断（F1）', click: () => sendCommand({ type: 'checklist' }) },
  ];
}

// ---------------------------------------------------------------------------
// 引擎 ↔ renderer（阶段 2-B）
//
// 数据流：JVM 子进程 stdout 握手 → 主进程持有 {port, token} → preload 的窄接口交给
// renderer → renderer 直连 http://127.0.0.1:<port>（Bearer token）。主进程不代理 API，
// 也不把 token 写进日志/URL/命令行回显。
// ---------------------------------------------------------------------------

/** 给 renderer 的引擎快照：token 只在 ready 时出现；错误/日志里永远没有 token。 */
function enginePublicSnapshot(source) {
  const snapshot = source || (engine ? engine.snapshot() : { status: 'starting', error: null });
  return {
    status: snapshot.status,
    port: snapshot.port ?? null,
    baseUrl: snapshot.baseUrl ?? null,
    token: snapshot.status === 'ready' ? snapshot.token ?? null : null,
    apiVersion: snapshot.apiVersion ?? null,
    version: snapshot.version ?? null,
    pid: snapshot.pid ?? null,
    host: snapshot.host ?? null,
    hostDist: snapshot.hostDist ?? null,
    dataDir: snapshot.dataDir ?? null,
    error: snapshot.error ?? null,
  };
}

function sendEngineState() {
  if (!win || win.isDestroyed() || !appLoaded) return;
  win.webContents.send(ENGINE_STATE_CHANNEL, enginePublicSnapshot());
}

/** 前缀固定；端口来自握手；其余来源一律不放开。 */
const BASE_CSP = [
  "default-src 'self'",
  "style-src 'self' 'unsafe-inline'",
  "script-src 'self'",
  "font-src 'self'",
  "object-src 'none'",
  "base-uri 'none'",
  "form-action 'none'",
  "frame-src 'none'",
];

function cspForEngine(snapshot) {
  const port = snapshot && snapshot.status === 'ready' ? snapshot.port : null;
  const origin = port ? `http://127.0.0.1:${port}` : null;
  return [
    ...BASE_CSP,
    origin ? `img-src 'self' data: ${origin}` : "img-src 'self' data:",
    origin ? `connect-src ${origin}` : "connect-src 'none'",
  ].join('; ');
}

/**
 * 把前端构建产物的 CSP meta 改写成「自身协议 + 真实引擎端口」。
 *
 * 为什么不在 vite.config.ts 里写死：端口由 OS 分配，只有握手后才知道；
 * `http://127.0.0.1:*` 会把任意本地端口都放进来，不符合验收要求的精确端口。
 * 每次引擎变化都写一个新的 index.wired-<ts>.html（dist 是构建产物、已 gitignore）。
 */
function prepareAppHtml(snapshot) {
  const sourceHtml = frontendEntry();
  const html = fs.readFileSync(sourceHtml, 'utf8');
  const policy = cspForEngine(snapshot);
  const metaPattern = /<meta\s+http-equiv=["']Content-Security-Policy["']\s+content=["'][^"']*["']\s*>/i;
  if (!metaPattern.test(html)) {
    throw new Error('前端构建产物缺少 CSP meta（应由 frontend/vite.config.ts 注入）');
  }
  const escaped = policy.replace(/"/g, '&quot;');
  const wired = html.replace(
    metaPattern,
    `<meta http-equiv="Content-Security-Policy" content="${escaped}">`,
  );
  const dir = path.dirname(sourceHtml);
  // 上一次（可能已崩溃/换端口）的 wired 文件没有用了，清掉避免 dist 里堆积。
  for (const name of fs.readdirSync(dir)) {
    if (!/^index\.wired-\d+\.html$/.test(name)) continue;
    try {
      fs.unlinkSync(path.join(dir, name));
    } catch {
      /* 文件被占用时忽略，不影响本次加载 */
    }
  }
  const file = path.join(dir, `index.wired-${Date.now()}.html`);
  fs.writeFileSync(file, wired);
  console.log(`[shell] csp: ${policy}`);
  return file;
}

/**
 * 加载前端应用。成功/失败快照都走这里：失败时 CSP 是 connect-src 'none'，
 * renderer 用 preload 拿到的错误快照渲染可读错误页（而不是白屏）。
 */
function loadEngineApp(snapshot) {
  if (!win || win.isDestroyed()) return false;
  let file;
  try {
    file = prepareAppHtml(snapshot);
  } catch (error) {
    console.log(`[shell] prepareAppHtml failed: ${error.message}`);
    dialog.showErrorBox(
      'Shiori 前端不可用',
      `${error.message}\n\n先构建前端：\n  cd frontend\n  npm run build`,
    );
    return false;
  }
  appLoaded = false;
  const loadingProbeDelay = probeName === 'wire-loading' ? '2500' : null;
  if (loadingProbeDelay) {
    // 加载态取证：让 renderer 在真实 fetch 在途时保持骨架屏 2.5s（renderer 只认这个 query 参数，
    // 正常启动不会带它）。比 session.enableNetworkEmulation 可靠：file:// 页面下后者不生效。
    console.log(`[shell] probe: wireProbeDelay=${loadingProbeDelay}（loading 态取证）`);
    void win.loadFile(file, { query: { wireProbeDelay: loadingProbeDelay } });
  } else {
    void win.loadFile(file);
  }
  console.log(`[shell] loading app ${path.basename(file)}`);
  return true;
}

/** 引擎状态变化：初次启动成功/失败与运行中崩溃/重连成功走不同出口，但都不白屏。 */
function handleEngineState(snapshot) {
  engineSnapshot = snapshot;
  const errorLine = snapshot.error ? ` error=${String(snapshot.error.message).split('\n')[0]}` : '';
  console.log(`[shell] engine-state status=${snapshot.status}${errorLine}`);

  if (appLoaded) {
    if (snapshot.status === 'ready') {
      // 重连成功：端口可能变了，重写 CSP 后重新加载应用；renderer 重新握手、重新取数。
      loadEngineApp(snapshot);
    } else {
      sendEngineState();
    }
    return;
  }

  // 窗口还停在 splash：第一次拿到 ready/failed/crashed 就进应用（失败进可读错误页）。
  if (snapshot.status === 'ready' || snapshot.status === 'failed' || snapshot.status === 'crashed') {
    loadEngineApp(snapshot);
  }
}

function startEngine() {
  engine = new EngineProcess({
    shellDir: __dirname,
    userDataDir: app.getPath('userData'),
    // T64: packaged root owns runtime/, engine/lib, host/ and data/.
    portableRoot: PACKAGE_ROOT || undefined,
    onState: handleEngineState,
    onLog: (scope, line) => {
      if (scope === 'engine' || scope === 'engine-stderr') console.log(`[engine] ${line}`);
      else console.log(`[engine:${scope}] ${line}`);
    },
  });
  void engine.start();
}

async function restartEngine() {
  if (!engine) return { accepted: false, reason: '引擎管理器未初始化' };
  if (engineRestarting) return { accepted: false, reason: '重连已在进行中' };
  engineRestarting = true;
  console.log('[shell] engine-restart: 重新拉起 JVM 并等待握手');
  try {
    const snapshot = await engine.restart();
    console.log(`[shell] engine-restart: 结果 ${snapshot.status}`);
    return { accepted: true, status: snapshot.status };
  } catch (error) {
    console.log(`[shell] engine-restart: 异常 ${error.message}`);
    return { accepted: true, status: 'failed', reason: error.message };
  } finally {
    engineRestarting = false;
  }
}

function redactUrl(raw) {
  try {
    const url = new URL(String(raw));
    if (url.searchParams.has('token')) url.searchParams.set('token', '***');
    return url.toString();
  } catch {
    return String(raw).replace(/token=[^&]+/g, 'token=***');
  }
}

/** 引擎 HTTP 访问日志：证明 renderer 真的在请求 /api/library 与 /img/cover（token 已脱敏）。 */
function setupEngineHttpLogging() {
  const filter = { urls: ['http://127.0.0.1:*/*'] };
  session.defaultSession.webRequest.onCompleted(filter, (details) => {
    if (!/\/(api|img)\//.test(details.url) && !/\/health/.test(details.url)) return;
    console.log(`[engine-http] ${details.method} ${details.statusCode} ${redactUrl(details.url)}`);
  });
  session.defaultSession.webRequest.onErrorOccurred(filter, (details) => {
    if (!/\/(api|img)\//.test(details.url) && !/\/health/.test(details.url)) return;
    console.log(`[engine-http] ${details.method} ERROR ${details.error} ${redactUrl(details.url)}`);
  });
}

// ---------------------------------------------------------------------------
// 窗口
// ---------------------------------------------------------------------------
function frontendEntry() {
  // 打包后前端在 <pkg>/frontend/dist（与 resources/app 分开，便于校验与替换）；
  // dev 仍是仓库里的 frontend/dist。
  return PACKAGE_ROOT
    ? path.join(PACKAGE_ROOT, 'frontend', 'dist', 'index.html')
    : path.join(__dirname, '..', 'frontend', 'dist', 'index.html');
}

function splashEntry() {
  return path.join(__dirname, 'splash.html');
}

function applyExactContentSize(targetWidth, targetHeight) {
  if (!win || win.isDestroyed()) return;
  let width = targetWidth;
  let height = targetHeight;
  for (let attempt = 0; attempt < 4; attempt += 1) {
    win.setContentSize(width, height);
    const actual = win.getContentBounds();
    const deltaWidth = targetWidth - actual.width;
    const deltaHeight = targetHeight - actual.height;
    if (deltaWidth === 0 && deltaHeight === 0) break;
    width += deltaWidth;
    height += deltaHeight;
  }
  const final = win.getContentBounds();
  console.log(
    `[shell] content-size target=${targetWidth}x${targetHeight} actual=${final.width}x${final.height}`,
  );
}

function createWindow() {
  const state = loadWindowState();
  if (state.contentWidth && state.contentHeight) lastContentSize = [state.contentWidth, state.contentHeight];
  const useForcedSize = Boolean(forcedSize.width && forcedSize.height);

  const bounds = useForcedSize
    ? { x: forcedSize.x ?? 0, y: forcedSize.y ?? 0, width: 1280, height: 860 }
    : { x: state.x, y: state.y, width: state.width, height: state.height };

  win = new BrowserWindow({
    ...bounds,
    minWidth: 640,
    minHeight: 480,
    show: false,
    title: APP_TITLE,
    backgroundColor: '#101014',
    icon: path.join(__dirname, 'icon.png'),
    // 原生标题栏 + 系统按钮；不做 HTML 自绘窗口控件
    frame: true,
    autoHideMenuBar: false,
    // 所有尺寸以「外层窗口」为单位持久化，恢复时口径一致
    useContentSize: false,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
      webviewTag: false,
      spellcheck: false,
      webSecurity: true,
      allowRunningInsecureContent: false,
    },
  });

  win.setMenuBarVisibility(true);
  win.on('page-title-updated', (event) => {
    event.preventDefault();
    win.setTitle(APP_TITLE);
  });

  if (useForcedSize) {
    // 取证要的是确定的 CSS px：Windows 会把非整数 DIP 的边框四舍五入，
    // setContentSize 之后内容区可能差 1–2 px，这里按实测回补。
    applyExactContentSize(forcedSize.width, forcedSize.height);
    if (forceTop) {
      win.setPosition(0, 0);
    }
  } else if (state.contentWidth && state.contentHeight) {
    // 同样的收敛逻辑：单次 setContentSize 会被 Windows 的非整数边框取整带偏 1px，
    // 反复启动就会累积漂移（1111 → 1112 → 1114）。
    applyExactContentSize(state.contentWidth, state.contentHeight);
  }

  const entry = frontendEntry();
  if (!fs.existsSync(entry)) {
    dialog.showErrorBox(
      'Shiori 前端未构建',
      `找不到：${entry}\n\n先在 frontend/ 目录执行：\n  npm install\n  npm run build`,
    );
    app.quit();
    return;
  }

  // 先显示 splash：JVM 启动 + 握手需要一两秒，窗口立刻出现比空窗口好；
  // 引擎 ready/failed 后由 loadEngineApp() 换成真正的应用（页内自带加载/错误三态）。
  void win.loadFile(splashEntry());

  win.webContents.on('did-finish-load', () => {
    loadCount += 1;
    const url = win.webContents.getURL();
    const isApp = /index\.wired-\d+\.html/.test(url);
    console.log(`[shell] did-finish-load #${loadCount} ${isApp ? 'app' : 'splash'} ${url}`);
    // Chromium 会把 zoom 按 origin 持久化；不显式复位的话，取证时设过的 0.6 会带到下一次启动
    const appliedZoom = zoomFactor || 1;
    win.webContents.setZoomFactor(appliedZoom);
    if (!isApp) return;
    appLoaded = true;
    console.log(`[shell] zoom-factor ${appliedZoom}`);
    sendEngineState();
    void logViewport();
    if (probeName) void runProbeOnce();
  });

  // 渲染进程日志：CSP 拒绝（"Refused to connect …"）与页面错误都在这里留痕。
  // Electron 45：只用 Event<WebContentsConsoleMessageEventParams> 对象；旧的 (level, message) 参数已弃用。
  win.webContents.on('console-message', (event) => {
    const text = event && typeof event.message === 'string' ? event.message : '';
    const severity = event && typeof event.level === 'string' ? event.level : 'info';
    if (!text) return;
    console.log(`[renderer-console] ${severity} ${String(text).replace(/\s+/g, ' ').slice(0, 500)}`);
  });


  win.webContents.on('did-fail-load', (_event, code, description, url) => {
    console.log(`[shell] did-fail-load ${code} ${description} ${url}`);
    if (!/index\.wired-\d+\.html/.test(String(url))) return;
    // 应用页面加载失败（文件被删/权限问题）：给可读错误框，不留白屏。
    dialog.showErrorBox(
      'Shiori 页面加载失败',
      `${description}（code=${code}）\n${url}\n\n重新构建前端后重试：\n  cd frontend\n  npm run build`,
    );
  });

  win.webContents.on('render-process-gone', (_event, details) => {
    console.log(`[shell] render-process-gone ${JSON.stringify(details)}`);
  });

  // 刷新/打印/缩放/开发者工具：全部在到达页面前拦掉
  win.webContents.on('before-input-event', (event, input) => {
    if (!isBlockedShortcut(input)) return;
    event.preventDefault();
    console.log(
      `[shell] blocked-shortcut key=${input.key} ctrl=${input.control} shift=${input.shift} alt=${input.alt}`,
    );
  });

  // 页面内导航：一律不出应用；http(s) 交给系统浏览器
  win.webContents.on('will-navigate', (event, url) => {
    event.preventDefault();
    console.log(`[shell] blocked-navigation ${url}`);
    if (/^https?:\/\//i.test(url)) void openExternal(url);
  });

  win.webContents.on('will-attach-webview', (event) => {
    event.preventDefault();
    console.log('[shell] blocked-webview');
  });

  // window.open / target=_blank：系统浏览器打开，绝不开新 BrowserWindow
  win.webContents.setWindowOpenHandler(({ url }) => {
    console.log(`[shell] window-open-intercepted ${url}`);
    if (/^https?:\/\//i.test(url)) void openExternal(url);
    return { action: 'deny' };
  });

  // 生产构建关掉开发者工具（需要调试时显式设置 SHIORI_ALLOW_DEVTOOLS=1）
  if (!allowDevTools) {
    win.webContents.on('devtools-opened', () => {
      console.log('[shell] devtools-opened -> 立即关闭（未设置 SHIORI_ALLOW_DEVTOOLS）');
      win.webContents.closeDevTools();
    });
  }

  win.on('resize', () => scheduleSaveState('resize'));
  win.on('move', () => scheduleSaveState('move'));
  win.on('close', () => saveWindowState('close'));
  win.on('closed', () => {
    win = null;
  });

  win.once('ready-to-show', () => {
    if (!useForcedSize && state.maximized) win.maximize();
    if (forceTop) {
      win.setAlwaysOnTop(true, 'screen-saver');
      console.log('[shell] force-top enabled (验收取证用)');
    }
    win.show();
    win.focus();
    console.log(`[shell] window-shown title=${win.getTitle()} bounds=${JSON.stringify(win.getBounds())}`);
    void logViewport();
    // probe 在真正的前端应用 did-finish-load 后启动（splash 阶段不算），见 runProbeOnce()。
  });
}

// ---------------------------------------------------------------------------
// 验收辅助：SHIORI_PROBE（正常启动不执行任何分支）
// ---------------------------------------------------------------------------
const delay = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

async function logViewport() {
  const raw = await js(
    'JSON.stringify({innerWidth:window.innerWidth, innerHeight:window.innerHeight, dpr:window.devicePixelRatio, screen:{width:screen.width,height:screen.height}})',
  );
  const display = screen.getPrimaryDisplay();
  const content = win && !win.isDestroyed() ? win.getContentBounds() : null;
  const bounds = win && !win.isDestroyed() ? win.getBounds() : null;
  console.log(`[shell] display primary=${JSON.stringify(display.bounds)} workArea=${JSON.stringify(display.workArea)} scaleFactor=${display.scaleFactor}`);
  console.log(`[shell] window bounds=${JSON.stringify(bounds)} content=${JSON.stringify(content)} zoom=${win.webContents.getZoomFactor()}`);
  console.log(`[shell] renderer-viewport ${raw}`);
}

async function js(code) {
  if (!win || win.isDestroyed()) return null;
  try {
    return await win.webContents.executeJavaScript(code, true);
  } catch (error) {
    console.log(`[shell] probe-js-error ${error.message}`);
    return null;
  }
}

async function waitForRendererProbe(limitMs = 8000) {
  const started = Date.now();
  while (Date.now() - started < limitMs) {
    const ready = await js('Boolean(window.__shioriProbe)');
    if (ready) return true;
    await delay(120);
  }
  return false;
}

async function printLayout(label) {
  const raw = await js('JSON.stringify(window.__shioriProbe ? window.__shioriProbe.layout() : null)');
  console.log(`[shell] LAYOUT ${label || 'snapshot'} ${raw}`);
}

async function firstMangaId() {
  return js(
    '(document.querySelector(".manga-card, .shelf-row") || {}).getAttribute ? document.querySelector(".manga-card, .shelf-row").getAttribute("data-manga-id") : ""',
  );
}

// ---------------------------------------------------------------------------
// 阶段 2-B 验收：wire 系列 probe
//
// 主进程在这里扮演「自动化测试驱动器」：读真实 DOM 状态（data-engine-state /
// data-library-state / 卡片数 / CSP meta / 封面 img 解码结果）、故意 kill 引擎、
// 再通过页面里的「重连引擎」按钮触发真实重连流程。每个阶段写一份
// .userdata/wire-probe.json（绝不含 token），外层 PowerShell 用它决定何时截屏。
// ---------------------------------------------------------------------------

let probeStarted = false;

async function runProbeOnce() {
  if (probeStarted) return;
  probeStarted = true;
  await runProbe();
}

const WIRE_VIEW_EXPR = `JSON.stringify((() => {
  const root = document.querySelector('.app');
  const lib = document.querySelector('[data-library-state]');
  const cover = document.querySelector('.cover-img');
  const meta = document.querySelector('meta[http-equiv="Content-Security-Policy"]');
  const errorText = document.querySelector('[data-engine-error-text]');
  return {
    engineState: root ? root.getAttribute('data-engine-state') : null,
    libraryState: lib ? lib.getAttribute('data-library-state') : null,
    cards: document.querySelectorAll('.manga-card, .shelf-row').length,
    titles: Array.from(document.querySelectorAll('.card-title, .row-title')).slice(0, 8).map((el) => el.textContent),
    metaLine: Array.from(document.querySelectorAll('.shelf-meta span')).slice(0, 10).map((el) => el.textContent),
    cover: cover ? {
      complete: Boolean(cover.complete),
      naturalWidth: cover.naturalWidth,
      currentSrc: String(cover.currentSrc || '').replace(/token=[^&]+/, 'token=***')
    } : null,
    csp: meta ? meta.getAttribute('content') : null,
    node: { require: typeof require, process: typeof process, module: typeof module },
    shiori: typeof window.shiori,
    probe: typeof window.__shioriProbe,
    banner: Boolean(document.querySelector('[data-engine-banner]')),
    reconnectButton: Boolean(document.querySelector('[data-action="reconnect-engine"]')),
    errorText: errorText ? String(errorText.textContent).slice(0, 500) : null
  };
})())`;

async function readWireView() {
  const raw = await js(WIRE_VIEW_EXPR);
  if (typeof raw !== 'string' || !raw) return null;
  try {
    return JSON.parse(raw);
  } catch {
    return null;
  }
}

function probeStateFile() {
  return path.join(app.getPath('userData'), 'wire-probe.json');
}

function writeProbeStage(stage, extra = {}) {
  const state = {
    mode: probeName,
    stage,
    updatedAt: new Date().toISOString(),
    loadCount,
    appLoaded,
    ...extra,
  };
  try {
    fs.mkdirSync(path.dirname(probeStateFile()), { recursive: true });
    fs.writeFileSync(probeStateFile(), `${JSON.stringify(state, null, 2)}\n`);
  } catch (error) {
    console.log(`[shell] probe-state-write-failed: ${error.message}`);
  }
  console.log(`[shell] probe-stage ${stage} ${JSON.stringify(extra)}`);
}

async function waitWireView(predicate, label, timeoutMs = 25000) {
  const started = Date.now();
  let last = null;
  while (Date.now() - started < timeoutMs) {
    const view = await readWireView();
    if (view) last = view;
    if (view && predicate(view)) return view;
    await delay(150);
  }
  console.log(`[shell] probe-wait-timeout ${label} last=${JSON.stringify(last)}`);
  return null;
}

async function waitDom(selector, timeoutMs = 5000) {
  const started = Date.now();
  while (Date.now() - started < timeoutMs) {
    const found = await js(`Boolean(document.querySelector(${JSON.stringify(selector)}))`);
    if (found) return true;
    await delay(100);
  }
  console.log(`[shell] probe-wait-dom-timeout ${selector}`);
  return false;
}

// ---------------------------------------------------------------------------
// T52：浏览页（扩展源）读数。数据来自真实引擎端点：/api/sources、
// /api/sources/{id}、/preferences、/filters、/browse。
// ---------------------------------------------------------------------------

const SOURCE_VIEW_EXPR = `JSON.stringify((() => {
  const attr = (el, name) => (el && el.getAttribute ? el.getAttribute(name) : null);
  const text = (el) => (el ? String(el.textContent || '').slice(0, 600) : null);
  const root = document.querySelector('[data-source-state]');
  const items = Array.from(document.querySelectorAll('[data-source-id]'));
  const selected = document.querySelector('.source-item.is-selected');
  const config = document.querySelector('[data-source-config-state]');
  const filters = document.querySelector('[data-source-filters-state]');
  const browse = document.querySelector('[data-source-browse-state]');
  const meta = document.querySelector('meta[http-equiv="Content-Security-Policy"]');
  return {
    state: attr(root, 'data-source-state'),
    count: Number(attr(root, 'data-source-count') || 0),
    extensionCount: Number(attr(root, 'data-source-extensions') || 0),
    summary: text(document.querySelector('[data-source-summary]')),
    listVisible: Boolean(document.querySelector('[data-source-list]')),
    names: items.slice(0, 40).map((el) => attr(el, 'data-source-name')),
    selected: selected ? attr(selected, 'data-source-name') : null,
    selectedId: selected ? attr(selected, 'data-source-id') : null,
    detailState: attr(document.querySelector('[data-source-detail-state]'), 'data-source-detail-state'),
    detailTitle: text(document.querySelector('.source-detail-title')),
    configState: attr(config, 'data-source-config-state'),
    configSupported: attr(config, 'data-source-config-supported'),
    configRows: attr(config, 'data-source-config-rows'),
    configNote: text(document.querySelector('[data-source-config-unsupported]')),
    configError: text(document.querySelector('[data-source-config-error]')),
    filtersState: attr(filters, 'data-source-filters-state'),
    filtersCount: attr(filters, 'data-source-filters-count'),
    browseState: attr(browse, 'data-source-browse-state'),
    browseError: text(document.querySelector('[data-source-browse-error]')),
    browseItems: Array.from(document.querySelectorAll('.source-browse-list li')).slice(0, 12).map((el) => el.textContent),
    engineState: attr(document.querySelector('.app'), 'data-engine-state'),
    csp: meta ? attr(meta, 'content') : null,
    node: { require: typeof require, process: typeof process, module: typeof module },
  };
})())`;

async function readSourceView() {
  const raw = await js(SOURCE_VIEW_EXPR);
  if (typeof raw !== 'string' || !raw) return null;
  try {
    return JSON.parse(raw);
  } catch {
    return null;
  }
}

async function waitSourceView(predicate, label, timeoutMs = 60000) {
  const started = Date.now();
  let last = null;
  while (Date.now() - started < timeoutMs) {
    const view = await readSourceView();
    if (view) last = view;
    if (view && predicate(view)) return view;
    await delay(200);
  }
  console.log(`[shell] probe-wait-timeout ${label} last=${JSON.stringify(last)}`);
  return null;
}

/** T52：点击名字以 prefix 开头的源（Komga / Komga (2) / …），返回点到的名字。 */
async function clickSourceByNamePrefix(prefix) {
  const clicked = await js(`(() => {
    const items = Array.from(document.querySelectorAll('[data-source-id]'));
    const target = items.find((el) => String(el.getAttribute('data-source-name') || '').startsWith(${JSON.stringify(prefix)}));
    if (!target) return null;
    target.click();
    return target.getAttribute('data-source-name');
  })()`);
  return typeof clicked === 'string' ? clicked : null;
}

function publicEngineForProbe() {
  const snapshot = engineSnapshot || {};
  return {
    status: snapshot.status || null,
    port: snapshot.port ?? null,
    pid: snapshot.pid ?? null,
    version: snapshot.version ?? null,
    host: snapshot.host ?? null,
    error: snapshot.error
      ? {
          message: snapshot.error.message,
          exitCode: snapshot.error.exitCode ?? null,
          signal: snapshot.error.signal ?? null,
        }
      : null,
  };
}

function cspCheck(view) {
  const port = engineSnapshot ? engineSnapshot.port : null;
  const csp = (view && view.csp) || '';
  return {
    policy: csp,
    exactOrigin: port ? csp.includes(`http://127.0.0.1:${port}`) : false,
    wildcardPort: /127\.0\.0\.1:\*/.test(csp),
    connectSrc: (csp.match(/connect-src [^;]+/) || [null])[0],
    imgSrc: (csp.match(/img-src [^;]+/) || [null])[0],
  };
}

async function finishWireProbe(label) {
  console.log(`[shell] probe-done ${label} loadCount=${loadCount}`);
  if (probeExit) {
    await delay(500);
    console.log('[shell] probe-exit');
    app.quit();
  }
}

async function runWireProbe() {
  console.log(`[shell] wire-probe start mode=${probeName} holdMs=${probeHoldMs}`);

  if (probeName === 'wire-loading') {
    await js("window.__shioriProbe.setView('grid')");
    const view = await waitWireView((v) => v.libraryState === 'loading', 'loading', 25000);
    writeProbeStage('loading', { view, engine: publicEngineForProbe() });
    await delay(probeHoldMs);
    await finishWireProbe('wire-loading');
    return;
  }

  if (probeName === 'wire-failure') {
    const view = await waitWireView(
      (v) => v.engineState === 'failed' && v.libraryState === 'error',
      'startup-failure',
      25000,
    );
    writeProbeStage('failed', { view, engine: publicEngineForProbe() });
    await delay(probeHoldMs);
    await finishWireProbe('wire-failure');
    return;
  }

  if (probeName === 'wire-empty') {
    const view = await waitWireView((v) => v.libraryState === 'empty', 'empty', 25000);
    writeProbeStage('empty', { view, engine: publicEngineForProbe() });
    await delay(probeHoldMs);
    await finishWireProbe('wire-empty');
    return;
  }

  // T52：扩展源列表 / Komga 源详情+配置界面+未配置浏览失败。不要求书架非空——
  // native 模式首次启动书架本来就可能是空的，源列表来自 /api/sources，与书架无关。
  if (probeName === 'wire-sources' || probeName === 'wire-komga') {
    const engineReady = await waitWireView((v) => v.engineState === 'ready', 'engine-ready', 30000);
    if (!engineReady) {
      writeProbeStage('failed', { view: await readWireView(), engine: publicEngineForProbe() });
      await finishWireProbe('wire-engine-not-ready');
      return;
    }
    await js('window.__shioriProbe.navigate("browse")');
    const sourcesView = await waitSourceView(
      (v) => v.state === 'ready' && v.count > 0,
      'sources-ready',
      60000,
    );
    writeProbeStage('sources', {
      sources: sourcesView,
      engine: publicEngineForProbe(),
      csp: cspCheck({ csp: sourcesView ? sourcesView.csp : null }),
    });
    if (!sourcesView) {
      await finishWireProbe('wire-sources-timeout');
      return;
    }
    if (probeName === 'wire-sources') {
      await delay(probeHoldMs);
      await finishWireProbe('wire-sources');
      return;
    }

    // wire-komga：像用户一样点列表里的 Komga（第一个），等详情/配置/筛选器三个请求结束。
    const clicked = await clickSourceByNamePrefix('Komga');
    const detailView = await waitSourceView(
      (v) =>
        Boolean(v.selectedId) &&
        v.detailState !== 'loading' &&
        v.configState !== 'loading' &&
        v.filtersState !== 'loading' &&
        v.detailState !== 'idle' &&
        v.configState !== 'idle',
      'komga-detail',
      60000,
    );
    writeProbeStage('komga-detail', {
      clicked,
      sources: detailView,
      engine: publicEngineForProbe(),
    });
    if (!detailView) {
      await finishWireProbe('wire-komga-detail-timeout');
      return;
    }
    // 给外层取证脚本留出截图窗口（配置界面已经渲染完，浏览按钮还没点）。
    await delay(probeHoldMs);

    const browseClicked = await js(`(() => {
      const btn = document.querySelector('[data-action="source-browse"]');
      if (!btn) return false;
      btn.click();
      return true;
    })()`);
    const browseView = await waitSourceView(
      (v) => v.browseState === 'ready' || v.browseState === 'error',
      'komga-browse',
      60000,
    );
    // 详情面板比一屏长：截屏前滚到底，让「浏览验证」的错误块进入画幅。
    await js(
      '(() => { const el = document.querySelector(".scroll-body"); if (!el) return false; el.scrollTop = el.scrollHeight; return true; })()',
    );
    await delay(350);
    writeProbeStage('komga-browse', {
      browseClicked,
      sources: browseView,
      engine: publicEngineForProbe(),
    });
    await delay(probeHoldMs);
    await finishWireProbe('wire-komga');
    return;
  }

  // 其余三种都要求先看到真实书架数据（不是 mock、不是空态）。
  const ready = await waitWireView(
    (v) => v.libraryState === 'ready' && v.cards > 0,
    'library-ready',
    30000,
  );
  if (!ready) {
    writeProbeStage('failed', { view: await readWireView(), engine: publicEngineForProbe() });
    await finishWireProbe('wire-data-timeout');
    return;
  }

  // 视图：默认强制网格；SHIORI_WIRE_VIEW=list 时才切成列表（避免 localStorage 里的旧偏好
  // 让不同场景的截图口径不一致）。
  const wantedView = process.env.SHIORI_WIRE_VIEW === 'list' ? 'list' : 'grid';
  await js(`window.__shioriProbe.setView(${JSON.stringify(wantedView)})`);
  await delay(350);

  // 等封面解码完成（/img/cover 返回的 1×1 透明 PNG，naturalWidth 必须 > 0）。
  const coverLoaded = await (async () => {
    const started = Date.now();
    while (Date.now() - started < 5000) {
      const view = await readWireView();
      if (view && view.cover && view.cover.complete && view.cover.naturalWidth > 0) return view;
      await delay(150);
    }
    return await readWireView();
  })();

  const health = await js(
    `(async () => {
      try {
        const info = await window.shiori.engine.info();
        const res = await fetch(info.baseUrl + '/health');
        return JSON.stringify({ status: res.status, baseUrl: info.baseUrl, tokenPresent: typeof info.token === 'string' });
      } catch (e) {
        return JSON.stringify({ error: String(e && e.message) });
      }
    })()`,
  );
  const crossPort = await js(
    `fetch('http://127.0.0.1:65500/health').then(() => 'allowed').catch((e) => 'blocked: ' + e.message)`,
  );

  const finalView = (await readWireView()) || coverLoaded;
  const dataStage = {
    view: finalView,
    csp: cspCheck(finalView),
    health: safeParse(health),
    crossPortFetch: crossPort,
    engine: publicEngineForProbe(),
  };
  writeProbeStage('ready', dataStage);

  if (probeName === 'wire') {
    await delay(probeHoldMs);
    await finishWireProbe('wire');
    return;
  }

  // 外壳清单 / 详情抽屉：用真实引擎数据取证（不是 mock 行）。
  if (probeName === 'wire-checklist' || probeName === 'wire-detail') {
    if (probeName === 'wire-checklist') {
      await js('window.__shioriProbe.setView("grid")');
      await delay(300);
      await js('window.__shioriProbe.openChecklist()');
      await waitDom('.overlay', 5000);
      // 清单很长：滚到底，让「引擎连接（实时）」一段进入截图画幅。
      await js(
        '(() => { const el = document.querySelector(".sheet-body"); if (!el) return false; el.scrollTop = el.scrollHeight; return true; })()',
      );
      await delay(350);
      writeProbeStage('checklist', {
        view: await readWireView(),
        engine: publicEngineForProbe(),
      });
    } else {
      const id = await firstMangaId();
      await js(`window.__shioriProbe.openDetail(${JSON.stringify(id || '')})`);
      // T54：详情从抽屉改成整页（内容列 840），等它真正取到 /api/manga 的结果再截图。
      await waitDom('[data-detail-state="ready"], [data-detail-state="error"]', 12000);
      writeProbeStage('detail', {
        view: await readWireView(),
        detailTitle: await js('(document.querySelector(".detail-title") || {}).textContent || null'),
        engine: publicEngineForProbe(),
      });
    }
    await delay(probeHoldMs);
    await finishWireProbe(probeName);
    return;
  }

  // 故意 kill 引擎：close 分支应进入 crashed 且 renderer 显示可读横幅/错误页。
  const killedPid = engine ? engine.killForProbe() : null;
  writeProbeStage('kill-requested', { pid: killedPid, engine: publicEngineForProbe() });
  const crashed = await waitWireView((v) => v.engineState === 'crashed', 'crashed', 20000);
  writeProbeStage('crashed', { view: crashed, engine: publicEngineForProbe() });

  if (probeName === 'wire-crash') {
    await delay(probeHoldMs);
    await finishWireProbe('wire-crash');
    return;
  }

  // wire-recover：等横幅出现后点击页面里的真实按钮（与用户点击同一个 handler）。
  await delay(800);
  const clicked = await js(`(() => {
    const btn = document.querySelector('[data-action="reconnect-engine"]');
    if (!btn) return false;
    btn.click();
    return true;
  })()`);
  console.log(`[shell] wire-probe reconnect clicked=${clicked}`);
  writeProbeStage('reconnect-clicked', { clicked, engine: publicEngineForProbe() });

  const recovered = await waitWireView(
    (v) => v.engineState === 'ready' && v.libraryState === 'ready' && v.cards > 0,
    'recovered',
    45000,
  );
  writeProbeStage('recovered', { view: recovered, engine: publicEngineForProbe(), reloadCount: loadCount });
  await delay(probeHoldMs);
  await finishWireProbe('wire-recover');
}

function safeParse(raw) {
  if (typeof raw !== 'string') return null;
  try {
    return JSON.parse(raw);
  } catch {
    return raw;
  }
}

async function runProbe() {
  await delay(probeDelay);
  const ready = await waitForRendererProbe(15000);
  if (!ready) {
    console.log(`[shell] probe-abort renderer probe 未就绪 (probe=${probeName})`);
    if (probeExit) app.quit();
    return;
  }

  if (probeName.startsWith('wire')) {
    try {
      await runWireProbe();
    } catch (error) {
      console.log(`[shell] probe-failed ${probeName}: ${error.message}`);
      writeProbeStage('failed', { error: error.message, view: await readWireView() });
      if (probeExit) {
        await delay(400);
        app.quit();
      }
    }
    return;
  }

  try {
    switch (probeName) {
      case 'layout':
        await js("window.__shioriProbe.setView('grid')");
        await delay(350);
        await printLayout('grid');
        break;
      case 'layout-list':
        await js("window.__shioriProbe.setView('list')");
        await delay(350);
        await printLayout('list');
        break;
      case 'list':
        await js("window.__shioriProbe.setView('list')");
        console.log('[shell] probe: view=list');
        break;
      case 'grid':
        await js("window.__shioriProbe.setView('grid')");
        console.log('[shell] probe: view=grid');
        break;
      case 'checklist':
        await js("window.__shioriProbe.setView('grid')");
        await delay(350);
        await printLayout('before-checklist');
        await js('window.__shioriProbe.openChecklist()');
        console.log('[shell] probe: checklist opened');
        break;
      case 'detail': {
        await js("window.__shioriProbe.setView('grid')");
        await delay(250);
        const id = await firstMangaId();
        await js(`window.__shioriProbe.openDetail(${JSON.stringify(id || '')})`);
        console.log(`[shell] probe: detail opened id=${id}`);
        break;
      }
      case 'context-menu': {
        await js("window.__shioriProbe.setView('grid')");
        await delay(250);
        const id = await firstMangaId();
        await js(`window.__shioriProbe.openContextMenu(${JSON.stringify(id || '')})`);
        console.log(`[shell] probe: native context menu opened id=${id}`);
        break;
      }
      case 'context-menu-blank':
        await js('window.__shioriProbe.openContextMenu()');
        console.log('[shell] probe: native context menu (blank area) opened');
        break;
      case 'maximize':
        win.maximize();
        console.log('[shell] probe: maximize');
        break;
      case 'unmaximize':
        win.unmaximize();
        console.log('[shell] probe: unmaximize');
        break;
      case 'external':
        await js("window.open('https://example.com/shiori-external-probe')");
        console.log('[shell] probe: window.open dispatched');
        await delay(600);
        break;
      default:
        console.log(`[shell] probe: 未知取值 ${probeName}`);
    }
    console.log(`[shell] probe-done ${probeName} loadCount=${loadCount}`);
  } catch (error) {
    console.log(`[shell] probe-failed ${probeName}: ${error.message}`);
  }

  if (probeExit) {
    await delay(400);
    console.log('[shell] probe-exit');
    app.quit();
  }
}

// ---------------------------------------------------------------------------
// T62：备份文件检查 + 缓存清理
//
// 主进程只做 renderer 做不到的两件事：
//  1. 读「用户在原生对话框里选中/指定」的备份文件，给出导入前的条目预览
//     （界面不能碰文件系统；zip 是明文 JSON，官方 .tachibk 是 gzip+protobuf，这里只数条目）；
//  2. 清理引擎缓存目录与 Electron 的 HTTP 图片缓存 —— 引擎没有 clearCache 端点
//     （T57 §6 #3），清理由外壳执行，释放量由「清理前后各自实测」给出。
//
// 边界：主进程不调引擎 HTTP、不代理 API；清理目标只有 <engineDataDir>/cache（引擎自己上报的
// cacheDirectory 的父级结构是固定约定，见 ShioriEngine）与外壳自己的 Cache 目录。
// inspect 只接受本次会话里由原生对话框返回过的路径（approved），renderer 不能凭空读任意文件。
// ---------------------------------------------------------------------------

const BACKUP_FILE_LIMIT_BYTES = 256 * 1024 * 1024;
const BACKUP_ENTRY_LIMIT_BYTES = 64 * 1024 * 1024;
const BACKUP_PREVIEW_MANGA_LIMIT = 2000;
/** 只有「本次会话的原生对话框返回过」的路径才允许读（窄通道，不变成任意文件读取器）。 */
const approvedBackupPaths = new Set();

function backupSuggestedFileName(now = new Date()) {
  const pad = (value) => String(value).padStart(2, '0');
  return (
    `shiori-backup-${now.getFullYear()}${pad(now.getMonth() + 1)}${pad(now.getDate())}` +
    `-${pad(now.getHours())}${pad(now.getMinutes())}${pad(now.getSeconds())}.zip`
  );
}

function approveBackupPath(raw) {
  if (typeof raw !== 'string' || !raw.trim()) return null;
  const resolved = path.resolve(raw);
  approvedBackupPaths.add(resolved);
  return resolved;
}

function isApprovedBackupPath(raw) {
  return typeof raw === 'string' && approvedBackupPaths.has(path.resolve(raw));
}

function fileSizeSafe(file) {
  try {
    const stat = fs.statSync(file);
    return stat.isFile() ? stat.size : null;
  } catch {
    return null;
  }
}

// --- zip（Shiori 备份就是明文 JSON 的 zip） ---------------------------------

function findZipEndOfCentralDirectory(buffer) {
  const min = Math.max(0, buffer.length - 65557);
  for (let offset = buffer.length - 22; offset >= min; offset -= 1) {
    if (buffer.readUInt32LE(offset) === 0x06054b50) return offset;
  }
  return -1;
}

/** 解析中央目录：name -> { method, compSize, uncompSize, localOffset }。 */
function readZipCentralDirectory(buffer) {
  const eocd = findZipEndOfCentralDirectory(buffer);
  if (eocd < 0) throw new Error('找不到中央目录结尾（EOCD）');
  const total = buffer.readUInt16LE(eocd + 10);
  const directoryOffset = buffer.readUInt32LE(eocd + 16);
  const entries = new Map();
  let cursor = directoryOffset;
  for (let index = 0; index < total; index += 1) {
    if (cursor + 46 > buffer.length || buffer.readUInt32LE(cursor) !== 0x02014b50) {
      throw new Error('中央目录条目损坏');
    }
    const method = buffer.readUInt16LE(cursor + 10);
    const compSize = buffer.readUInt32LE(cursor + 20);
    const uncompSize = buffer.readUInt32LE(cursor + 24);
    const nameLength = buffer.readUInt16LE(cursor + 28);
    const extraLength = buffer.readUInt16LE(cursor + 30);
    const commentLength = buffer.readUInt16LE(cursor + 32);
    const localOffset = buffer.readUInt32LE(cursor + 42);
    if (nameLength === 0 || cursor + 46 + nameLength > buffer.length) {
      throw new Error('中央目录名称越界');
    }
    const name = buffer.toString('utf8', cursor + 46, cursor + 46 + nameLength);
    entries.set(name, { method, compSize, uncompSize, localOffset });
    cursor += 46 + nameLength + extraLength + commentLength;
  }
  return entries;
}

function readZipEntryBytes(buffer, entry) {
  if (entry.localOffset + 30 > buffer.length) throw new Error('本地文件头越界');
  if (buffer.readUInt32LE(entry.localOffset) !== 0x04034b50) throw new Error('本地文件头签名不对');
  const nameLength = buffer.readUInt16LE(entry.localOffset + 26);
  const extraLength = buffer.readUInt16LE(entry.localOffset + 28);
  const start = entry.localOffset + 30 + nameLength + extraLength;
  const end = start + entry.compSize;
  if (end > buffer.length) throw new Error('条目数据越界');
  const raw = buffer.subarray(start, end);
  if (entry.method === 0) return Buffer.from(raw);
  if (entry.method === 8) {
    return zlib.inflateRawSync(raw, {
      maxOutputLength: Math.max(1, Math.min(entry.uncompSize || BACKUP_ENTRY_LIMIT_BYTES, BACKUP_ENTRY_LIMIT_BYTES)),
    });
  }
  throw new Error(`不支持的 zip 压缩方式：${entry.method}`);
}

function inspectShioriZip(buffer, base) {
  let entries;
  try {
    entries = readZipCentralDirectory(buffer);
  } catch (error) {
    return { ok: false, code: 'backup_invalid', message: `不是合法 zip：${error.message}` };
  }
  const required = ['manifest.json', 'library.json', 'categories.json', 'history.json', 'preferences.json'];
  const missing = required.filter((name) => !entries.has(name));
  if (missing.length > 0) {
    return {
      ok: false,
      code: 'backup_invalid',
      message: `zip 里缺少 ${missing.join('、')}，不是 Shiori 备份`,
    };
  }
  const readJson = (name) => {
    const bytes = readZipEntryBytes(buffer, entries.get(name));
    if (bytes.length > BACKUP_ENTRY_LIMIT_BYTES) {
      throw new Error(`${name} 超过 ${BACKUP_ENTRY_LIMIT_BYTES} 字节，拒绝读取`);
    }
    return JSON.parse(bytes.toString('utf8'));
  };
  let manifest;
  let library;
  let categories;
  let history;
  let preferences;
  try {
    manifest = readJson('manifest.json');
    library = readJson('library.json');
    categories = readJson('categories.json');
    history = readJson('history.json');
    preferences = readJson('preferences.json');
  } catch (error) {
    return { ok: false, code: 'backup_invalid', message: `备份条目无法解析：${error.message}` };
  }
  if (!manifest || manifest.format !== 'shiori-backup') {
    return {
      ok: false,
      code: 'backup_invalid',
      message: `不是 Shiori 备份：format=${manifest ? manifest.format : '缺失'}（期望 shiori-backup）`,
    };
  }
  const rawMangas = library && Array.isArray(library.mangas) ? library.mangas : [];
  const mangas = rawMangas.slice(0, BACKUP_PREVIEW_MANGA_LIMIT).map((manga) => ({
    source: String(manga && manga.source !== undefined ? manga.source : ''),
    url: manga && typeof manga.url === 'string' ? manga.url : '',
    title: manga && typeof manga.title === 'string' ? manga.title : '',
    chapterCount: manga && Array.isArray(manga.chapters) ? manga.chapters.length : 0,
    categories:
      manga && Array.isArray(manga.categories)
        ? manga.categories.filter((name) => typeof name === 'string')
        : [],
    hasEdit: Boolean(manga && manga.edit),
  }));
  const categoryNames = (Array.isArray(categories) ? categories : [])
    .map((category) => (category && typeof category.name === 'string' ? category.name : null))
    .filter(Boolean);
  const historyRows = Array.isArray(history) ? history : [];
  const preferenceKeys =
    preferences && preferences.preferences && typeof preferences.preferences === 'object'
      ? Object.keys(preferences.preferences)
      : [];
  const entryList = [...entries.entries()].map(([name, entry]) => ({
    name,
    bytes: entry.uncompSize || entry.compSize || 0,
  }));
  const manifestCounts = (manifest && manifest.counts) || {};
  const schemaVersion = Number(manifest.schemaVersion);
  const warnings = [];
  if (schemaVersion !== 1) {
    warnings.push(
      `schemaVersion=${manifest.schemaVersion}（本应用支持 1）：引擎会以 backup_schema_unsupported 拒绝导入`,
    );
  }
  if (typeof manifestCounts.mangas === 'number' && manifestCounts.mangas !== rawMangas.length) {
    warnings.push(`manifest 说 ${manifestCounts.mangas} 部作品，library.json 实际 ${rawMangas.length} 部`);
  }
  if (rawMangas.length > mangas.length) {
    warnings.push(`只预览前 ${mangas.length} 部作品（共 ${rawMangas.length} 部）`);
  }
  const chaptersComputed = mangas.reduce((sum, manga) => sum + manga.chapterCount, 0);
  const counts = {
    mangas: rawMangas.length,
    chapters: typeof manifestCounts.chapters === 'number' ? manifestCounts.chapters : chaptersComputed,
    categories: categoryNames.length,
    categoryLinks: typeof manifestCounts.categoryLinks === 'number' ? manifestCounts.categoryLinks : null,
    history: historyRows.length,
    metadataEdits: typeof manifestCounts.metadataEdits === 'number' ? manifestCounts.metadataEdits : null,
    preferences: preferenceKeys.length,
  };
  return {
    ok: true,
    kind: 'shiori',
    ...base,
    format: 'shiori-backup',
    schemaVersion,
    supportedSchemaVersion: 1,
    appVersion: typeof manifest.appVersion === 'string' ? manifest.appVersion : null,
    databaseSchemaVersion:
      typeof manifest.databaseSchemaVersion === 'number' ? manifest.databaseSchemaVersion : null,
    createdAtIso: typeof manifest.createdAtIso === 'string' ? manifest.createdAtIso : null,
    counts,
    mangas,
    mangasTruncated: rawMangas.length > mangas.length,
    categoryNames,
    preferenceKeys,
    entries: entryList,
    warnings,
  };
}

// --- 官方 Komikku .tachibk（gzip + protobuf）--------------------------------
//
// 只做导入前预览需要的计数与身份字段；正式导入仍由引擎解码（:data 的 KomikkuTachibk），
// 这里不复制映射规则，字段号取自该文件 KDoc（与 Komikku 官方 model 对齐）。

function protobufVarint(buffer, offset) {
  let value = 0;
  let shift = 0;
  let cursor = offset;
  while (cursor < buffer.length) {
    const byte = buffer[cursor];
    value += (byte & 0x7f) * Math.pow(2, shift);
    cursor += 1;
    if ((byte & 0x80) === 0) return { value, next: cursor };
    shift += 7;
    if (shift > 63) throw new Error('varint 过长');
  }
  throw new Error('varint 被截断');
}

function protobufTag(buffer, offset) {
  const raw = protobufVarint(buffer, offset);
  return { field: Math.floor(raw.value / 8), wire: raw.value % 8, next: raw.next };
}

function protobufSkip(buffer, offset, wire) {
  if (wire === 0) return protobufVarint(buffer, offset).next;
  if (wire === 1) return offset + 8;
  if (wire === 2) {
    const length = protobufVarint(buffer, offset);
    return length.next + length.value;
  }
  if (wire === 5) return offset + 4;
  throw new Error(`不支持的 protobuf wire type：${wire}`);
}

function protobufString(buffer, offset) {
  const length = protobufVarint(buffer, offset);
  const start = length.next;
  const end = start + length.value;
  if (end > buffer.length) throw new Error('protobuf 字符串越界');
  return { value: buffer.toString('utf8', start, end), next: end };
}

function readPackedVarints(buffer, start, end) {
  const values = [];
  let cursor = start;
  while (cursor < end) {
    const item = protobufVarint(buffer, cursor);
    values.push(item.value);
    cursor = item.next;
  }
  return values;
}

/** BackupManga：source=1 url=2 title=3 chapters=16 categories=17(favorite=100 history=104)。 */
function parseTachibkManga(buffer) {
  const manga = { source: '0', url: '', title: '', chapterCount: 0, categoryOrders: [], historyCount: 0 };
  let cursor = 0;
  while (cursor < buffer.length) {
    const tag = protobufTag(buffer, cursor);
    if (tag.wire === 2) {
      const length = protobufVarint(buffer, tag.next);
      const start = length.next;
      const end = start + length.value;
      if (end > buffer.length) throw new Error('protobuf 消息越界');
      if (tag.field === 2) manga.url = buffer.toString('utf8', start, end);
      else if (tag.field === 3) manga.title = buffer.toString('utf8', start, end);
      else if (tag.field === 16) manga.chapterCount += 1;
      else if (tag.field === 17) manga.categoryOrders.push(...readPackedVarints(buffer, start, end));
      else if (tag.field === 104) manga.historyCount += 1;
      cursor = end;
    } else if (tag.wire === 0) {
      const value = protobufVarint(buffer, tag.next);
      if (tag.field === 1) manga.source = String(value.value);
      else if (tag.field === 17) manga.categoryOrders.push(value.value);
      cursor = value.next;
    } else {
      cursor = protobufSkip(buffer, tag.next, tag.wire);
    }
  }
  return manga;
}

/** BackupCategory：name=1 order=2。 */
function parseTachibkCategory(buffer) {
  const category = { name: '', order: -1 };
  let cursor = 0;
  while (cursor < buffer.length) {
    const tag = protobufTag(buffer, cursor);
    if (tag.wire === 2 && tag.field === 1) {
      const value = protobufString(buffer, tag.next);
      category.name = value.value;
      cursor = value.next;
    } else if (tag.wire === 0) {
      const value = protobufVarint(buffer, tag.next);
      if (tag.field === 2) category.order = value.value;
      cursor = value.next;
    } else {
      cursor = protobufSkip(buffer, tag.next, tag.wire);
    }
  }
  return category;
}

function parseTachibkPayload(payload) {
  const mangas = [];
  const rawCategories = [];
  let historyCount = 0;
  let linkCount = 0;
  let cursor = 0;
  while (cursor < payload.length) {
    const tag = protobufTag(payload, cursor);
    if (tag.wire === 2) {
      const length = protobufVarint(payload, tag.next);
      const start = length.next;
      const end = start + length.value;
      if (end > payload.length) throw new Error('protobuf 顶层消息越界');
      if (tag.field === 1) {
        const manga = parseTachibkManga(payload.subarray(start, end));
        mangas.push(manga);
        historyCount += manga.historyCount;
        linkCount += manga.categoryOrders.length;
      } else if (tag.field === 2) {
        rawCategories.push(parseTachibkCategory(payload.subarray(start, end)));
      }
      cursor = end;
    } else if (tag.wire === 0) {
      cursor = protobufVarint(payload, tag.next).next;
    } else {
      cursor = protobufSkip(payload, tag.next, tag.wire);
    }
  }
  const nameByOrder = new Map();
  rawCategories.forEach((category, index) => {
    nameByOrder.set(category.order >= 0 ? category.order : index, category.name);
  });
  for (const manga of mangas) {
    manga.categories = manga.categoryOrders.map((order) => nameByOrder.get(order)).filter(Boolean);
  }
  return {
    mangas,
    categoryNames: rawCategories.map((category) => category.name).filter(Boolean),
    historyCount,
    linkCount,
  };
}

function inspectTachibk(buffer, base) {
  let payload;
  try {
    payload = zlib.gunzipSync(buffer, { maxOutputLength: BACKUP_FILE_LIMIT_BYTES });
  } catch (error) {
    return { ok: false, code: 'backup_invalid', message: `官方 .tachibk 的 gzip 解压失败：${error.message}` };
  }
  let parsed;
  try {
    parsed = parseTachibkPayload(payload);
  } catch (error) {
    return { ok: false, code: 'backup_invalid', message: `官方 .tachibk 的 protobuf 无法解析：${error.message}` };
  }
  if (parsed.mangas.length === 0 && parsed.categoryNames.length === 0) {
    return { ok: false, code: 'backup_invalid', message: '官方 .tachibk 里没有作品也没有分类，可能不是备份文件' };
  }
  const previewMangas = parsed.mangas.slice(0, BACKUP_PREVIEW_MANGA_LIMIT).map((manga) => ({
    source: manga.source,
    url: manga.url,
    title: manga.title,
    chapterCount: manga.chapterCount,
    categories: manga.categories,
    hasEdit: false,
  }));
  const warnings = [
    '官方 .tachibk 没有 manifest：条目数是外壳按官方字段号解析的计数；正式导入由引擎解码。',
    '官方格式不携带 Shiori 偏好，导入不会重置本机设置。',
  ];
  if (parsed.mangas.length > previewMangas.length) {
    warnings.push(`只预览前 ${previewMangas.length} 部作品（共 ${parsed.mangas.length} 部）`);
  }
  return {
    ok: true,
    kind: 'tachibk',
    ...base,
    format: 'komikku-tachibk',
    schemaVersion: null,
    supportedSchemaVersion: 1,
    appVersion: 'Komikku',
    databaseSchemaVersion: null,
    createdAtIso: base.modifiedIso || null,
    counts: {
      mangas: parsed.mangas.length,
      chapters: parsed.mangas.reduce((sum, manga) => sum + manga.chapterCount, 0),
      categories: parsed.categoryNames.length,
      categoryLinks: parsed.linkCount,
      history: parsed.historyCount,
      metadataEdits: null,
      preferences: 0,
    },
    mangas: previewMangas,
    mangasTruncated: parsed.mangas.length > previewMangas.length,
    categoryNames: parsed.categoryNames,
    preferenceKeys: [],
    entries: [],
    warnings,
  };
}

function inspectBackupFile(rawPath) {
  const resolved = path.resolve(typeof rawPath === 'string' ? rawPath : '');
  if (typeof rawPath !== 'string' || !rawPath.trim()) {
    return { ok: false, code: 'bad_path', message: '没有备份文件路径' };
  }
  if (!isApprovedBackupPath(resolved)) {
    return {
      ok: false,
      code: 'path_not_approved',
      message: '这个路径不是本次会话通过原生对话框选择的文件；请重新选择备份文件。',
    };
  }
  let stat;
  try {
    stat = fs.statSync(resolved);
  } catch {
    return { ok: false, code: 'file_missing', message: `备份文件不存在：${resolved}` };
  }
  if (!stat.isFile()) return { ok: false, code: 'backup_invalid', message: `不是文件：${resolved}` };
  if (stat.size === 0) return { ok: false, code: 'backup_invalid', message: '备份文件是空的（0 字节）' };
  if (stat.size > BACKUP_FILE_LIMIT_BYTES) {
    return {
      ok: false,
      code: 'backup_invalid',
      message: `备份文件 ${stat.size} 字节超过 ${BACKUP_FILE_LIMIT_BYTES} 字节上限，拒绝读取`,
    };
  }
  let buffer;
  try {
    buffer = fs.readFileSync(resolved);
  } catch (error) {
    return { ok: false, code: 'io_error', message: `读取备份文件失败：${error.message}` };
  }
  const base = {
    path: resolved,
    fileName: path.basename(resolved),
    bytes: stat.size,
    modifiedIso: new Date(stat.mtimeMs).toISOString(),
  };
  const extension = path.extname(resolved).toLowerCase();
  const isGzip = buffer.length >= 2 && buffer[0] === 0x1f && buffer[1] === 0x8b;
  const isZip = buffer.length >= 2 && buffer[0] === 0x50 && buffer[1] === 0x4b;
  if (isGzip) return inspectTachibk(buffer, base);
  if (extension === '.tachibk') {
    return { ok: false, code: 'backup_invalid', message: '扩展名是 .tachibk，但文件没有 gzip 头（可能已损坏）' };
  }
  if (isZip) return inspectShioriZip(buffer, base);
  return {
    ok: false,
    code: 'backup_invalid',
    message: '既不是 zip（PK 头）也不是官方 .tachibk（gzip 头），无法识别为备份文件',
  };
}

// --- 缓存：引擎 cache 目录 + 外壳 HTTP 图片缓存 -----------------------------

/** 引擎数据目录里的缓存目录（ShioriEngine: File(dataDir, "cache")）。 */
function engineCacheDirectory() {
  const snapshot = engineSnapshot || (engine ? engine.snapshot() : null);
  const dataDir = snapshot && typeof snapshot.dataDir === 'string' ? snapshot.dataDir : null;
  if (!dataDir || !dataDir.trim()) return null;
  return path.join(path.resolve(dataDir), 'cache');
}

function measureDirectory(root) {
  const result = { files: 0, bytes: 0 };
  const walk = (dir) => {
    let items;
    try {
      items = fs.readdirSync(dir, { withFileTypes: true });
    } catch {
      return;
    }
    for (const item of items) {
      const full = path.join(dir, item.name);
      if (item.isDirectory()) {
        walk(full);
      } else if (item.isFile()) {
        result.files += 1;
        result.bytes += fileSizeSafe(full) || 0;
      }
    }
  };
  walk(root);
  return result;
}

/** 删除目录内容（保留根目录），逐个文件统计；被占用的文件只记录、不重试。 */
function deleteDirectoryContents(root) {
  const result = { removedFiles: 0, freedBytes: 0, failed: [] };
  const walk = (dir, depth) => {
    let items;
    try {
      items = fs.readdirSync(dir, { withFileTypes: true });
    } catch (error) {
      if (depth > 0) result.failed.push(`${path.basename(dir)}: ${error.code || error.message}`);
      return;
    }
    for (const item of items) {
      const full = path.join(dir, item.name);
      if (item.isDirectory()) {
        walk(full, depth + 1);
        try {
          if (fs.readdirSync(full).length === 0) fs.rmdirSync(full);
        } catch {
          // 目录里还有删不掉的项就留着，不制造「已清空」的假象
        }
      } else if (item.isFile()) {
        const size = fileSizeSafe(full) || 0;
        try {
          fs.unlinkSync(full);
          result.removedFiles += 1;
          result.freedBytes += size;
        } catch (error) {
          result.failed.push(`${item.name}: ${error.code || error.message}`);
        }
      } else {
        result.failed.push(`${item.name}: 不是常规文件，未删除`);
      }
    }
  };
  walk(root, 0);
  return result;
}

function shellHttpCacheDirectory() {
  return path.join(app.getPath('userData'), 'Cache');
}

function cacheInfo() {
  const cacheDir = engineCacheDirectory();
  const shellDirectory = shellHttpCacheDirectory();
  const shell = measureDirectory(shellDirectory);
  return {
    ok: true,
    engineReady: Boolean(cacheDir),
    engineCacheDirectory: cacheDir,
    shellCacheDirectory: shellDirectory,
    shellCacheBytes: shell.bytes,
    shellCacheFiles: shell.files,
  };
}

async function clearCaches() {
  const cacheDir = engineCacheDirectory();
  if (!cacheDir) {
    return { ok: false, code: 'engine_not_ready', message: '引擎还没就绪（没有 dataDir），无法定位缓存目录' };
  }
  if (path.basename(cacheDir) !== 'cache') {
    return { ok: false, code: 'bad_target', message: `拒绝清理：目标不是 cache 目录（${cacheDir}）` };
  }
  const engineBefore = measureDirectory(cacheDir);
  const engineRemoval = deleteDirectoryContents(cacheDir);
  const engineAfter = measureDirectory(cacheDir);

  const shellDirectory = shellHttpCacheDirectory();
  const shellBefore = measureDirectory(shellDirectory);
  let shellClearError = null;
  try {
    await session.defaultSession.clearCache();
  } catch (error) {
    shellClearError = error.message;
  }
  await new Promise((resolve) => setTimeout(resolve, 400));
  const shellAfter = measureDirectory(shellDirectory);

  console.log(
    `[shell] clear-cache engine=${engineBefore.bytes}->${engineAfter.bytes} ` +
      `shell=${shellBefore.bytes}->${shellAfter.bytes} at=${new Date().toISOString()}`,
  );
  return {
    ok: true,
    at: Date.now(),
    engineCacheDirectory: cacheDir,
    engine: {
      beforeBytes: engineBefore.bytes,
      afterBytes: engineAfter.bytes,
      freedBytes: Math.max(0, engineBefore.bytes - engineAfter.bytes),
      filesBefore: engineBefore.files,
      filesAfter: engineAfter.files,
      removedFiles: engineRemoval.removedFiles,
      failed: engineRemoval.failed.slice(0, 20),
    },
    shell: {
      cacheDirectory: shellDirectory,
      beforeBytes: shellBefore.bytes,
      afterBytes: shellAfter.bytes,
      freedBytes: Math.max(0, shellBefore.bytes - shellAfter.bytes),
      filesBefore: shellBefore.files,
      filesAfter: shellAfter.files,
      error: shellClearError,
    },
  };
}

// ---------------------------------------------------------------------------
// IPC：窄接口（preload 只代理白名单方法；不暴露 ipcRenderer / 任意通道）
// ---------------------------------------------------------------------------
function registerIpc() {
  // 阶段 2-B：renderer 直连引擎所需的 { port, token }（只在 ready 时带 token）
  ipcMain.handle('shiori:engine-info', () => enginePublicSnapshot());

  // 重连：重拉 JVM 子进程 + 重新握手；成功后主进程会重写 CSP 并重新加载应用。
  ipcMain.handle('shiori:engine-restart', () => {
    if (!engine) return { accepted: false, reason: '引擎管理器未初始化' };
    if (engineRestarting) return { accepted: false, reason: '重连已在进行中' };
    // 先返回 accepted，让 renderer 立刻进入「正在重启」状态；结果通过 state 事件/重载体现。
    void restartEngine();
    return { accepted: true };
  });

  ipcMain.handle('shiori:context-menu', (event, raw) => {
    const sender = BrowserWindow.fromWebContents(event.sender) || win;
    const ctx = {
      target: raw && raw.target === 'manga' ? 'manga' : 'background',
      id: raw && typeof raw.id === 'string' ? raw.id : null,
      title: raw && typeof raw.title === 'string' ? raw.title : '',
    };
    const menu = Menu.buildFromTemplate(contextMenuItems(ctx));

    // 用触发点定位菜单（屏幕 DIP 坐标），不依赖系统光标位置：截图取证要可复现
    const content = sender.getContentBounds();
    const clientX = Number(raw && raw.clientX);
    const clientY = Number(raw && raw.clientY);
    const hasAnchor = Number.isFinite(clientX) && Number.isFinite(clientY);
    const popupOptions = hasAnchor
      ? { window: sender, x: Math.round(content.x + clientX), y: Math.round(content.y + clientY) }
      : { window: sender };

    console.log(`[shell] context-menu request target=${ctx.target} id=${ctx.id} anchor=${hasAnchor ? `${clientX},${clientY}` : 'cursor'}`);
    menu.popup(popupOptions);
  });

  ipcMain.handle('shiori:open-external', (_event, url) => openExternal(url));

  ipcMain.handle('shiori:copy-text', (_event, text) => {
    if (typeof text !== 'string' || text.length === 0) return false;
    clipboard.writeText(text);
    console.log(`[shell] clipboard.writeText ${text.length} chars`);
    return true;
  });

  ipcMain.handle('shiori:app-info', () => ({
    productName: app.getName(),
    version: app.getVersion(),
    versions: {
      electron: process.versions.electron,
      chromium: process.versions.chrome,
      node: process.versions.node,
    },
    userData: app.getPath('userData'),
    frame: true,
  }));

  // T60：扩展安装用的原生「打开文件」对话框。
  //
  // 白名单式窄接口：renderer 不能传路径、不能传 filters、不能传标题 —— 这里只接受
  // 「选一个扩展包」这一种意图，过滤条件由主进程自己定（.apk/.jar）。返回值只有
  // { canceled, path, fileName }；路径由用户在弹出的真实对话框里选择，主进程不生成。
  // 对话框是模态的（父窗口 = 发起请求的窗口），用户取消时 canceled=true。
  // Release support: open one of the app's own folders in Explorer/Finder. No arbitrary
  // path is accepted; all three targets are resolved inside the package/engine data root.
  ipcMain.handle('shiori:open-folder', async (_event, target) => {
    const snapshot = enginePublicSnapshot();
    const dataRoot = typeof snapshot?.dataDir === 'string' && snapshot.dataDir.trim()
      ? path.resolve(snapshot.dataDir)
      : null;
    const roots = {
      data: dataRoot,
      logs: dataRoot ? path.join(dataRoot, 'logs') : null,
      extensions: dataRoot ? path.join(dataRoot, 'extensions') : null,
      local: dataRoot ? path.join(dataRoot, 'local') : null,
    };
    if (!Object.prototype.hasOwnProperty.call(roots, target)) {
      return { ok: false, reason: '不支持的目录' };
    }
    const resolved = roots[target];
    if (!resolved) return { ok: false, reason: '引擎还没有给出数据目录' };
    try {
      fs.mkdirSync(resolved, { recursive: true });
    } catch {
      return { ok: false, reason: '目录不存在且无法创建' };
    }
    const failure = await shell.openPath(resolved);
    console.log(`[shell] open-folder target=${target} path=${resolved} ${failure ? `failed=${failure}` : 'ok'}`);
    return failure ? { ok: false, reason: failure } : { ok: true };
  });

  ipcMain.handle('shiori:pick-extension-package', async (event) => {
    const sender = BrowserWindow.fromWebContents(event.sender) || win;
    if (!sender) {
      console.log('[shell] pick-extension-package no-window');
      return { canceled: true, path: null, fileName: null };
    }
    const result = await dialog.showOpenDialog(sender, {
      title: '选择要安装的扩展（.apk / .jar）',
      buttonLabel: '安装此扩展',
      properties: ['openFile'],
      filters: [
        { name: '扩展包（.apk / .jar）', extensions: ['apk', 'jar'] },
        { name: '全部文件', extensions: ['*'] },
      ],
    });
    const canceled = Boolean(result.canceled) || !Array.isArray(result.filePaths) || result.filePaths.length === 0;
    const selected = canceled ? null : result.filePaths[0];
    console.log(
      `[shell] pick-extension-package canceled=${canceled} file=${selected ? path.basename(selected) : ''}`,
    );
    return {
      canceled,
      path: selected,
      fileName: selected ? path.basename(selected) : null,
    };
  });

  // T62：备份导出的原生「保存文件」对话框。
  // 与 T60 同一个窄通道约定：renderer 不能传路径 / filters / 标题，主进程写死过滤条件
  // （.zip，导出格式没有变）与建议文件名；返回 { canceled, path, fileName }。
  ipcMain.handle('shiori:pick-backup-save', async (event) => {
    const sender = BrowserWindow.fromWebContents(event.sender) || win;
    if (!sender) {
      console.log('[shell] pick-backup-save no-window');
      return { canceled: true, path: null, fileName: null };
    }
    const result = await dialog.showSaveDialog(sender, {
      title: '导出 Shiori 备份',
      buttonLabel: '保存备份',
      defaultPath: path.join(app.getPath('documents'), backupSuggestedFileName()),
      filters: [{ name: 'Shiori 备份（.zip）', extensions: ['zip'] }],
      properties: ['showOverwriteConfirmation', 'createDirectory'],
    });
    const canceled = Boolean(result.canceled) || !result.filePath;
    const selected = canceled ? null : result.filePath;
    if (selected) approveBackupPath(selected);
    console.log(
      `[shell] pick-backup-save canceled=${canceled} file=${selected ? path.basename(selected) : ''}`,
    );
    return { canceled, path: selected, fileName: selected ? path.basename(selected) : null };
  });

  // T62：备份导入的原生「打开文件」对话框（.zip / .tachibk 是引擎支持的两种格式）。
  ipcMain.handle('shiori:pick-backup-open', async (event) => {
    const sender = BrowserWindow.fromWebContents(event.sender) || win;
    if (!sender) {
      console.log('[shell] pick-backup-open no-window');
      return { canceled: true, path: null, fileName: null };
    }
    const result = await dialog.showOpenDialog(sender, {
      title: '选择要导入的备份文件（.zip / .tachibk）',
      buttonLabel: '选择此备份',
      properties: ['openFile'],
      filters: [
        { name: '备份文件（.zip / .tachibk）', extensions: ['zip', 'tachibk'] },
        { name: '全部文件', extensions: ['*'] },
      ],
    });
    const canceled = Boolean(result.canceled) || !Array.isArray(result.filePaths) || result.filePaths.length === 0;
    const selected = canceled ? null : result.filePaths[0];
    if (selected) approveBackupPath(selected);
    console.log(
      `[shell] pick-backup-open canceled=${canceled} file=${selected ? path.basename(selected) : ''}`,
    );
    return { canceled, path: selected, fileName: selected ? path.basename(selected) : null };
  });

  // T62：读备份文件算导入前预览（只读；路径必须是对话框返回过的）。
  ipcMain.handle('shiori:inspect-backup', (_event, rawPath) => inspectBackupFile(rawPath));

  // T62：外壳缓存读数（引擎缓存目录来自引擎快照的 dataDir，外壳 HTTP 缓存由主进程实测）。
  ipcMain.handle('shiori:cache-info', () => cacheInfo());

  // T62：清理缓存。没有路径参数：目标由主进程自己解析（<dataDir>/cache + userData/Cache），
  // renderer 不能指定要删的目录。返回清理前后两侧的实测字节与失败清单。
  ipcMain.handle('shiori:clear-cache', () => clearCaches());
}

// ---------------------------------------------------------------------------
// 启动
// ---------------------------------------------------------------------------
function onReady() {
  console.log(
    `[shell] ready electron=${process.versions.electron} chromium=${process.versions.chrome} node=${process.versions.node}`,
  );
  app.setAppUserModelId(APP_ID);
  nativeTheme.themeSource = 'dark';

  // 权限一律拒绝：这个外壳不需要摄像头 / 麦克风 / 通知
  session.defaultSession.setPermissionRequestHandler((_contents, permission, callback) => {
    console.log(`[shell] permission-denied ${permission}`);
    callback(false);
  });
  session.defaultSession.setPermissionCheckHandler(() => false);

  // 兜底：任何未来出现的 webContents 都不允许开新窗口
  app.on('web-contents-created', (_event, contents) => {
    contents.setWindowOpenHandler(({ url }) => {
      console.log(`[shell] web-contents window-open-intercepted ${url}`);
      if (/^https?:\/\//i.test(url)) void openExternal(url);
      return { action: 'deny' };
    });
  });

  registerIpc();
  buildApplicationMenu();
  createWindow();
  if (win && !win.isDestroyed()) {
    setupEngineHttpLogging();
    startEngine();
  }

  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) {
      createWindow();
      // 引擎还在跑的话，新窗口直接进应用（否则会停在 splash）。
      if (engineSnapshot && win && !win.isDestroyed()) loadEngineApp(engineSnapshot);
    }
  });
}

app.on('before-quit', (event) => {
  if (saveTimer) {
    clearTimeout(saveTimer);
    saveTimer = null;
    saveWindowState('before-quit');
  }
  if (appQuitting) return;
  if (engine && engine.child) {
    // 先 stdin EOF（引擎 run() 返回 → close()），3s 超时才强杀；避免留下孤儿 java。
    event.preventDefault();
    appQuitting = true;
    console.log('[shell] before-quit: 停止引擎（stdin EOF → 等待退出）');
    void engine.stop().finally(() => {
      console.log('[shell] before-quit: 引擎已停止，退出应用');
      app.quit();
    });
  }
});

app.on('will-quit', () => {
  if (engine && engine.child) {
    console.log('[shell] will-quit: 兜底强杀残留引擎进程');
    try {
      engine.child.kill();
    } catch {
      /* ignore */
    }
  }
});

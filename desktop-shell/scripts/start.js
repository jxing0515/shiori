'use strict';

/**
 * `npm start` 的启动器。
 *
 * 为什么需要它：
 *  1. 从 Electron 宿主进程（DSH 的 Web GUI 也是 Electron）派生出来的进程会继承
 *     ELECTRON_RUN_AS_NODE=1。此时 electron.exe 会退化成普通 Node，主进程报
 *     "Cannot read properties of undefined (reading 'requestSingleInstanceLock')"。
 *     这里在 spawn 子进程前删掉这个变量，让 `npm start` 在任何宿主下都能开出真实窗口。
 *  2. 阶段 2-B 起主进程要 spawn JVM 引擎。dev 模式下引擎的可执行产物是 Gradle
 *     `:engine-server:installDist` 的 runtime classpath（lib/*.jar）；缺失时这里先用
 *     仓库自带的 wrapper 离线构建，再启动 Electron，避免窗口只弹「引擎分发目录不存在」。
 *
 * 其余参数原样透传：npm start -- --version 之类仍然有效。
 */

const fs = require('node:fs');
const path = require('node:path');
const { spawn } = require('node:child_process');
const { ensureHostDist, ensureInstallDist } = require('../engine');

let electronPath;
try {
  // 在普通 Node 进程里，electron 包的 index.js 导出的是 electron.exe 的绝对路径
  electronPath = require('electron');
} catch (error) {
  console.error('[start] 找不到 Electron 运行时。先在 desktop-shell/ 目录执行：');
  console.error('  npm install');
  console.error(`[start] 原始错误：${error.message}`);
  process.exit(1);
}

if (typeof electronPath !== 'string') {
  console.error('[start] electron 模块没有返回可执行文件路径，无法启动。');
  process.exit(1);
}

const projectRoot = path.join(__dirname, '..');
const frontendEntry = path.join(projectRoot, '..', 'frontend', 'dist', 'index.html');

async function main() {
  if (!fs.existsSync(frontendEntry)) {
    console.error(`[start] 前端未构建：找不到 ${frontendEntry}`);
    console.error('  先执行：cd ..\\frontend && npm install && npm run build');
    process.exit(1);
  }

  if (process.env.SHIORI_SKIP_ENGINE_BUILD === '1') {
    // 验收「引擎启动失败 → 窗口可读错误」时用：跳过构建，让主进程自己拿到坏配置。
    console.log('[start] SHIORI_SKIP_ENGINE_BUILD=1：跳过引擎分发检查，交给主进程报错');
  } else {
    const engine = await ensureInstallDist({ shellDir: projectRoot });
    if (!engine.ok) {
      console.error('[start] 引擎准备失败，无法启动：');
      console.error(engine.message);
      process.exit(1);
    }

    // T52：默认宿主是 native，需要 host-dist 运行时（:source-host-native:hostDist）。
    // 与引擎分发同一取舍：缺产物时这里离线补齐；显式 SHIORI_HOST_DIST 只校验不构建。
    // fixture 场景（离线检索/截图）不需要宿主运行时，跳过以免白等一次 Gradle。
    const rawHost = (process.env.SHIORI_ENGINE_HOST || 'native').trim().toLowerCase();
    const wantsNative = rawHost === '' || rawHost === 'native' || rawHost === 'real';
    if (wantsNative) {
      const host = await ensureHostDist({ shellDir: projectRoot });
      if (!host.ok) {
        console.error('[start] 扩展宿主运行时准备失败，无法启动：');
        console.error(host.message);
        process.exit(1);
      }
    }
  }

  const env = { ...process.env };
  delete env.ELECTRON_RUN_AS_NODE;

  const args = ['.', ...process.argv.slice(2)];
  const child = spawn(electronPath, args, {
    cwd: projectRoot,
    env,
    stdio: 'inherit',
    windowsHide: false,
  });

  child.on('error', (error) => {
    console.error(`[start] 启动 Electron 失败：${error.message}`);
    process.exit(1);
  });

  child.on('exit', (code, signal) => {
    if (signal) {
      console.log(`[start] Electron 被信号终止：${signal}`);
      process.exit(0);
      return;
    }
    process.exit(code ?? 0);
  });

  for (const signal of ['SIGINT', 'SIGTERM']) {
    process.on(signal, () => {
      if (!child.killed) child.kill(signal);
    });
  }
}

void main();


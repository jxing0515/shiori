'use strict';

/**
 * 把 `--host-fixture` 的三部示例漫画写进引擎自己的书架库（SQLite），供书架页联调/截图。
 *
 * 为什么不是「前端 mock」：这里没有经过 renderer，也没有任何前端数据文件。脚本拉起真实的
 * EngineServerMain 进程、读 stdout 握手拿 port/token、用 `POST /api/library` 入库——和
 * 未来「浏览页 → 加入书架」走的是同一个端点；入库后数据留在 `<userData>/engine-data`，
 * Electron 启动时 `GET /api/library` 读到的是引擎持久化后的真实行。
 *
 * 用法（在 desktop-shell/ 下）：
 *   node scripts/seed-fixture.js
 *   $env:SHIORI_ENGINE_DATA_DIR='E:\TEMP\shiori-empty'; node scripts/seed-fixture.js   # 隔离目录
 */

const fs = require('node:fs');
const path = require('node:path');
const { EngineProcess } = require('../engine');

const SHELL_DIR = path.join(__dirname, '..');
const USER_DATA_DIR = path.join(SHELL_DIR, '.userdata');

// T52：引擎的默认宿主已改成 native（真实扩展宿主）。这个脚本写的是夹具书架
// （`fixture://…`），必须显式用 fixture，否则会去启动宿主子 JVM 且根本找不到这些 URL。
process.env.SHIORI_ENGINE_HOST = 'fixture';

const FIXTURE_TARGETS = ['fixture://manga/1', 'fixture://manga/2', 'fixture://manga/3'];

async function main() {
  const engine = new EngineProcess({
    shellDir: SHELL_DIR,
    userDataDir: USER_DATA_DIR,
    onState: () => {},
    onLog: (scope, line) => {
      if (scope === 'engine') console.log(`[seed] ${line}`);
    },
  });

  const started = await engine.start();
  if (started.status !== 'ready') {
    console.error(`[seed] 引擎启动失败：${started.error ? started.error.message : started.status}`);
    for (const line of (started.error && started.error.stderrTail) || []) console.error(`  ${line}`);
    process.exit(1);
  }

  const baseUrl = started.baseUrl;
  const headers = {
    Authorization: `Bearer ${started.token}`,
    'Content-Type': 'application/json',
  };
  console.log(`[seed] 引擎就绪 ${baseUrl} dataDir=${started.dataDir}`);

  const before = await requestJson(`${baseUrl}/api/library`, { headers });
  console.log(`[seed] 入库前：total=${before.total} unreadTotal=${before.unreadTotal}`);

  for (const url of FIXTURE_TARGETS) {
    const response = await fetch(`${baseUrl}/api/library`, {
      method: 'POST',
      headers,
      body: JSON.stringify({ sourceId: '1', url }),
    });
    const body = await response.json().catch(() => null);
    if (!response.ok) {
      console.error(`[seed] 加入书架失败 ${url}：HTTP ${response.status} ${body && body.message}`);
      await engine.stop();
      process.exit(1);
    }
    console.log(
      `[seed] ${body.alreadyInLibrary ? '已在书架' : '已加入'}：${body.entry.title} ` +
        `unread=${body.entry.unreadCount} key=${body.entry.key}`,
    );
  }

  const after = await requestJson(`${baseUrl}/api/library`, { headers });
  console.log(`[seed] 入库后：total=${after.total} unreadTotal=${after.unreadTotal}`);
  for (const entry of after.entries) {
    console.log(`[seed]   - ${entry.title} | ${entry.status} | 章节 ${entry.chapterCount} | 未读 ${entry.unreadCount} | ${entry.coverPath}`);
  }

  const stopped = await engine.stop();
  console.log(`[seed] 引擎已退出（graceful=${stopped}）`);
  console.log(`[seed] DONE dataDir=${started.dataDir}`);
}

async function requestJson(url, init) {
  const response = await fetch(url, init);
  const body = await response.json().catch(() => null);
  if (!response.ok) {
    throw new Error(`HTTP ${response.status} ${body && body.message ? body.message : ''}`);
  }
  return body;
}

// 保证 .userdata 存在（EngineProcess 会自己建 engine-data，但 userData 根目录可能还没有）
fs.mkdirSync(USER_DATA_DIR, { recursive: true });

main().catch((error) => {
  console.error(`[seed] 失败：${error.message}`);
  process.exit(1);
});

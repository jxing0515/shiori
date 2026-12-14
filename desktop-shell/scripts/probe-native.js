'use strict';

/**
 * T52 证据脚本：不经过窗口，直接用 Electron 同一套 `engine.js` 拉起**真实引擎 + 真实扩展宿主**
 * （native 模式），验证源清单并落一份 JSON 报告。
 *
 * 为什么不点窗口：窗口截图负责证明「用户能看见」，这个脚本负责证明「引擎侧数字可复算」——
 * 源数、扩展加载失败数、Komga 详情/配置界面/未配置时的浏览失败都来自真实 HTTP 端点，
 * 不依赖 DOM 文本。
 *
 * 用法（在 desktop-shell/ 下）：
 *   node scripts/probe-native.js                     # 默认 native
 *   $env:SHIORI_HOST_DIST='...' ; node scripts/probe-native.js
 *
 * 退出码：0 = 全部断言通过；1 = 有断言失败（详细原因打印 + 写报告）。
 */

const fs = require('node:fs');
const path = require('node:path');
const { EngineProcess, resolveEngineConfig } = require('../engine');

const SHELL_DIR = path.join(__dirname, '..');
const USER_DATA_DIR = path.join(SHELL_DIR, '.userdata');
const EVIDENCE_DIR = path.join(SHELL_DIR, 'evidence', 't52');
const REPORT_PATH = path.join(EVIDENCE_DIR, 'native-probe.json');
const KOMGA_SOURCE_NAME = 'Komga';
const EXPECTED_SOURCE_COUNT = 36;

const engineLines = [];

function log(line) {
  console.log(line);
}

function fail(message, report) {
  console.error(`[probe] 失败：${message}`);
  if (report) writeReport({ ...report, ok: false, error: message });
  process.exit(1);
}

function writeReport(report) {
  try {
    fs.mkdirSync(EVIDENCE_DIR, { recursive: true });
    fs.writeFileSync(REPORT_PATH, `${JSON.stringify(report, null, 2)}\n`);
    log(`[probe] 报告已写入 ${REPORT_PATH}`);
  } catch (error) {
    console.error(`[probe] 写报告失败：${error.message}`);
  }
}

/** 一次 JSON 请求；4xx/5xx 也返回 body，调用方自己判断（浏览失败是证据的一部分）。 */
async function request(baseUrl, token, apiPath) {
  const response = await fetch(`${baseUrl}${apiPath}`, {
    headers: { Authorization: `Bearer ${token}` },
    cache: 'no-store',
  });
  const text = await response.text();
  let body = null;
  try {
    body = text ? JSON.parse(text) : null;
  } catch {
    body = { raw: text.slice(0, 500) };
  }
  return { status: response.status, body };
}

/** 从引擎 stderr 里取「源清单」审计行（只在第一次 /api/sources 时写一次）。
 *  用 ASCII 的 `sources=… failures=… duplicates=…` 匹配，避免受控制台编码影响。 */
function sourceInventoryLine() {
  return (
    engineLines.find(
      (line) => line.includes('sources=') && line.includes('failures=') && line.includes('duplicates='),
    ) || null
  );
}

function parseInventory(line) {
  if (!line) return null;
  const match = /sources=(\d+) failures=(\d+) duplicates=(\d+) filterFailures=(\d+)/.exec(line);
  if (!match) return null;
  return {
    sources: Number(match[1]),
    failures: Number(match[2]),
    duplicates: Number(match[3]),
    filterFailures: Number(match[4]),
    raw: line,
  };
}

async function main() {
  const config = resolveEngineConfig({ shellDir: SHELL_DIR, userDataDir: USER_DATA_DIR });
  log(`[probe] hostMode=${config.hostMode} hostDist=${config.hostDist || '(fixture 不需要)'} source=${config.hostDistSource || '-'}`);
  if (config.problems.length > 0) {
    fail(`引擎配置有问题（${config.problems.length} 条）：\n${config.problems.join('\n')}`, {
      hostMode: config.hostMode,
      problems: config.problems,
    });
  }

  const engine = new EngineProcess({
    shellDir: SHELL_DIR,
    userDataDir: USER_DATA_DIR,
    onState: () => {},
    onLog: (scope, line) => {
      if (scope === 'engine' || scope === 'engine-stderr') engineLines.push(line);
      log(`[engine:${scope}] ${line}`);
    },
  });

  const report = {
    startedAt: new Date().toISOString(),
    hostMode: config.hostMode,
    hostDist: config.hostDist,
    dataDir: config.dataDir,
    expectedSourceCount: EXPECTED_SOURCE_COUNT,
  };

  let started;
  try {
    started = await engine.start();
  } catch (error) {
    fail(`引擎启动异常：${error.message}`, report);
  }
  if (started.status !== 'ready') {
    const detail = started.error ? started.error.message : started.status;
    fail(`引擎未就绪：${detail}`, report);
  }
  log(`[probe] 引擎握手 port=${started.port} pid=${started.pid} version=${started.version}`);
  report.engine = {
    status: started.status,
    port: started.port,
    pid: started.pid,
    version: started.version,
    apiVersion: started.apiVersion,
  };

  const issues = [];
  try {
    const health = await request(started.baseUrl, started.token, '/health');
    report.health = health;
    if (health.status !== 200) issues.push(`/health 返回 ${health.status}`);

    const sourcesResponse = await request(started.baseUrl, started.token, '/api/sources');
    report.sourcesStatus = sourcesResponse.status;
    const sources = (sourcesResponse.body && sourcesResponse.body.sources) || [];
    report.sourceCount = sources.length;
    report.sourceNames = sources.map((source) => source.name);
    report.sourceExtensions = [...new Set(sources.map((source) => source.extension))].sort();
    log(`[probe] GET /api/sources ${sourcesResponse.status} count=${sources.length}`);
    log(`[probe] 扩展=${report.sourceExtensions.length} 个：${report.sourceExtensions.join(' | ')}`);
    if (sourcesResponse.status !== 200) issues.push(`/api/sources 返回 ${sourcesResponse.status}`);
    if (sources.length !== EXPECTED_SOURCE_COUNT) {
      issues.push(`源数 ${sources.length} ≠ 期望 ${EXPECTED_SOURCE_COUNT}`);
    }

    const inventory = parseInventory(sourceInventoryLine());
    report.inventory = inventory;
    if (!inventory) {
      issues.push('引擎日志里没有「源清单」审计行');
    } else {
      log(`[probe] 引擎源清单：${inventory.raw}`);
      if (inventory.failures !== 0) issues.push(`扩展加载失败数 ${inventory.failures} ≠ 0`);
      if (inventory.sources !== sources.length) {
        issues.push(`日志源数 ${inventory.sources} ≠ /api/sources ${sources.length}`);
      }
    }

    const komga = sources.find((source) => source.name === KOMGA_SOURCE_NAME);
    report.komga = { found: Boolean(komga), id: komga ? komga.id : null };
    if (!komga) {
      issues.push(`源列表里没有 ${KOMGA_SOURCE_NAME}`);
    } else {
      log(`[probe] Komga id=${komga.id}`);

      const detail = await request(started.baseUrl, started.token, `/api/sources/${komga.id}`);
      report.komga.detail = detail;
      log(`[probe] Komga 详情 ${detail.status} displayName=${detail.body && detail.body.displayName} ` +
        `extension=${detail.body && detail.body.extensionName} v=${detail.body && detail.body.extensionVersion} ` +
        `configurable=${detail.body && detail.body.isConfigurable}`);
      if (detail.status !== 200) issues.push(`Komga 详情返回 ${detail.status}`);

      const preferences = await request(started.baseUrl, started.token, `/api/sources/${komga.id}/preferences`);
      const prefBody = preferences.body || {};
      report.komga.preferences = {
        status: preferences.status,
        supported: prefBody.supported ?? null,
        rows: Array.isArray(prefBody.preferences) ? prefBody.preferences.length : 0,
        readOnlyReason: prefBody.readOnlyReason ?? null,
        titles: Array.isArray(prefBody.preferences)
          ? prefBody.preferences.map((row) => row.title).filter(Boolean)
          : [],
      };
      log(`[probe] Komga 配置界面 ${preferences.status} supported=${report.komga.preferences.supported} ` +
        `rows=${report.komga.preferences.rows} titles=${report.komga.preferences.titles.join(' | ')}`);
      if (preferences.status !== 200) issues.push(`Komga preferences 返回 ${preferences.status}`);

      const filters = await request(started.baseUrl, started.token, `/api/sources/${komga.id}/filters`);
      const filterBody = filters.body || {};
      const filterRows = Array.isArray(filterBody.filters) ? filterBody.filters : [];
      report.komga.filters = {
        status: filters.status,
        count: filterRows.length,
        types: filterRows.map((row) => `${row.type}:${row.name}`),
        unsupportedReason: filterBody.unsupportedReason ?? null,
      };
      log(`[probe] Komga 筛选器 ${filters.status} count=${filterRows.length} ` +
        `rows=${report.komga.filters.types.join(' | ')}`);
      if (filters.status !== 200) issues.push(`Komga filters 返回 ${filters.status}`);

      const browse = await request(started.baseUrl, started.token, `/api/sources/${komga.id}/browse?page=1`);
      const browseBody = browse.body || {};
      report.komga.browse = {
        status: browse.status,
        code: browseBody.code ?? null,
        message: browseBody.message ?? null,
        mangas: Array.isArray(browseBody.mangas) ? browseBody.mangas.length : null,
      };
      log(`[probe] Komga 浏览（未配置服务器时预期失败）${browse.status} ` +
        `code=${browseBody.code || '-'} message=${String(browseBody.message || '').slice(0, 300)}`);
      // 未配置服务器导致的 502 是“服务器未配置”而不是“扩展加载失败”：仅记录，不判失败。
      if (browse.status === 200) {
        issues.push('Komga 浏览成功，但本机预期未配置服务器（请人工确认报告内容）');
      }
    }
  } catch (error) {
    issues.push(`HTTP 探测异常：${error.message}`);
  } finally {
    await engine.stop();
  }

  report.ok = issues.length === 0;
  report.issues = issues;
  report.finishedAt = new Date().toISOString();
  writeReport(report);

  if (issues.length > 0) {
    console.error(`[probe] 断言失败 ${issues.length} 条：`);
    for (const issue of issues) console.error(`  - ${issue}`);
    process.exit(1);
  }
  log('[probe] PASS：真实宿主源清单、Komga 选中/配置界面/未配置浏览失败均已记录');
}

void main();

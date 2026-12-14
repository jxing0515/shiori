'use strict';

/**
 * JVM 引擎子进程管理器（阶段 2-B）。
 *
 * 契约来自 docs/tasks/T44-engine-server.md §4：
 *  - 启动命令：`java -cp "<installDist>/lib/*" app.shiori.engine.server.EngineServerMain --port 0 --token <随机> --data-dir <...>`
 *    其中 `lib/*` 就是 Gradle `:engine-server:installDist` 产出的 runtime classpath（42 个 jar）；
 *  - 启动成功后 stdout **恰好一行** JSON 握手，本模块把它解析成 { port, baseUrl, token, apiVersion, version, pid }；
 *  - stderr 是日志：保留最后一段环形缓冲，启动失败时给窗口显示可读原因；
 *  - stdin 必须保持打开：父进程退出 → EOF → 引擎自己优雅关闭。
 *
 * 这里只做进程与握手，不引入 electron：同一份模块既被 main.js 用，也被 scripts/start.js、
 * scripts/seed-fixture.js（普通 Node）用。
 */

const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const readline = require('node:readline');
const { spawn } = require('node:child_process');

const MAIN_CLASS = 'app.shiori.engine.server.EngineServerMain';
const HANDSHAKE_TYPE = 'shiori-engine-ready';
const GRADLE_MAIN = 'org.gradle.wrapper.GradleWrapperMain';
const GRADLE_TASK = ':engine-server:installDist';
const HOST_DIST_TASK = ':source-host-native:hostDist';
const DEFAULT_STDERR_TAIL = 60;
const DEFAULT_HANDSHAKE_TIMEOUT_MS = 30_000;

const isWindows = process.platform === 'win32';
const JAVA_BIN = isWindows ? 'java.exe' : 'java';

// ---------------------------------------------------------------------------
// 路径 / Java 解析
// ---------------------------------------------------------------------------

/** desktop-shell/ 的上一级就是仓库根（gradlew 所在目录）。 */
function repoRootFromShell(shellDir) {
  return path.resolve(shellDir, '..');
}

function engineLibDir(repoRoot, portableRoot = null) {
  // Packaged (T64): the jars are shipped at <pkg>/engine/lib; an env override must not move
  // them outside the package (that would defeat the extract-and-run contract).
  if (portableRoot) return path.join(portableRoot, 'engine', 'lib');
  const override = process.env.SHIORI_ENGINE_LIB_DIR;
  if (override && override.trim()) return path.resolve(override.trim());
  return path.join(repoRoot, 'engine-server', 'build', 'install', 'shiori-engine', 'lib');
}

function listJars(libDir) {
  try {
    return fs
      .readdirSync(libDir)
      .filter((name) => name.endsWith('.jar'))
      .sort();
  } catch {
    return [];
  }
}

function isFile(candidate) {
  try {
    return fs.statSync(candidate).isFile();
  } catch {
    return false;
  }
}

/** PATH 里找 `java`（不执行它，只解析路径）。 */
function findOnPath() {
  const raw = process.env.PATH || '';
  const exts = isWindows ? (process.env.PATHEXT || '.EXE;.CMD;.BAT').split(';') : [''];
  for (const entry of raw.split(path.delimiter)) {
    if (!entry) continue;
    for (const ext of exts) {
      const candidate = path.join(entry, `java${ext.toLowerCase()}`);
      if (isFile(candidate)) return candidate;
      if (ext) {
        const upper = path.join(entry, `java${ext.toUpperCase()}`);
        if (isFile(upper)) return upper;
      }
    }
  }
  return null;
}

/**
 * 常见 JDK 安装根目录下的一层子目录（jdk21 / jdk-21.0.6 / …）。
 * 只是 dev 兜底：优先 JAVA_HOME / SHIORI_JAVA / PATH；找不到时给出可读错误而不是静默白屏。
 */
const JDK_SCAN_ROOTS = [
  'C:/Program Files/Java',
  'C:/Program Files/Eclipse Adoptium',
  'C:/Program Files/Microsoft',
  'C:/Program Files/Amazon Corretto',
  'D:/Program/JAVA',
];

function scanInstalledJdks() {
  const found = [];
  for (const root of JDK_SCAN_ROOTS) {
    let entries;
    try {
      entries = fs.readdirSync(root, { withFileTypes: true });
    } catch {
      continue;
    }
    for (const entry of entries) {
      if (!entry.isDirectory()) continue;
      const candidate = path.join(root, entry.name, 'bin', JAVA_BIN);
      if (isFile(candidate)) found.push({ java: candidate, source: `scan:${root}` });
    }
  }
  return found;
}

/**
 * 解析 java 可执行文件。返回 { java, source, problems }；找不到时 java=null。
 *
 * 顺序（T64）：包内 JRE（`<pkg>/runtime/bin/java.exe`）→ SHIORI_JAVA → JAVA_HOME → PATH →
 * 已知安装目录。`source` 会原样写进启动日志（`spawn java=… (portable-runtime)`），
 * 所以「用了哪一个」永远能在 data/logs/shell.log 里读到；包内 JRE 缺失时回退并显式记日志。
 */
function resolveJava({ preferGradleJdk = false, portableRoot = null } = {}) {
  const tried = [];
  if (portableRoot) {
    const bundled = path.join(portableRoot, 'runtime', 'bin', JAVA_BIN);
    if (isFile(bundled)) return { java: bundled, source: 'portable-runtime', problems: [] };
    tried.push(`portable-runtime=${bundled}（不存在）`);
  }

  const explicit = process.env.SHIORI_JAVA;
  if (explicit && explicit.trim()) {
    const candidate = path.resolve(explicit.trim());
    if (isFile(candidate)) return { java: candidate, source: 'SHIORI_JAVA', problems: [] };
    tried.push(`SHIORI_JAVA=${explicit}`);
  }

  const javaHome = process.env.JAVA_HOME;
  const javaHomeCandidate = javaHome && javaHome.trim()
    ? path.join(path.resolve(javaHome.trim()), 'bin', JAVA_BIN)
    : null;

  // Gradle 的 jvmToolchain(21)：优先挑本机 JDK 21，避免 JAVA_HOME 指向 25 时找不到 21。
  const scanned = scanInstalledJdks();
  if (preferGradleJdk) {
    const jdk21 = scanned.find((item) => /(^|[^0-9])21([^0-9]|$)/.test(item.java));
    if (jdk21) return { java: jdk21.java, source: jdk21.source, problems: [] };
  }

  if (javaHomeCandidate && isFile(javaHomeCandidate)) {
    return { java: javaHomeCandidate, source: 'JAVA_HOME', problems: [] };
  }
  if (javaHome && javaHome.trim()) tried.push(`JAVA_HOME=${javaHome}`);

  const fromPath = findOnPath();
  if (fromPath) return { java: fromPath, source: 'PATH', problems: [] };

  if (scanned.length > 0) return { java: scanned[0].java, source: scanned[0].source, problems: [] };

  return {
    java: null,
    source: null,
    problems: [
      '找不到 Java 运行时。请设置 JAVA_HOME 或 SHIORI_JAVA 指向 JDK 21+，并确认 <JDK>/bin/java.exe 存在。',
      tried.length > 0 ? `已尝试：${tried.join('；')}；PATH；${JDK_SCAN_ROOTS.join('；')}` : `PATH；${JDK_SCAN_ROOTS.join('；')}`,
    ],
  };
}

/** 给用户看的 Gradle 构建命令（禁用 .bat，直接跑 wrapper jar）。 */
function engineBuildCommand() {
  return [
    'java -classpath "gradle/wrapper/gradle-wrapper.jar" ' +
      `${GRADLE_MAIN} ${GRADLE_TASK} --offline --console=plain`,
  ].join('');
}

/** 离线生成扩展宿主运行时（host-dist）的命令；与 engineBuildCommand 同一形状。 */
function hostDistBuildCommand() {
  return [
    'java -classpath "gradle/wrapper/gradle-wrapper.jar" ' +
      `${GRADLE_MAIN} ${HOST_DIST_TASK} --offline --console=plain`,
  ].join('');
}

function gradleWrapperJar(repoRoot) {
  return path.join(repoRoot, 'gradle', 'wrapper', 'gradle-wrapper.jar');
}

/**
 * 扩展宿主运行时目录（T52）。
 *
 * 顺序与引擎侧的 HostRuntime 一致：`SHIORI_HOST_DIST` 优先，其次仓库开发默认
 * `source-host-native/build/host-dist`（`:source-host-native:hostDist` 的产物）。
 * 引擎进程最终通过 `-Dshiori.hostDist=<dir>` 拿到这个路径，所以两边不会各自猜。
 */
function hostDistDir(repoRoot, portableRoot = null) {
  // Packaged (T64): <pkg>/host is the shipped host runtime; never fall through to a dev path
  // or to a host-dist that happens to sit next to the source checkout.
  if (portableRoot) return { dir: path.join(portableRoot, 'host'), source: 'portable' };
  const override = (process.env.SHIORI_HOST_DIST || '').trim();
  if (override) return { dir: path.resolve(override), source: 'SHIORI_HOST_DIST' };
  return { dir: path.join(repoRoot, 'source-host-native', 'build', 'host-dist'), source: 'repo-default' };
}

/** host-dist 是否完整：只看 `classpath.txt`（与引擎侧校验同一条件）。 */
function isHostDistReady(dir) {
  return isFile(path.join(dir, 'classpath.txt'));
}

/**
 * 解析宿主模式（T52）。
 *
 *  - `native`（默认）：真实 `RemoteSourceHost` 子 JVM，显示已安装扩展的真实源；
 *  - `fixture`：内置离线夹具（测试/演示，不启动子 JVM、不联网）；
 *  - `real`：T46 时期的写法，等价于 native（保留兼容，文档已标注新旧关系）。
 */
function resolveHostMode() {
  const raw = (process.env.SHIORI_ENGINE_HOST || 'native').trim().toLowerCase();
  if (raw === '' || raw === 'native' || raw === 'real') return { mode: 'native', problems: [] };
  if (raw === 'fixture') return { mode: 'fixture', problems: [] };
  return {
    mode: null,
    problems: [`SHIORI_ENGINE_HOST 只接受 native / fixture（real 为兼容别名），收到：${process.env.SHIORI_ENGINE_HOST}`],
  };
}

/**
 * 解析一次启动所需的全部输入。不抛异常：所有问题都进 problems，窗口/脚本据此给可读错误。
 *
 * @param {{ shellDir: string, userDataDir: string, portableRoot?: string|null }} options
 */
function resolveEngineConfig({ shellDir, userDataDir, portableRoot = null }) {
  const repoRoot = repoRootFromShell(shellDir);
  const problems = [];

  const java = resolveJava({ portableRoot });
  problems.push(...java.problems);

  const libDir = engineLibDir(repoRoot, portableRoot);
  const jars = listJars(libDir);
  if (jars.length === 0) {
    problems.push(
      portableRoot
        ? `便携包不完整：${libDir} 里没有引擎 jar。请重新解压 Shiori-<version>-win-x64.zip。`
        : `引擎分发目录不存在或没有 jar：${libDir}\n` +
          `先在仓库根执行（禁用 .bat）：\n  ${engineBuildCommand()}`,
    );
  }

  const hostMode = resolveHostMode();
  problems.push(...hostMode.problems);

  // T52: native 模式必须能找到扩展宿主运行时。找不到时把「生成命令」写进 problems，
  // 由窗口显示可读错误；绝不静默退回 fixture（那会显示 1 个假源而不是 36 个真实源）。
  let hostDist = null;
  let hostDistSource = null;
  if (hostMode.mode === 'native') {
    const resolved = hostDistDir(repoRoot, portableRoot);
    hostDist = resolved.dir;
    hostDistSource = resolved.source;
    if (!isHostDistReady(hostDist)) {
      problems.push(
        portableRoot
          ? `便携包不完整：扩展宿主 ${hostDist} 缺少 classpath.txt。请重新解压便携包。`
          : `扩展宿主运行时（host-dist）不存在或不完整：${hostDist}\n` +
            `缺少 classpath.txt。先离线生成（禁用 .bat）：\n  ${hostDistBuildCommand()}\n` +
            `或把 SHIORI_HOST_DIST 指向已有的 host-dist 目录；引擎不会退回离线夹具。`,
      );
    }
  }

  // T64: packaged mode owns <pkg>/data (not %APPDATA%); the path is forced so an inherited
  // SHIORI_ENGINE_DATA_DIR cannot silently point a portable copy at someone else's library.
  const dataDir = portableRoot
    ? path.join(portableRoot, 'data')
    : path.resolve(
        (process.env.SHIORI_ENGINE_DATA_DIR || '').trim() || path.join(userDataDir, 'engine-data'),
      );
  try {
    fs.mkdirSync(dataDir, { recursive: true });
  } catch (error) {
    problems.push(`无法创建引擎数据目录 ${dataDir}：${error.message}`);
  }

  return {
    repoRoot,
    shellDir,
    portableRoot,
    libDir,
    jars,
    // Windows 上 Java 的 classpath 通配符是 `<dir>/*`（反斜杠或正斜杠都可以）。
    classpath: path.join(libDir, '*'),
    java: java.java,
    javaSource: java.source,
    dataDir,
    extensionsDir: portableRoot ? path.join(portableRoot, 'data', 'extensions') : null,
    hostMode: hostMode.mode,
    hostDist,
    hostDistSource,
    problems,
    buildCommand: engineBuildCommand(),
    hostDistBuildCommand: hostDistBuildCommand(),
  };
}

// ---------------------------------------------------------------------------
// 取 stderr 关键行：启动失败时给窗口看最后几行，而不是空白的 "exit 1"
// ---------------------------------------------------------------------------
function summarizeStderr(lines, limit = 12) {
  if (!lines || lines.length === 0) return [];
  return lines.slice(-limit);
}

// ---------------------------------------------------------------------------
// EngineProcess
// ---------------------------------------------------------------------------

class EngineProcess {
  /**
   * @param {{
   *   shellDir: string,
   *   userDataDir: string,
   *   portableRoot?: string|null,
   *   onState?: (snapshot: object) => void,
   *   onLog?: (scope: string, line: string) => void,
   *   handshakeTimeoutMs?: number,
   *   stderrTailSize?: number,
   * }} options
   */
  constructor(options) {
    this.shellDir = options.shellDir;
    this.userDataDir = options.userDataDir;
    /** T64: packaged root (contains runtime/, engine/lib, host/, data/); null in dev. */
    this.portableRoot = options.portableRoot || null;
    this.onState = typeof options.onState === 'function' ? options.onState : () => {};
    this.onLog = typeof options.onLog === 'function' ? options.onLog : () => {};
    this.handshakeTimeoutMs = options.handshakeTimeoutMs || envInt('SHIORI_ENGINE_HANDSHAKE_TIMEOUT_MS', DEFAULT_HANDSHAKE_TIMEOUT_MS);
    this.stderrTailSize = options.stderrTailSize || DEFAULT_STDERR_TAIL;

    this.child = null;
    this.handshake = null;
    this.error = null;
    this.state = 'idle';
    this.stopping = false;
    this.config = null;
    this.stderrLines = [];
    this._startPromise = null;
    this._stopPromise = null;
  }

  /** 渲染进程能拿到的全部信息；token 只在 ready 时出现，崩溃后立即清掉。 */
  snapshot() {
    const handshake = this.handshake;
    return {
      status: this.state,
      port: handshake ? handshake.port : null,
      baseUrl: handshake ? handshake.baseUrl : null,
      token: this.state === 'ready' && handshake ? handshake.token : null,
      apiVersion: handshake ? handshake.apiVersion : null,
      version: handshake ? handshake.version : null,
      pid: handshake ? handshake.pid : null,
      host: this.config ? this.config.hostMode : null,
      hostDist: this.config ? this.config.hostDist : null,
      dataDir: this.config ? this.config.dataDir : null,
      error: this.error,
    };
  }

  emitState() {
    const snapshot = this.snapshot();
    try {
      this.onState(snapshot);
    } catch (error) {
      this.onLog('state-handler', `onState 抛异常：${error.message}`);
    }
  }

  setState(next, error = null) {
    this.state = next;
    this.error = error;
    this.emitState();
  }

  _fail(message, extra = {}) {
    const error = {
      message,
      stderrTail: summarizeStderr(this.stderrLines),
      exitCode: extra.exitCode ?? null,
      signal: extra.signal ?? null,
    };
    this.onLog('engine', `启动失败：${message}`);
    this.setState('failed', error);
    return this.snapshot();
  }

  /**
   * 拉起引擎并等待握手。永远 resolve（失败时 status=failed），不抛异常：
   * 窗口必须能显示错误而不是白屏。
   */
  start() {
    if (this._startPromise) return this._startPromise;
    this._startPromise = this._start().finally(() => {
      this._startPromise = null;
    });
    return this._startPromise;
  }

  async _start() {
    this.stopping = false;
    this.handshake = null;
    this.error = null;
    this.stderrLines = [];

    const config = resolveEngineConfig({
      shellDir: this.shellDir,
      userDataDir: this.userDataDir,
      portableRoot: this.portableRoot,
    });
    this.config = config;
    if (config.problems.length > 0) {
      return this._fail(config.problems.join('\n\n'));
    }

    this.setState('starting');

    const token = crypto.randomBytes(16).toString('hex');
    const args = [
      // JDK 18+ 默认按控制台代码页编码 stderr；显式 UTF-8 才能让中文引擎日志可读
      // （stdout 只有 ASCII 握手行，但 stderr 是排查与证据的主要来源）。
      '-Dfile.encoding=UTF-8',
      '-Dstdout.encoding=UTF-8',
      '-Dstderr.encoding=UTF-8',
      // JDK 21/25 对 sqlite-jdbc 的 native 访问告警：显式放行，stderr 只留真正的引擎日志。
      '--enable-native-access=ALL-UNNAMED',
    ];
    if (config.hostMode === 'native') {
      // 与引擎侧 HostRuntime 的优先级一致：显式 JVM 属性 > 环境变量 > 自动发现。
      // 这里给出的是 Electron 解析过、并已在 resolveEngineConfig 校验过的目录。
      args.push(`-Dshiori.hostDist=${config.hostDist}`);
    }
    if (config.portableRoot) {
      // T64: anchor every DataLocator consumer at the package root and keep the extension
      // directory inside data/ even when it is empty (otherwise the engine would probe the
      // machine-wide %LOCALAPPDATA%\Tachidesk directory and stop being self-contained).
      args.push(
        `-Dshiori.appDir=${config.portableRoot}`,
        '-Dshiori.portable=true',
        `-Dshiori.extensionsDir=${config.extensionsDir}`,
      );
    }
    args.push(
      '-cp',
      config.classpath,
      MAIN_CLASS,
      '--port',
      '0',
      '--token',
      token,
      '--data-dir',
      config.dataDir,
    );
    if (config.hostMode === 'fixture') {
      args.push('--host-fixture');
    } else {
      args.push('--host', 'native');
    }

    if (config.portableRoot && config.javaSource !== 'portable-runtime') {
      // T64 acceptance: when the bundled JRE is missing we may fall back, but the log must say
      // which java was chosen and that it was a fallback (never a silent system-JDK reuse).
      this.onLog(
        'engine',
        `包内 JRE 不可用（${path.join(config.portableRoot, 'runtime', 'bin', JAVA_BIN)}）；` +
          `回退到 ${config.javaSource}: ${config.java}`,
      );
    }
    this.onLog(
      'engine',
      `spawn java=${config.java} (${config.javaSource}) jars=${config.jars.length} ` +
        `host=${config.hostMode}` +
        (config.hostMode === 'native'
          ? ` hostDist=${config.hostDist} (${config.hostDistSource})`
          : '') +
        (config.portableRoot ? ` portableRoot=${config.portableRoot} extensionsDir=${config.extensionsDir}` : '') +
        ` dataDir=${config.dataDir}`,
    );

    let child;
    try {
      child = spawn(config.java, args, {
        cwd: config.portableRoot || config.repoRoot,
        stdio: ['pipe', 'pipe', 'pipe'],
        windowsHide: true,
        env: process.env,
      });
    } catch (error) {
      return this._fail(`无法启动 java：${error.message}`);
    }
    this.child = child;
    this.handshakeToken = token;

    const stdoutLines = [];
    const stdoutRl = readline.createInterface({ input: child.stdout });
    stdoutRl.on('line', (line) => {
      stdoutLines.push(line);
      if (stdoutLines.length > 1) {
        // 协议规定 stdout 只有握手一行；多出来的只记日志，绝不显示给用户。
        this.onLog('engine-stdout', line);
      }
    });

    const stderrRl = readline.createInterface({ input: child.stderr });
    stderrRl.on('line', (rawLine) => {
      const line = rawLine.replace(/\r$/, '');
      this.stderrLines.push(line);
      if (this.stderrLines.length > this.stderrTailSize) this.stderrLines.shift();
      this.onLog('engine-stderr', line);
    });

    return new Promise((resolve) => {
      let settled = false;
      let timer = null;

      const settle = (snapshot) => {
        if (settled) return;
        settled = true;
        if (timer) clearTimeout(timer);
        resolve(snapshot);
      };

      const fail = (message, extra = {}) => settle(this._fail(message, extra));

      timer = setTimeout(() => {
        fail(`引擎在 ${Math.round(this.handshakeTimeoutMs / 1000)} 秒内没有输出握手行（stdout）。`);
        if (child && !child.killed) child.kill();
      }, this.handshakeTimeoutMs);

      child.once('error', (error) => {
        fail(`无法启动 java（${config.java}）：${error.message}`);
      });

      child.once('close', (code, signal) => {
        this.child = null;
        const exited = { exitCode: code, signal };
        if (!settled) {
          fail(`引擎在输出握手行之前退出（code=${code}, signal=${signal}）。`, exited);
          return;
        }
        if (this.stopping) return;
        if (this.state === 'ready') {
          this.handshake = this.handshake ? { ...this.handshake, token: null } : null;
          const detail = `code=${code ?? '—'}${signal ? `, signal=${signal}` : ''}`;
          const message =
            `引擎进程已退出（${detail}）。书架数据不再更新；` +
            '可点「重连引擎」重启子进程并重新握手。';
          this.onLog('engine', message);
          this.setState('crashed', {
            message,
            stderrTail: summarizeStderr(this.stderrLines, 12),
            exitCode: code ?? null,
            signal: signal ?? null,
          });
        }
      });

      // 握手：stdout 第一行。等待期间进程退出由上面的 close 分支覆盖。
      let handled = false;
      stdoutRl.once('line', (line) => {
        if (handled || settled) return;
        handled = true;

        let handshake;
        try {
          handshake = JSON.parse(line);
        } catch {
          fail(`引擎 stdout 第一行不是 JSON：${line.slice(0, 300)}`);
          if (child && !child.killed) child.kill();
          return;
        }
        if (!handshake || handshake.type !== HANDSHAKE_TYPE) {
          fail(`引擎握手 type 不是 ${HANDSHAKE_TYPE}：${line.slice(0, 300)}`);
          if (child && !child.killed) child.kill();
          return;
        }
        if (!Number.isInteger(handshake.port) || handshake.port <= 0 || handshake.port > 65535) {
          fail(`引擎握手端口无效：${String(handshake.port)}`);
          if (child && !child.killed) child.kill();
          return;
        }
        if (typeof handshake.token !== 'string' || handshake.token !== token) {
          fail('引擎回传的 token 与启动时下发的不一致（token 值不记录）。');
          if (child && !child.killed) child.kill();
          return;
        }
        const baseUrl = String(handshake.baseUrl || '');
        if (!/^http:\/\/127\.0\.0\.1:\d+$/.test(baseUrl)) {
          fail(`引擎握手 baseUrl 不是 127.0.0.1：${baseUrl.slice(0, 200)}`);
          if (child && !child.killed) child.kill();
          return;
        }

        this.handshake = {
          type: handshake.type,
          port: handshake.port,
          baseUrl,
          token,
          apiVersion: handshake.apiVersion ?? null,
          version: handshake.version ?? null,
          pid: Number.isInteger(handshake.pid) ? handshake.pid : child.pid,
        };
        this.onLog(
          'engine',
          `握手成功 port=${this.handshake.port} pid=${this.handshake.pid} version=${this.handshake.version}`,
        );
        this.setState('ready');
        settle(this.snapshot());
      });
    });
  }

  /**
   * 重连：先优雅停掉（已经崩溃时是 no-op），再重新 spawn + 握手。
   * 永远 resolve，失败时 snapshot.status === 'failed'。
   */
  async restart() {
    await this.stop();
    return this.start();
  }

  /**
   * 优雅停止：先关 stdin（EOF → 引擎 run() 返回 → close()），超时才强杀。
   * 返回是否在超时前退出。
   */
  async stop({ timeoutMs = 3000 } = {}) {
    if (this._stopPromise) return this._stopPromise;
    this._stopPromise = this._stop(timeoutMs).finally(() => {
      this._stopPromise = null;
    });
    return this._stopPromise;
  }

  async _stop(timeoutMs) {
    const child = this.child;
    if (!child) {
      this.state = 'idle';
      return true;
    }
    this.stopping = true;
    this.state = 'stopping';

    if (child.stdin && !child.stdin.destroyed) {
      try {
        child.stdin.end();
      } catch {
        /* 管道已断：下面直接等退出 */
      }
    }

    const exited = await waitForExit(child, timeoutMs);
    if (!exited) {
      this.onLog('engine', '优雅退出超时，强杀引擎进程');
      try {
        child.kill();
      } catch {
        /* ignore */
      }
      await waitForExit(child, 2000);
    }

    this.child = null;
    this.handshake = null;
    this.stopping = false;
    this.state = 'idle';
    return exited;
  }

  /** 验收用：故意 kill 掉引擎，让 close 分支走 crashed（不设置 stopping）。 */
  killForProbe() {
    if (!this.child) return null;
    const pid = this.child.pid;
    this.onLog('engine', `probe 主动 kill 引擎 pid=${pid}`);
    try {
      this.child.kill();
    } catch (error) {
      this.onLog('engine', `probe kill 失败：${error.message}`);
      return null;
    }
    return pid;
  }
}

function waitForExit(child, timeoutMs) {
  // 注意不能用 child.killed：它只表示「kill 信号已发出」，进程可能还没退出。
  if (!child || child.exitCode !== null) return Promise.resolve(true);
  return new Promise((resolve) => {
    let done = false;
    const finish = (value) => {
      if (done) return;
      done = true;
      clearTimeout(timer);
      child.removeListener('close', onClose);
      resolve(value);
    };
    const onClose = () => finish(true);
    const timer = setTimeout(() => finish(false), timeoutMs);
    child.once('close', onClose);
  });
}

function envInt(name, fallback) {
  const raw = process.env[name];
  const value = Number.parseInt(raw || '', 10);
  return Number.isFinite(value) && value > 0 ? value : fallback;
}

// ---------------------------------------------------------------------------
// Gradle installDist：npm start 与 seed 脚本用它保证 runtime classpath 存在
// ---------------------------------------------------------------------------

/**
 * 确保 `:engine-server:installDist` 产物存在；不存在时用仓库自带 Gradle wrapper 在
 * 离线模式下构建（等价于 T44 §3.2 的命令，不经过任何 .bat）。
 *
 * @returns {Promise<{ok: boolean, message?: string}>}
 */
async function ensureInstallDist({ shellDir, logger = console.log }) {
  const repoRoot = repoRootFromShell(shellDir);
  const libDir = engineLibDir(repoRoot);
  if (listJars(libDir).length > 0) return { ok: true, built: false, libDir };

  // 显式 SHIORI_ENGINE_LIB_DIR 是「用这个目录」的强约定；空目录时不要偷偷构建到默认位置。
  const explicitLib = (process.env.SHIORI_ENGINE_LIB_DIR || '').trim();
  if (explicitLib) {
    return {
      ok: false,
      message:
        `SHIORI_ENGINE_LIB_DIR 指向的目录没有 jar：${libDir}\n` +
        '显式覆盖时不会自动构建；请指向 installDist/lib 或清掉该变量。',
    };
  }

  const gradleJar = gradleWrapperJar(repoRoot);
  if (!isFile(gradleJar)) {
    return {
      ok: false,
      message: `找不到 Gradle wrapper：${gradleJar}\n请在仓库根执行：\n  ${engineBuildCommand()}`,
    };
  }

  logger(`[engine] 引擎分发目录不存在：${libDir}`);
  logger(`[engine] 运行 Gradle（离线）：${engineBuildCommand()}`);

  const exitCode = await runOfflineGradle({ repoRoot, task: GRADLE_TASK, logger });
  if (exitCode !== 0) {
    return {
      ok: false,
      message: `Gradle 构建失败（exit=${exitCode}）。请手动执行：\n  ${engineBuildCommand()}`,
    };
  }
  if (listJars(libDir).length === 0) {
    return { ok: false, message: `Gradle 构建完成但 ${libDir} 仍没有 jar。` };
  }
  logger(`[engine] 引擎分发已就绪：${libDir}（${listJars(libDir).length} 个 jar）`);
  return { ok: true, built: true, libDir };
}

/**
 * 用仓库自带的 Gradle wrapper 在**离线**模式跑一个任务（禁用 .bat，与 T44 的构建命令同源）。
 *
 * @returns {Promise<number>} 退出码；-1 表示 wrapper/java 不可用或 spawn 失败。
 */
async function runOfflineGradle({ repoRoot, task, logger = console.log }) {
  const gradleJar = gradleWrapperJar(repoRoot);
  if (!isFile(gradleJar)) {
    logger(`[engine] 找不到 Gradle wrapper：${gradleJar}`);
    return -1;
  }
  const java = resolveJava({ preferGradleJdk: true });
  if (!java.java) {
    logger(`[engine] 找不到 Java：${java.problems.join('；')}`);
    return -1;
  }
  return await new Promise((resolve) => {
    const child = spawn(
      java.java,
      ['-classpath', gradleJar, GRADLE_MAIN, task, '--offline', '--console=plain'],
      {
        cwd: repoRoot,
        stdio: 'inherit',
        windowsHide: true,
        // 用解析到的 JDK 作为 JAVA_HOME：Gradle 的 jvmToolchain(21) 要靠它找到 21。
        env: { ...process.env, JAVA_HOME: path.dirname(path.dirname(java.java)) },
      },
    );
    child.on('error', (error) => {
      logger(`[engine] 启动 Gradle 失败：${error.message}`);
      resolve(-1);
    });
    child.on('exit', (code) => resolve(code ?? -1));
  });
}

/**
 * 确保扩展宿主运行时（host-dist）存在；native 模式启动前调用。
 *
 * 与 ensureInstallDist 同一取舍：显式 `SHIORI_HOST_DIST` 只校验、不自动构建（用户指哪就是哪）；
 * 仓库开发默认目录缺失时用离线 Gradle 任务补齐，避免窗口只显示「host-dist 不存在」。
 *
 * @returns {Promise<{ok: boolean, built?: boolean, dir?: string, source?: string, message?: string}>}
 */
async function ensureHostDist({ shellDir, logger = console.log }) {
  const repoRoot = repoRootFromShell(shellDir);
  const resolved = hostDistDir(repoRoot);
  if (isHostDistReady(resolved.dir)) {
    return { ok: true, built: false, dir: resolved.dir, source: resolved.source };
  }
  if (resolved.source === 'SHIORI_HOST_DIST') {
    return {
      ok: false,
      message:
        `SHIORI_HOST_DIST 指向的目录不是完整的宿主运行时（缺少 classpath.txt）：${resolved.dir}\n` +
        '显式覆盖时不会自动构建；请指向 :source-host-native:hostDist 的产物目录或清掉该变量。',
    };
  }

  logger(`[engine] 扩展宿主运行时不存在：${resolved.dir}`);
  logger(`[engine] 运行 Gradle（离线）：${hostDistBuildCommand()}`);
  const exitCode = await runOfflineGradle({ repoRoot, task: HOST_DIST_TASK, logger });
  if (exitCode !== 0) {
    return {
      ok: false,
      message: `Gradle 构建宿主运行时失败（exit=${exitCode}）。请手动执行：\n  ${hostDistBuildCommand()}`,
    };
  }
  if (!isHostDistReady(resolved.dir)) {
    return {
      ok: false,
      message: `Gradle 完成后仍缺少 ${path.join(resolved.dir, 'classpath.txt')}`,
    };
  }
  logger(`[engine] 扩展宿主运行时已就绪：${resolved.dir}`);
  return { ok: true, built: true, dir: resolved.dir, source: resolved.source };
}

module.exports = {
  EngineProcess,
  resolveEngineConfig,
  resolveJava,
  engineLibDir,
  hostDistDir,
  isHostDistReady,
  listJars,
  repoRootFromShell,
  ensureInstallDist,
  ensureHostDist,
  engineBuildCommand,
  hostDistBuildCommand,
  summarizeStderr,
  MAIN_CLASS,
  HANDSHAKE_TYPE,
};

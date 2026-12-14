# desktop-shell — Shiori 桌面外壳（Electron 主进程 + preload）

阶段 2-B：真实原生窗口 + **真实 JVM 引擎 + 真实扩展宿主**。主进程 spawn `:engine-server` 的
installDist（Gradle 产出的 runtime classpath），读 stdout 握手拿 `{port, token}`，把精确端口写进
CSP；引擎默认以 **native 模式**启动 `RemoteSourceHost` 子 JVM，读取已安装的扩展 jar——窗口里看到的是
真实扩展源（本机 8 个 jar ≈ 36 源，含 Komga），不再是离线夹具。选型见
[ADR-0010](../docs/adr/ADR-0010-desktop-shell.md)；接线见 [T46](../docs/tasks/T46-wire-up.md)、
[T52](../docs/tasks/T52-real-host.md)；外壳本身（窗口/菜单/快捷键）见
[T45](../docs/tasks/T45-electron-shell.md)。

## 跑起来

```powershell
cd <repo-root>\desktop-shell
npm install          # 只装 electron 45.5.0；首次 require 时才会解压二进制
npm start            # 拉起 JVM 引擎（native）→ 握手 → 打开真实窗口
```

前置：

1. `../frontend` 必须先 `npm install && npm run build`；
2. 本机有 JDK 21+（`JAVA_HOME` / `SHIORI_JAVA` / PATH 任一，或用已知安装目录兜底）；
3. 引擎分发目录不存在时，`npm start` 会先用仓库自带 Gradle wrapper 离线构建
   `:engine-server:installDist`；
4. 扩展宿主运行时（host-dist）不存在时，`npm start` 同样会离线构建
   `:source-host-native:hostDist`（产物 `../source-host-native/build/host-dist`，约 215 MB）。
   两条构建都不经过 `.bat`，也不需要联网。

扩展 jar 的来源目录由引擎按同一规则解析：`-Dshiori.extensionsDir` → `<dataDir>/extensions`
（有 jar 时）→ 平台目录 `%LOCALAPPDATA%\Tachidesk\extensions`。窗口的「浏览」页显示真实源列表；
书架在 native 首次启动时为空，因为还没有从源里加过书。

离线夹具（无扩展/无网络时联调，仍是真实引擎进程）：

```powershell
$env:SHIORI_ENGINE_HOST='fixture'
npm run seed:fixture   # 用真实引擎进程 POST /api/library，写入 3 部示例漫画到 .userdata/engine-data
npm start              # 窗口显示 1 个「示例源（离线夹具）」+ 3 部漫画
```

`npm start` 走 [`scripts/start.js`](scripts/start.js)：清掉宿主继承的 `ELECTRON_RUN_AS_NODE`
（否则 electron.exe 退化成 Node，主进程 `app` 为 undefined），并确保引擎 installDist 与
host-dist 存在（fixture 模式跳过 host-dist）。

## 文件

| 文件 | 作用 |
|---|---|
| `engine.js` | JVM 子进程管理器：java/classpath/dataDir/host 解析、spawn、stdout 握手解析、stderr 环形缓冲、崩溃检测、重启、stdin EOF 优雅退出；也负责 Gradle installDist / hostDist 兜底构建 |
| `main.js` | 窗口、原生菜单、单实例锁、窗口几何、快捷键拦截、右键菜单、外链；引擎生命周期与状态广播；按握手端口重写 CSP 的 `index.wired-*.html`；`SHIORI_PROBE` 验收 |
| `preload.js` | contextBridge 白名单：`engine.{info,restart,onState}` + `showContextMenu` / `onCommand` / `copyText` / `openExternal` / `appInfo` / `versions` / `pickExtensionPackage`（T60）+ `pickBackupSaveTarget` / `pickBackupFile` / `inspectBackup` / `cacheInfo` / `clearCache`（T62，备份与缓存）；不暴露 `ipcRenderer`/Node |
| `splash.html` | 引擎启动期间的可读启动页（不是白屏） |
| `scripts/start.js` | `npm start` 启动器：清 `ELECTRON_RUN_AS_NODE`、确保引擎分发与宿主运行时、再启动 Electron |
| `scripts/seed-fixture.js` | 用真实引擎进程 + `POST /api/library` 写入 3 部离线夹具漫画（显式使用 fixture 宿主） |
| `scripts/probe-native.js` | T52 证据脚本：不经过窗口，直接跑真实引擎 + native 宿主，断言 36 源 / failures=0 / Komga 详情+配置+未配置浏览失败，写 `evidence/t52/native-probe.json` |
| `scripts/wire-evidence.ps1` | 9 个场景的真实屏幕截图与 DOM/日志取证（T46，固定 fixture 宿主） |
| `scripts/wire-native-evidence.ps1` | T52 真实宿主取证：源列表 36 个、Komga 源详情+配置界面、未配置服务器时的浏览失败（真实屏幕像素） |
| `scripts/t54-drive.mjs` | T54 证据驱动：用 Node 内置 WebSocket 走 CDP 操作真实窗口（源目录/浏览/搜索/详情/加入书架/跳页），每步打印 `T54-STATE` JSON；`pause-browse` 用 `Fetch` 把 `/browse` 请求按在「在途」以抓加载态，随后放行真实响应 |
| `scripts/capture-window.ps1` | 真实屏幕像素截图（CopyFromScreen + DWM 可见边框 + per-monitor DPI aware） |
| `scripts/fill-file-dialog.ps1` | T62 取证工具：用 Win32 `WM_SETTEXT` 把路径填进原生文件对话框的文件名控件、`BM_CLICK` 点它自己的确认按钮（模态对话框不吃 SendKeys） |
| `scripts/verify-shortcuts.ps1` | 真实按键发给前台窗口（SendKeys），由主进程日志判定拦截 |
| `icon.png` / `.userdata/` | 图标 / 运行时数据（窗口状态、引擎库、探针状态），不入库 |
| `evidence/t45/`、`evidence/t46/`、`evidence/t52/`、`evidence/t54/` | 各轮验收截图、日志与读数 |

## 启动顺序（阶段 2-B + T52 native 宿主）

```text
npm start
  └─ scripts/start.js
       ├─ 前端 dist/index.html 存在？
       ├─ engine-server/build/install/shiori-engine/lib/*.jar 存在？否则 Gradle installDist
       ├─ SHIORI_ENGINE_HOST 是 native（默认）？→ host-dist 存在？否则 Gradle :source-host-native:hostDist
       └─ spawn electron .
            └─ app.whenReady
                 ├─ createWindow() → 先 loadFile(splash.html)，窗口立刻可见
                 ├─ startEngine()
                 │    └─ spawn java -cp "…/lib/*" app.shiori.engine.server.EngineServerMain \
                 │             --port 0 --token <32hex> --data-dir <userData>/engine-data \
                 │             --host native -Dshiori.hostDist=<host-dist 目录>
                 │    └─ 读 stdout 第一行握手 → 校验 type/port/token/baseUrl（30s 超时）
                 ├─ 状态 ready → 按真实 port 生成 index.wired-<ts>.html（CSP）→ loadFile
                 │    └─ renderer：engine.info() → GET /api/library + /api/sources → 渲染
                 │         「浏览」页：GET /api/sources + /api/sources/{id} + /preferences + /filters
                 │                      + /browse（热门验证）
                 └─ 状态 failed → 同样 load 应用（CSP connect-src 'none'）→ 页内可读错误 + 重连
```

宿主定位（引擎侧，优先级固定）：`-Dshiori.hostDist` > 环境变量 `SHIORI_HOST_DIST` >
自动发现（`<appDir>/host`、`<cwd>/build/host-dist` 及上级）。目录必须含 `classpath.txt`；
找不到时进程以 exit 1 失败并打印可读原因与生成命令，**不会**静默退回 `--host-fixture`。
Electron 侧解析并校验后通过 `-Dshiori.hostDist=` 告诉引擎（`SHIORI_HOST_DIST` 可覆盖）。

引擎崩溃（`close` 事件）→ 主进程清 token、向 renderer 推 `crashed`；页面保留已取到的书架，
顶部出现「引擎连接已断开 + 重连引擎」横幅。点重连 → 重拉 JVM、重新握手（端口通常会变）→
重写 CSP → 重新加载应用，重新取数。

## CSP

构建期 `frontend/vite.config.ts` 注入的是严格兜底策略（`connect-src 'none'`，`img-src 'self' data:`）。
主进程在加载应用前读取构建产物，把 CSP meta 改写成：

```text
default-src 'self'; …; img-src 'self' data: http://127.0.0.1:<真实端口>;
connect-src http://127.0.0.1:<真实端口>
```

端口只来自握手行；不写 `http://127.0.0.1:*`，不写死。每次重连换端口都会重写一份
`frontend/dist/index.wired-<ts>.html`（dist 是构建产物，不入库），旧文件在下次启动时清掉。

## 原生文件对话框（T60）

扩展页的「安装扩展…」需要一个由**原生对话框**给出的绝对路径。这一条 IPC 是白名单式的：

```text
preload:  window.shiori.pickExtensionPackage()  → ipcRenderer.invoke('shiori:pick-extension-package')
main.js:  ipcMain.handle('shiori:pick-extension-package', async (event) => {
            dialog.showOpenDialog(sender, { title, buttonLabel, properties: ['openFile'],
                                            filters: [{ extensions: ['apk','jar'] }, { extensions: ['*'] }] })
            → { canceled, path, fileName }
          })
```

- renderer 不能传路径、filters、标题或任意通道名；过滤条件与文案由主进程固定；
- 用户取消 → `canceled: true, path: null`（不是错误）；主进程日志只记录 `canceled` 与文件名 basename；
- 路径回到 renderer 后由 **renderer 自己**调 `POST /api/extensions/install`（外壳不碰引擎 HTTP），
  主进程不解析、不缓存、不校验扩展文件；
- 对话框是模态的（父窗口 = 发起请求的窗口）；`sandbox: true` + `contextIsolation: true` 不变。

浏览器预览（`npm run dev`）里没有 preload，扩展页会明确显示「没有桌面外壳的原生文件对话框」，
并保留一个调用同一端点的「手动安装路径」输入框（不是另一套逻辑）。

## 备份文件对话框与缓存清理（T62）

数据与存储页需要三件 renderer 做不到的事：备份保存位置、备份文件读取、缓存清理。全部走白名单
IPC，renderer 不能传路径（`inspectBackup` 除外，见下）、filters、标题或通道名：

```text
# 导出：原生保存对话框（filters 固定 .zip，默认名 shiori-backup-YYYYMMDD-HHmmss.zip）
window.shiori.pickBackupSaveTarget() → ipcMain 'shiori:pick-backup-save'
  → dialog.showSaveDialog(sender, { title:'导出 Shiori 备份', buttonLabel:'保存备份',
       defaultPath: <文档>/…zip, properties:['showOverwriteConfirmation','createDirectory'] })
  → { canceled, path, fileName }；选中的路径被记入 approvedBackupPaths

# 导入：原生打开对话框（.zip / .tachibk）
window.shiori.pickBackupFile() → ipcMain 'shiori:pick-backup-open'
  → dialog.showOpenDialog(sender, { title:'选择要导入的备份文件（.zip / .tachibk）',
       filters:[{备份文件:['zip','tachibk']},{全部文件:['*']}] })
  → { canceled, path, fileName }；同样记入 approvedBackupPaths

# 只读检查（导入前预览）：只接受「本会话对话框返回过」的路径
window.shiori.inspectBackup(path) → ipcMain 'shiori:inspect-backup' → { ok:true, kind, counts, mangas… }
  → zip：解析中央目录 + manifest/library/categories/history/preferences（单条目上限 64 MB，文件 256 MB）
  → gzip/.tachibk：gunzip + 最小 protobuf 计数（官方字段号），不做完整映射（正式解码在引擎）
  → 不是备份：{ ok:false, code:'backup_invalid'|'file_missing'|'path_not_approved', message }

# 缓存：读数与清理（清理不接受任何路径参数）
window.shiori.cacheInfo()  → ipcMain 'shiori:cache-info'  → { engineCacheDirectory, shellCacheBytes, … }
window.shiori.clearCache() → ipcMain 'shiori:clear-cache' → { engine:{before,after,freed,failed[]},
                                                              shell:{before,after,freed}, at }
```

边界：
- 主进程**不调引擎 HTTP**、不代理 API：导出/导入/回读仍由 renderer 带 Bearer token 直连；
- `clear-cache` 的目标由主进程自己解析：`<engineSnapshot.dataDir>/cache`（逐文件删除、记录失败，
  目录保留）与 `app.getPath('userData')/Cache`（实测 → `session.defaultSession.clearCache()` →
  再实测）；Chromium 的 `Code Cache`/`GPUCache`/`ShaderCache` 不是图片缓存，不动；
- 引擎没有 clearCache 端点（T57 §6 #3），所以这是外壳动作；Electron 客户端用 `/img` 直连取图，
  不写引擎的 Coil 磁盘缓存，引擎缓存目录通常是 0 B —— 页面照实写，并把外壳 HTTP 缓存单独一栏。

取证时原生对话框**不接受 SendKeys**（T60 实测）：`scripts/fill-file-dialog.ps1` 用 Win32
`WM_SETTEXT` 把路径填进对话框自己的文件名控件（`ComboBoxEx32/Edit`），再 `BM_CLICK` 它自己的
确认按钮；对话框仍由 Windows 弹出，返回的路径仍由 `dialog.showSaveDialog/showOpenDialog` 交给主进程。
详细读数与 16 张截图见 [../docs/tasks/T62-storage-backup.md](../docs/tasks/T62-storage-backup.md)
与 [../frontend/evidence/t62/run-log.md](../frontend/evidence/t62/run-log.md)。



| 变量 | 取值 | 用途 |
|---|---|---|
| `SHIORI_PROBE` | `layout` / `layout-list` / `grid` / `list` / `checklist` / `detail` / `context-menu` / `context-menu-blank` / `maximize` / `unmaximize` / `external` / `wire` / `wire-empty` / `wire-loading` / `wire-crash` / `wire-recover` / `wire-failure` / `wire-checklist` / `wire-detail` / `wire-sources` / `wire-komga` | 打开后执行一次验收动作；`wire*` 把阶段写进 `.userdata/wire-probe.json`（T52 的两个新增阶段见 T52 §4） |
| `SHIORI_PROBE_DELAY` / `SHIORI_PROBE_HOLD_MS` | 毫秒 | probe 前等待 / 到达阶段后保持窗口的时间（给外部截图留时间） |
| `SHIORI_PROBE_EXIT` | `1` | probe 完成后 `app.quit()`（验收退出码） |
| `SHIORI_CONTENT_WIDTH` / `SHIORI_CONTENT_HEIGHT` / `SHIORI_CONTENT_X` / `SHIORI_CONTENT_Y` | CSS px | 内容区校准到确定尺寸 / 强制位置 |
| `SHIORI_WIRE_VIEW` | `list` | `wire*` 场景强制列表视图（默认网格） |
| `SHIORI_ENGINE_HOST` | `native`（默认）/ `fixture` / `real`（= native 兼容别名） | 真实扩展宿主 / 离线夹具 |
| `SHIORI_HOST_DIST` | 路径 | 覆盖 host-dist 目录（显式覆盖时只校验、不自动构建） |
| `SHIORI_ENGINE_DATA_DIR` | 路径 | 引擎数据目录（空态/隔离取证） |
| `SHIORI_ENGINE_LIB_DIR` | 路径 | 覆盖 installDist/lib 位置（显式覆盖时不自动构建） |
| `SHIORI_JAVA` | 可执行文件 | 覆盖 java |
| `SHIORI_ENGINE_HANDSHAKE_TIMEOUT_MS` | 毫秒（默认 30000） | 握手超时 |
| `SHIORI_SKIP_ENGINE_BUILD` | `1` | 跳过 start.js 的引擎构建检查（验收「启动失败」错误页用） |
| `SHIORI_ALLOW_DEVTOOLS` / `SHIORI_FORCE_TOP` / `SHIORI_ZOOM` | — | 同 T45 |

常见用法：

```powershell
# 真实窗口 + 真实扩展源（默认 native）+ 读 DOM 后退出（exit 0）
$env:SHIORI_PROBE='wire-sources'; $env:SHIORI_PROBE_EXIT='1'; npm start

# 选中 Komga → 源详情/配置界面 → 抓热门得到「服务器未配置」错误
$env:SHIORI_PROBE='wire-komga'; $env:SHIORI_PROBE_EXIT='1'; npm start

# 不经过窗口的证据：真实引擎 + native 宿主，断言 36 源 / failures=0 / Komga
node scripts/probe-native.js

# 3 张真实屏幕截图 + 日志 + 读数 → evidence/t52/
. .\scripts\wire-native-evidence.ps1

# T46 的 9 个夹具场景（脚本会显式 SHIORI_ENGINE_HOST=fixture）
. .\scripts\wire-evidence.ps1
```

### T54：前端页面取证（真实窗口 + 真实引擎）

```powershell
# 0) 窗口要带 CDP 端口（正常启动不加，无副作用）
$env:JAVA_HOME='D:\Program\JAVA\jdk21'
$env:SHIORI_ENGINE_HOST='fixture'   # 或 native
$env:SHIORI_ENGINE_DATA_DIR='<repo-root>\desktop-shell\.userdata\t54-pages'
Start-Process node -ArgumentList 'scripts/start.js','--remote-debugging-port=9222' -WindowStyle Hidden

# 1) 驱动到页面状态（每步末尾打印一行 T54-STATE JSON：viewport/layout/各 data-* 状态/条目）
node scripts/t54-drive.mjs catalogue
node scripts/t54-drive.mjs open-source-index 0
node scripts/t54-drive.mjs browse-more
node scripts/t54-drive.mjs browse-jump 2        # 越界页 → 空态
node scripts/t54-drive.mjs search 示例
node scripts/t54-drive.mjs open-first-manga search
node scripts/t54-drive.mjs add-library
node scripts/t54-drive.mjs go-library
node scripts/t54-drive.mjs latency 2500         # 可选：给渲染进程加网络延迟
node scripts/t54-drive.mjs pause-browse 9000    # 加载态：先按住宅 /browse 请求

# 2) 真实屏幕像素截图（窗口可见；-KeepOpen 可连拍多张）
. '.\scripts\capture-window.ps1' -OutFile '.\evidence\t54\shot.png' -SettleMs 600 -KeepOpen
```

> `wire-detail` 探针（`SHIORI_PROBE=wire-detail`）现在等 `[data-detail-state]`：T54 把详情从抽屉
> 改成整页（内容列 840），`.drawer` 已不存在。
>
> 复核轮（第三棒接管）用同样命令重跑了全部页面，新增截图 `evidence/t54/t54-verify-01..29.png`，
> 宿主/数据目录/逐张状态/布局读数见 `evidence/t54/verify-runs.md`。

## 便携包（T64：Electron exe + 内置 JRE + 引擎）

把一个自包含、可整包搬移的 zip 打出来（顶层一个 `Shiori/`）：Electron 运行时 + 前端产物 +
`:engine-server` 的 42 个 jar + 扩展宿主（host）+ jlink JRE + 默认 `data/`。目标机器不需要
JDK、Node、Electron 或安装程序。

```powershell
# 1) 先准备被装进包里的产物（离线）
java -classpath "gradle\wrapper\gradle-wrapper.jar" org.gradle.wrapper.GradleWrapperMain `
    :engine-server:installDist :source-host-native:hostDist --offline --console=plain
cd frontend; npm run build; cd ..

# 2) 组装 + zip（-ExtensionsDir 可选，随包带第三方扩展）
pwsh tools/package-portable-electron.ps1 -Version 1.0.0 `
    -OutDir build/portable-electron/out-v1 `
    -ExtensionsDir "$env:LOCALAPPDATA\Tachidesk\extensions"

# 3) 验收：移动到含空格/中文的路径 + 清空 JAVA_HOME/PATH 里的 java 后启动
pwsh tools/verify-package-electron.ps1 `
    -ZipPath build/portable-electron/out-v1/Shiori-1.0.0-win-x64.zip `
    -WorkRoot build/portable-electron/verify-v1
```

打包后的 `main.js` 用 `app.isPackaged` 判定便携模式：

- 数据全部写 `<pkg>/data`（引擎 DB/缓存/下载/扩展/host 状态 + Electron 的 `data/electron`），
  不写 `%APPDATA%`；窗口状态与 HTTP 缓存也跟着包走；
- 日志同时落 `<pkg>/data/logs/shell.log`（双击 exe 没有控制台，握手、java 来源、数据目录、
  源清单都在里面）；
- 引擎优先 `<pkg>/runtime/bin/java.exe`，只有它缺失才回退系统 JAVA_HOME/PATH，并在日志里
  写明实际使用的 java 与来源（`portable-runtime` / `JAVA_HOME` / `PATH` / `SHIORI_JAVA`）；
- 引擎数据目录固定 `<pkg>/data`，扩展目录固定 `<pkg>/data/extensions`（空目录也优先），
  不读 `%LOCALAPPDATA%\Tachidesk`；host 由 `-Dshiori.hostDist=<pkg>/host` 显式指定。

打包/验收细节、体积构成、两条验证的原始读数见
[`../docs/tasks/T64-portable-package.md`](../docs/tasks/T64-portable-package.md) 与
[`evidence/t64/`](evidence/t64/)。

## 不做的事（阶段 2-B 边界）

- 不启动静态文件服务器：`loadFile` 直接读构建产物；不加载远程内容。
- 扩展安装/卸载由前端页（T60）经引擎端点完成；外壳只提供原生文件对话框（`pickExtensionPackage`），
  不直接读写扩展目录，也不解析 jar。扩展源的清单/详情/浏览见 T52。
- 阅读器、更新/历史/更多三个导航页已由 T55/T58/T59 接上（见前端 README）。
- 托盘 / Jump List / 系统通知 / Playwright E2E 仍未做（见 T45 §6）；原生文件对话框有两类用途：
  「选扩展包」（T60）与「备份保存 / 打开」（T62）；缓存清理也由外壳执行（引擎无端点）。
- `ui-shiori/`、`ui-komikku/`、`desktop/`、`data/`、`komikku/` 均未改动。

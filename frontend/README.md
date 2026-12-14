# frontend — Shiori 桌面前端

Vite + React 19 + TypeScript。T54 交付「源目录 / 源内浏览 / 源内搜索 / 漫画详情 + 加入书架」，
T55 补上阅读器（单页 / 长条、进度落库与重进恢复），T58 补上「更多」hub、设置（8 分类）与关于，
T60 把「更多 → 扩展」做成可管理的页面（清单 / 原生对话框安装 / 二次确认卸载 / 扩展设置读写 / 诊断），
T62 把「数据与存储」（四目录实测 / 清缓存 / 原生对话框备份导出导入 + 导入前预览）与「统计」
（真实 0 + 最近阅读）接上真实接口。T66 清理了 T65 之后过期的界面文案（数据与存储不再要求
「重连引擎」、下载页明确「当前不支持离线下载」、全局搜索与两个未实现目的地标注原因）。
数据全部来自引擎 HTTP API（没有 mock 数据文件）。外壳、引擎启动与 CSP 在
[`../desktop-shell/`](../desktop-shell/README.md)；详细交接见
[T66](../docs/tasks/T66-honest-copy.md)、[T62](../docs/tasks/T62-storage-backup.md)、
[T60](../docs/tasks/T60-extensions-ui.md)、
[T58](../docs/tasks/T58-more-settings.md)、
[T55](../docs/tasks/T55-reader.md)、[T54](../docs/tasks/T54-frontend-pages.md) 与
[T46](../docs/tasks/T46-wire-up.md)。

## 命令

```powershell
cd <repo-root>\frontend
npm install
npm run dev        # 浏览器预览：没有 preload → 显示「请在外壳中运行」，不伪造数据
npm run build      # tsc --noEmit + vite build → dist/（desktop-shell 用 loadFile 加载）
npm run typecheck
```

`npm run build` 产出的 `dist/index.html` 里有一条构建期 CSP；`desktop-shell` 启动时会按握手端口
把它改写成 `connect-src http://127.0.0.1:<真实端口>`（见 `desktop-shell/main.js` 的
`prepareAppHtml` / `cspForEngine`）。

## 页面与端点

| 页面 | 组件 | 端点 |
|---|---|---|
| 书架 | `App.tsx` + `LibraryView` | `GET /api/library`、`GET /api/sources`、`/img/cover` |
| 源目录 | `components/SourceCatalogue.tsx` | `GET /api/sources`（语言 / 名称本地筛选） |
| 源页·浏览 | `components/SourcePage.tsx` | `GET /api/sources/{id}/browse?order=popular\|latest&page=n` |
| 源页·搜索 | `components/SourcePage.tsx` | `GET /api/sources/{id}/search?q=&page=n` |
| 源信息与设置 | `components/SourceInfoPanel.tsx` | `GET /api/sources/{id}`、`/preferences`、`/filters`（只读） |
| 漫画详情 | `components/MangaDetailPage.tsx` | `GET /api/manga?source=&url=`、`POST /api/library`、`DELETE /api/library/{key}` |
| 阅读器 | `components/ReaderScreen.tsx` | `GET /api/reader/pages?source=&manga=&chapter=`、`PUT /api/reader/progress`、`/img/page` |
| 更多 hub | `components/MoreHub.tsx` | 不发请求（入口目录；9 项各去自己的页面） |
| 更新 | `components/UpdatesPage.tsx` | `GET /api/updates`、`POST /api/updates/check`、`GET/DELETE /api/updates/errors`；行内补齐「来源 / 当前章节 / 最新章节」用 `GET /api/sources`、`GET /api/history`、`GET /api/manga` |
| 历史 | `components/HistoryPage.tsx` | `GET /api/history`、`DELETE /api/history/{id}`、`DELETE /api/history`（删除/清空后均 GET 回读） |
| 分类 | `components/CategoriesPage.tsx` | `GET/POST/PATCH/DELETE /api/categories` |
| 统计 | `components/StatisticsPage.tsx` | `GET /api/statistics`、`GET /api/history?pageSize=1`（最近阅读）；空库显示真实 0 |
| 下载 | `components/DownloadsPage.tsx` | 未实现（引擎无下载队列端点 T57 §6 #4，**当前不支持离线下载**）；只读 `/api/settings` 与 `/api/storage/usage` |
| 扩展 | `components/ExtensionsPage.tsx` | `GET /api/extensions`、`GET /api/sources`（源数核对）、`POST /api/extensions/install`、`DELETE /api/extensions/{packageName}`、`GET/PUT /api/extensions/preferences`（写后均 GET 回读） |
| 数据与存储 | `components/DataStoragePage.tsx` | `GET /api/storage/usage`、`POST /api/backup/export`、`POST /api/backup/import`；外壳 IPC：`pickBackupSaveTarget` / `pickBackupFile` / `inspectBackup` / `cacheInfo` / `clearCache`（清缓存后 GET 回读；导入后 GET `/api/statistics`、`/api/library`、`/api/categories`、`/api/history` 回读，不需要重连引擎——T65） |
| 设置 | `components/SettingsPage.tsx` | `GET /api/settings`、`PUT /api/settings`（8 分类，单字段部分更新） |
| 关于 | `components/AboutPage.tsx` | `GET /health`、`GET /api/storage/usage`、握手端口、preload 版本 |

导航：rail「源目录」→ 源清单 → 点源进「浏览 / 搜索」→ 点漫画进详情；详情页记住来源，
返回回到进入点（书架或原源页）。详情页点章节（或「开始阅读 / 继续阅读」）进入全屏阅读器，
Esc / 「返回详情」退出并回到同一张详情页。rail「更多」是 9 项入口目录（更新 / 历史也是 rail 一级入口）：
更新·历史·分类·统计·下载（未实现，如实说明）·扩展·数据与存储·设置·关于。
设置 8 分类：外观 / 库 / 阅读 / 下载 / 浏览 / 高级 / 隐私 / 关于；所有控件走 `PUT /api/settings`
并回读，值存在引擎数据目录里（重启窗口后仍生效）。

> 被 T54 取代的组件（`DetailDrawer.tsx`、`SourceBrowser.tsx`）没有删除：正文原样移入
> [`archive/`](archive/README.md)（不参与 `tsc` / `vite`），来源、最后可用 commit 与复活方式见该目录 README。

## 数据流

```text
preload: window.shiori.engine.info() → { status, port, baseUrl, token, version, host, error }
  └─ App.tsx
       ├─ 订阅 engine.onState()：starting / crashed / failed → 断线横幅或可读错误页
       ├─ client = createEngineClient(info)（非 ready 返回 null，页面显示「引擎未就绪」）
       │    ├─ GET /api/library + /api/sources       书架与来源名
       │    ├─ GET /api/sources                     源目录
       │    ├─ GET /api/sources/{id}/browse|search  源页分页（page 从 1 起）
       │    ├─ GET /api/manga                       详情 + 章节 + 阅读进度
       │    ├─ GET /api/reader/pages                一章页列表 + 已落库位置（progress）
       │    ├─ PUT /api/reader/progress             写入当前页（回读 saved 后才显示已保存）
       │    ├─ POST/DELETE /api/library             加入 / 移出书架
       │    ├─ GET /api/extensions + /api/sources    扩展清单 + 唯一源数（诊断里交叉核对）
       │    ├─ POST /api/extensions/install          路径来自原生对话框（preload 窄方法）
       │    ├─ DELETE /api/extensions/{packageName}  行内二次确认后卸载
       │    ├─ GET/PUT /api/extensions/preferences   扩展设置；PUT 后再 GET 回读
       │    └─ imageUrl(coverPath) → baseUrl + coverPath + "&token=…" 给 <img>
       └─ TopBar / Rail / SourceCatalogue / SourcePage / MangaDetailPage / LibraryView / ReaderScreen
```

三态与错误（页面级，验收脚本用 `data-*` 属性判定）：

| 页面 | 加载 | 空 | 错误 |
|---|---|---|---|
| 书架 | `[data-library-state="loading"]` 骨架 | `empty`（书架为空 / 搜索无结果分开） | `error` + 重连/重试 |
| 源目录 | `[data-source-state="loading"]` | `data-source-empty="engine\|filter"` | 红色块 + `HTTP n · code` + 重试 |
| 源页·浏览 | `[data-browse-state="loading"]` 骨架 | `[data-browse-empty]`（越界页/首屏 0 条） | `[data-browse-error]` + 扩展原文 + 重试 |
| 源页·搜索 | `[data-search-state="loading"]` | `[data-search-empty]`（200 + `mangas: []`） | `[data-search-error]`（非 2xx，明确写「与空结果不同」） |
| 漫画详情 | `[data-detail-state="loading"]` 骨架 | `[data-chapters-empty]`（源没给章节） | `[data-detail-error]`（502 `catalogue_error` 原文，不伪造 404） |
| 阅读器 | `[data-reader-state="loading"]` 骨架页 | `[data-reader-empty]`（200 + `pages: []`） | `[data-reader-error]` + `HTTP n · code` + 重试（`chapter_not_found` / `chapter_offline` 分别说明） |

阅读器模式与进度：`[data-reader-mode="single\|continuous"]`、`[data-reader-index]`、
`[data-reader-page-count]`、`[data-reader-dom-pages]`（长条模式恒 ≤ 5 = 当前页 ±2）、
`[data-reader-saved="saved\|not-saved\|saving\|error"]`。HUD 上的「已写入第 N 页」是
`PUT /api/reader/progress` 的**回读结果**（`saved=true`），不是「发过请求」。

分页：`page` 从 1 起；`hasNextPage` 决定「加载更多」，累加按 `mangas[].key` 去重；「跳页」直接取该页并替换列表。
搜索空关键词不发请求（引擎会 400 `missing_parameter`）；响应 `query` 回显用于丢弃过期请求。

引擎运行中崩溃时**不清空已取到的书架**：顶部 `data-engine-banner` 横幅提示退出码/信号并提供
「重连引擎」；重连由主进程重拉 JVM、重新握手、重写 CSP、重载页面完成。

## 内容列（数字来源：[docs/design/BIGSCREEN-CONTENT-COLUMN.md](../../docs/design/BIGSCREEN-CONTENT-COLUMN.md)）

| 常量 | 值 | 落点 |
|---|---:|---|
| 列表列上限 | 840 px | `--lists-max` → 源目录 / 搜索 / 详情 / 列表模式书架 |
| 网格列上限 | 1440 px | `--grid-max` → 书架 / 源内浏览 |
| 卡片最小宽 | 180 px | `repeat(auto-fill, minmax(180px, 1fr))` |
| 档位 page padding / 间距 | 12/12 < 840 ≤ 16/16 ≤ 1200 < 24/20 | `--page-pad` / `--grid-gap` |
| 列数上限 | 7 列（1440 容器的结果） | 宽度再涨只增加左右留白 |

所有页面只有 `data-content-column` + `data-view` 两个宽度来源；T58 的新页面全部是列表列 840。
实测读数：1520 视口 `840 + 300/300`；2563 视口 `840 + 821.82/821.18`（capped）。
T54 的读见 [evidence/t54/layout-probes.txt](../desktop-shell/evidence/t54/layout-probes.txt)，
T58 的读见 [evidence/t58/run-log.md](evidence/t58/run-log.md)，
T60 的读见 [evidence/t60/run-log.md](evidence/t60/run-log.md)，
T62 的读见 [evidence/t62/run-log.md](evidence/t62/run-log.md)。

## 两条视觉约束

1. `user-select: none` 全局生效，只有搜索框与简介正文（`.synopsis`）放开。
2. 含文字的容器不用 `transform` / `opacity` / `animation` / `backdrop-filter`：会提升为合成层，
   Chromium 退回灰度抗锯齿（T40 实测 `chromaRatio 0.0000`）。自测命令：

```powershell
Select-String -Path src\*.css,src\**\*.css -Pattern 'transform|opacity|animation|backdrop-filter'
# 只应命中注释里的规则说明，没有声明
```

## 已知限制

- 阅读器只有**单页（左右翻）**与**长条（连续滚动）**两种模式；纵向单页与双页未做。阅读方向
  （T58）支持 LTR/RTL：RTL 时单页模式下 `←` 为下一页；滚轮与 PgUp/PgDn 语义不变。
- 阅读模式的**默认值**来自设置（`readerMode`）；在阅读器里临时切换只影响本次，不写回设置。
- 主题预设只映射**强调色**（引擎侧是完整 Material ColorScheme）；窗口标题栏由外壳固定为深色。
- 「更多 → 下载」是如实说明页：引擎没有下载队列端点（T57 §6 #4），**当前不支持离线下载**，
  页面不放假队列、不放点了没反应的下载控件。
- 扩展页可以安装 / 卸载 / 改扩展设置：安装弹出的是外壳的原生 `dialog.showOpenDialog`
  （preload 只暴露 `pickExtensionPackage()` 一个方法），卸载是行内二次确认；
  **没有仓库索引 / 在线下载扩展**（引擎没有对应端点），安装只接受本地 .apk / .jar。
- 扩展诊断读 `GET /api/extensions` 的 `loaded`/`loadError` 与 `GET /api/extensions/preferences`
  的 `readOnlyReason`/`diagnostics`：引擎还没有 `/api/diagnostics`（T57 §6 #7），页面不调用不存在的端点。
- 长条页槽高度用接口给的 `aspectRatio`（引擎当前对扩展页固定 0.72）预留：图片 `contain` 不裁切，
  但真实比例差很多时会留边；修复要宿主 DTO 提供每页真实尺寸。
- 进度写入是页号级别：`saved=false`（章节无数据库行、或引擎无痕模式）时 HUD 会如实显示未写入。
- 扩展设置与筛选树：扩展设置（T60）在扩展页里可按源读写；源页的 `SourceInfoPanel` 仍只读展示，
  筛选树也仍只读；browse 暂不接受 filter 参数（引擎侧限制）。
- 源图标 `/img/icon` 引擎未实现，源目录只用名称 + 语言徽标。
- 封面在引擎侧不解码（无 Skiko）：`/img/cover` 返回原始字节；`data:` 封面不代理，前端直接给 `<img>`。
- 浏览器 `npm run dev` 没有 preload/引擎，显示「请在 Electron 外壳中运行」——这是预期行为，不是缺陷。
- **清缓存没有引擎端点**（T57 §6 #3）：由外壳主进程删 `<dataDir>/cache` 内容并清 Electron 的 HTTP
  图片缓存，释放量取清理前后实测。Electron 客户端用 `/img` 直连取图，不写引擎的 Coil 磁盘缓存，
  所以引擎缓存目录常常是 0 B；页面把这句写在按钮下面，并单独显示外壳图片缓存（实测）。
- **备份预览没有引擎端点**（T57 §6 #2）：`inspectBackup` 在外壳里读 zip 的 manifest/library
  （或官方 `.tachibk` 的 protobuf 计数），页面再用 `GET /api/library`、`GET /api/categories` 比对
  「新增 / 已在书架」。逐条章节/历史与 overwrite 的覆盖条数由引擎导入时计算——页面写的是
  「导入回执才是权威 impact」。
- 官方 `.tachibk` 的预览**只计数**（外壳最小 protobuf 解析，不做完整映射/校验）；正式导入仍由引擎解码。
- 备份导入后**不需要重连引擎**：T65 让 `POST /api/backup/import` 成功后刷新书架快照、
  `GET /api/library` 读前 refresh；页面在导入后当场 `GET /api/library` 回读并把值显示出来，
  同时让 App 重取书架与分类。引擎进程崩溃时的「重连引擎」入口在顶部断线横幅（T46），与导入无关。
- 统计的「阅读时长」= `history.read_duration` 合计；HTTP 进度写入（`PUT /api/reader/progress`）
  每条历史记 1 ms，所以 2 条历史读到的是 2 毫秒——页面照实显示毫秒，不四舍五入成「0 秒」。
- 本轮三页的截图用 `--host fixture` 的确定性数据（书架 3 部 / 6 章 + 2 条进度）；`npm start` 的
  契约跑在 native 宿主（36 源）上，只有契约截图，不对这两页做 native 数据截图级验证。

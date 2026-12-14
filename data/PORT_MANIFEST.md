# `:data` — JVM 移植清单（T3）

| 项 | 值 |
|---|---|
| 上游模块 | `komikku_img_upscale/data`（44 个 Kotlin 文件 + 23 个 `.sq`） |
| 上游基准 | `815e1370eba51eb65cb781f41679e192389a3be0` |
| 插件变化 | `kotlin("android")` → `kotlin("jvm")`；SQLDelight 插件保留 |
| 驱动变化 | `app.cash.sqldelight:android-driver` → `app.cash.sqldelight:sqlite-driver`（JDBC）+ `org.xerial:sqlite-jdbc:3.50.3.0` |
| 包名 | 保持 `tachiyomi.data` |
| 仓库实现类 | 名称、构造参数（除 `CustomMangaRepositoryImpl`）与接口方法**全部保持上游**，`:domain` 的仓库接口零改动 |

## 1. SQLDelight schema（逐字）

`data/src/main/sqldelight/tachiyomi/` 下 23 个 `.sq` 文件与 46 个 `.sqm` 迁移文件从上游**原样复制**（categories、chapters、eh、
eh_favorites、excluded_scanlators、extension_store、feed_saved_search、history、libraryUpdateError、
libraryUpdateErrorMessage、manga_sync、mangas、mangas_categories、merged、saved_search、search_metadata、
search_tags、search_titles、sources + view/{historyView, libraryUpdateErrorView, libraryView, updatesView}）。

生成命令：

```powershell
.\gradlew.bat :data:generateMainDatabaseInterface
```

生成的 `Database(driver, chaptersAdapter, historyAdapter, mangasAdapter)` 构造与上游
`eu.kanade.tachiyomi.di.AppModule` 的构造完全一致，适配器来自逐字的 `DatabaseAdapter.kt`。

## 2. 逐字移植（34 个）

`tachiyomi/data/{category,chapter,history,libraryUpdateError,libraryUpdateErrorMessage,manga,source,track,updates}`
下的 mapper 与 repository 实现，以及：

- `DatabaseAdapter.kt`（`DateColumnAdapter` / `StringListColumnAdapter` / `UpdateStrategyColumnAdapter` / `MemoColumnAdapter`）
- `DatabaseHandler.kt`（接口，含 SY 的 `awaitListExecutable` 等）
- `QueryPagingSource.kt`（`androidx.paging.PagingSource`，JVM 可用）
- `source/{SavedSearchRepositoryImpl,FeedSavedSearchRepositoryImpl,SourceRepositoryImpl,StubSourceRepositoryImpl,EHentaiPagingSource,SourcePagingSource}`
- `manga/{MangaRepositoryImpl,MangaMapper,MangaMergeRepositoryImpl,MergedMangaMapper,MangaMetadataRepositoryImpl,FavoritesEntryRepositoryImpl}`

## 3. 适配副本

| 文件 | 上游 | JVM |
|---|---|---|
| `tachiyomi/data/AndroidDatabaseHandler.kt` → `JvmDatabaseHandler.kt` | `AndroidDatabaseHandler`（SQLDelight Android driver） | 同实现，默认 dispatcher 改为 `Dispatchers.IO.limitedParallelism(1)`（单写线程 + WAL，ADR R5）；方法签名逐一相同 |
| `tachiyomi/data/TransactionContext.kt` | 接收 `AndroidDatabaseHandler` | 接收 `JvmDatabaseHandler`（仅类型名） |
| `tachiyomi/data/manga/CustomMangaRepositoryImpl.kt` | `Context.getExternalFilesDir(null)/edits.json` | 构造参数改为数据目录 `File`（D4「Context 抽成参数」），JSON 结构与接口不变 |

## 4. 新增

| 文件 | 作用 |
|---|---|
| `tachiyomi/data/ShioriDatabaseFactory.kt` | 桌面建库入口：`open(File): Opened(database, driver, handler)`；`PRAGMA foreign_keys=ON / journal_mode=WAL / synchronous=NORMAL / busy_timeout=5000`；用 `PRAGMA user_version` 判断「新建 vs 已存在」，重启不重建、不清库；schema 版本来自 `Database.Schema.version` |

## 5. 本轮明确不移植（附原因）

| 文件 | 阻塞点 | 去向 |
|---|---|---|
| `mihon/data/extension/*`（6 文件） | 需要 `NetworkHelper`（`Context` + Cloudflare/WebView）与 `domain.Extension.icon`（Drawable）；扩展管理归宿主进程（D5） | M1/T2（扩展宿主） |
| `tachiyomi/data/release/{ReleaseServiceImpl,GithubRelease}.kt` | `NetworkHelper` + `Build.SUPPORTED_ABIS`；应用更新检查不是「能看漫画」闭环的一环 | M2/M3（桌面 ABI 映射） |
| `tachiyomi/data/AndroidDatabaseHandler.kt` | Android driver | 已由 `JvmDatabaseHandler` 取代 |

## 6. 依赖映射

| 上游 | 本模块 |
|---|---|
| `api(libs.bundles.sqldelight)`（android-driver、coroutines、androidx-paging3-extensions） | `api(sqldelight-runtime)`、`api(sqldelight-coroutines-jvm)`、`api(sqldelight-sqlite-driver)`、`runtimeOnly(sqlite-jdbc)`、`implementation(paging-common)` |
| `implementation(kotlinx.serialization.*)` | 保留（json/json-okio/protobuf） |
| `implementation(projects.sourceApi/domain/coreCommon)` | 保留（`:source-api` 为 T2 的 JVM 构建） |

## 7. 验收（T3 核心）

```powershell
.\gradlew.bat :data:test
```

`LibraryPersistenceTest`（纯 JVM、JUnit 5、`@TempDir`）：

1. `ShioriDatabaseFactory.open(<tmp>/shiori.db)` 建库；
2. 通过 `MangaRepositoryImpl.insertNetworkManga` 写入书架条目（`favorite = true`）；
3. `ChapterRepositoryImpl.addAll` 写入章节，再 `update(ChapterUpdate(read = true, lastPageRead = 5))` 写阅读进度；
4. `HistoryRepositoryImpl.upsertHistory` 写阅读历史；
5. `close()`（模拟进程退出）；
6. 重新 `open()` 同一个文件（模拟重启），用**未改动的 Komikku 仓库接口**读回：
   `getFavorites()`、`getChapterByUrlAndMangaId()`、`getHistoryByMangaId()`，校验 URL / read / lastPageRead / readDuration；
7. 断言文件头是 `SQLite format 3`，且 `PRAGMA user_version` 在重开后等于 `Database.Schema.version`。


---

## T11 追加：更新检查与统计聚合（Shiori 自有，非上游移植）

| 文件 | 性质 | 说明 |
|---|---|---|
| `src/main/java/tachiyomi/data/updates/LibraryUpdateService.kt` | 新增 | `LibraryUpdateService` / `LibraryUpdateReport` / `MangaUpdateEntry` / `MangaUpdateStatus` |
| `src/main/java/tachiyomi/data/updates/LibraryUpdateChecker.kt` | 新增 | 手动一次性更新检查：`getFavorites()` → 宿主 `mangaDetails`+`chapterList` → 按 URL 比对 → 新章未读落库、已有章按 `ShouldUpdateDbChapter` 更新，逐本容错 |
| `src/main/java/tachiyomi/data/stats/LibraryStatistics.kt` | 新增 | `StatisticsRepository` 接口 + `LibraryStatistics`/`SourceStatistics`/`CategoryStatistics` 纯数据模型 |
| `src/main/java/tachiyomi/data/stats/StatisticsRepositoryImpl.kt` | 新增 | SQL 聚合实现（`stats.sq` + `HistoryRepository.getTotalReadDuration()` + `CategoryRepository.getAll()`） |
| `src/main/sqldelight/tachiyomi/data/stats.sq` | 新增 | **Shiori 自有只读查询**：书架/章节/已读/收藏计数、历史条数、按源/按分类分组。只含 SELECT，不改任何上游 `.sq`，表定义仍在原文件 |
| `src/test/kotlin/tachiyomi/data/{TestFixtures,FakeSourceHost}` + `updates/LibraryUpdateCheckerTest` + `stats/StatisticsRepositoryTest` + `stats/RealLibraryStatisticsProbeTest` | 新增测试 | 空库/单源多章/幂等/元数据变更/源失败隔离/源缺失/404/宿主断开/非书架过滤；统计真实数字与按源分类分布；可选真实库 probe（`SHIORI_REAL_DB`） |

依赖新增：`implementation(projects.sourceHostApi)`（更新检查只经宿主 DTO/IPC，UI 进程零扩展字节码）。

详细说明与可复现命令：[docs/tasks/T11-updates-stats-data.md](../docs/tasks/T11-updates-stats-data.md)；证据：[docs/evidence/t11/](../docs/evidence/t11/)。
---

## T12 追加：下载引擎（Shiori 自有，非上游移植）

| 文件 | 性质 | 说明 |
|---|---|---|
| `src/main/java/tachiyomi/data/download/DownloadEngineInterface.kt` | 新增 | `DownloadEngine` 接口（enqueue/restore/pause/resume/cancel/retry/remove/setConcurrency/awaitIdle/statusOf/离线查询 + `StateFlow<DownloadSnapshot>`） |
| `src/main/java/tachiyomi/data/download/DownloadEngine.kt` | 新增 | 引擎实现：每章 `Job` + `Semaphore` 并发门；逐页经 `SourceHostApi.fetchImage`（IPC）；原子写；逐章容错与错误分类 |
| `src/main/java/tachiyomi/data/download/DownloadModels.kt` | 新增 | `DownloadState`（QUEUING/DOWNLOADING/COMPLETED/ERROR/CANCELED）、`DownloadErrorKind`（NETWORK/SOURCE_UNAVAILABLE/STORAGE/UNKNOWN）、`ChapterDownload`、`DownloadSnapshot`、`DownloadedPage`、`DownloadedChapter` |
| `src/main/java/tachiyomi/data/download/DownloadPaths.kt` | 新增 | `<downloads>/<sourceId>/<mangaTitle>-<mangaId>/<chapterName>-<chapterId>/page_%04d.<ext>`、安全名、`.tmp`+`ATOMIC_MOVE` 原子写、续传扫描 |
| `src/main/java/tachiyomi/data/download/DownloadStore.kt` | 新增 | `chapter_download` 表读写 |
| `src/main/sqldelight/tachiyomi/data/download.sq` | 新增 | **Shiori 自有表**（上游无队列表）：队列行 + 状态 + 进度 + 错误；只新增，不改上游 `.sq` |
| `src/main/sqldelight/tachiyomi/migrations/47.sqm` | 新增 | v47 → v48：创建 `chapter_download`；现有库原地升级不丢数据 |
| `src/test/kotlin/tachiyomi/data/download/{DownloadEngineTest,DownloadMigrationTest}.kt` | 新增测试 | 10 个引擎用例（入队/取消/重启恢复/断点续传/并发 1 与 3/暂停/失败分类/删除）+ 3 个迁移用例（新库、v47 升级、真实库副本可选） |

`ShioriDataLayer` 新增 `downloadEngine(host, downloadsRoot, concurrency, scope)`。
schema 版本：**v48**（`Database.Schema.version`）。详细说明：[docs/tasks/T12-download-engine.md](../docs/tasks/T12-download-engine.md)；证据：[docs/evidence/t12/](../docs/evidence/t12/)。
---

## T25 追加：本地备份与恢复（Shiori 自有，非上游移植）

| 文件 | 性质 | 说明 |
|---|---|---|
| `src/main/java/tachiyomi/data/backup/BackupFormat.kt` | 新增 | 格式常量（`format=shiori-backup`、`schemaVersion=1`、zip 条目名、大小上限）、`ImportMode`、`BackupInfo`/`EntityImpact`/`BackupImportPreview`/`BackupImportResult`、错误类型（格式/版本/应用失败） |
| `src/main/java/tachiyomi/data/backup/BackupModels.kt` | 新增 | 明文 JSON DTO：manifest / library（含章节、分类名、用户编辑）/ categories / history / preferences；`BackupJson`（prettyPrint、encodeDefaults、忽略未知键、省略 null） |
| `src/main/java/tachiyomi/data/backup/BackupZip.kt` | 新增 | zip 读写：写 `.tmp` + `ATOMIC_MOVE`；读只取已知条目、校验条目名/大小；不解压到磁盘（无路径穿越） |
| `src/main/java/tachiyomi/data/backup/BackupManager.kt` | 新增 | `export` / `inspect` / `preview` / `import`：导出快照、格式+版本+引用+计数校验、合并/覆盖两种模式、单事务应用、失败回滚（含两个 JSON 文件）、事务末尾测试钩子 |
| `src/main/java/tachiyomi/data/ShioriDataLayer.kt` | 修改 | 新增 `backupManager(appVersion)`；把 `customMangaRepository` 的具体实现暴露为 `customMangaEdits`（备份用 snapshot/replaceAll/addMissing） |
| `src/main/java/tachiyomi/data/manga/CustomMangaRepositoryImpl.kt` | 修改 | 新增 `snapshot` / `replaceAll` / `addMissing` / `editsFileExists` / `restoreSnapshot`；`edits.json` 改为 `.tmp` + `ATOMIC_MOVE` 原子写；访问加锁 |
| `core-common/.../JvmPreferenceStore.kt` | 修改 | 新增 `snapshot` / `importValues` / `dataFileExists` / `restoreValues`：按 JSON 值（保留布尔/数字类型）导出与恢复偏好，支持“原本不存在则不残留文件”的回滚 |
| 9 个 `.sq` | 新增查询 | 备份读取：`mangas.getMangasForBackup` / `chapters.getAllChapters` / `history.getAllHistory` / `categories.getCategoriesForBackup` / `mangas_categories.getAllMangasCategories`；覆盖导入清理：`deleteAllMangas`、`deleteAllChapters`、`deleteAllHistory`、`deleteAllMangaCategories`、`deleteNonSystemCategories`、`deleteAllDownloads`、`deleteAllExcludedScanlators`、`deleteAllSearchTags`（上游同名查询误删 search_titles，故另加专用语句）、`deleteAllMangaSync`；另有 `mangas.updateFilteredScanlators`。复用上游已有的 `search_metadata/search_titles/merged` 的 `deleteAll` 与 `libraryUpdateError(s)` 的删除。**只加查询，不改表结构，schema 版本仍为 48** |
| `src/main/sqldelight/tachiyomi/data/download.sq` 等 | 未改 | 下载队列、扩展、搜索元数据、跟踪、日志、下载图片均不在备份范围 |
| `src/test/kotlin/tachiyomi/data/backup/*` | 新增测试 | `BackupTestSupport`（真实 SQLite/偏好/编辑夹具、rawSnapshot）+ 往返、两种模式、校验、原子性、真实数据 probe，共 12 个常规用例 + 1 个可选 probe |

不依赖新库：zip 用 `java.util.zip`，JSON 用已有的 kotlinx.serialization。

备份格式、两种模式、限制与验证命令见 [docs/design/BACKUP.md](../docs/design/BACKUP.md)；证据：[docs/evidence/t25/](../docs/evidence/t25/)。

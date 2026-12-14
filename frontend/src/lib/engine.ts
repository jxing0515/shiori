/**
 * 引擎 HTTP 客户端（阶段 2-B / T54）。
 *
 * renderer 没有 Node，也不能读文件：它只能拿 preload 窄接口给的 `{ baseUrl, token }`，
 * 用浏览器 fetch 直连 `http://127.0.0.1:<port>`。CSP 由主进程按真实端口下发
 * （见 desktop-shell/main.js 的 cspForEngine），所以这里不许出现别的 origin。
 *
 * 数据端点（docs/tasks/T53-engine-endpoints.md §1/§6）：
 *   GET  /api/library                        → 书架快照 + total/unreadTotal
 *   GET  /api/sources                        → 扩展源清单
 *   GET  /api/sources/{id}                   → 源详情（扩展元数据）
 *   GET  /api/sources/{id}/preferences       → 扩展设置（只读）
 *   GET  /api/sources/{id}/filters           → 筛选树（只读）
 *   GET  /api/sources/{id}/browse?order=&page= → 源目录分页（popular/latest）
 *   GET  /api/sources/{id}/search?q=&page=   → 源内搜索分页
 *   GET  /api/manga?source=&url=             → 详情 + 章节 + 阅读进度
 *   GET  /api/reader/pages?source=&manga=&chapter= → 一章的页列表 + 已落库的阅读位置（T55）
 *   PUT  /api/reader/progress                → 写入阅读位置并回读（T55）
 *   POST /api/library {sourceId,url}         → 加入书架（幂等）
 *   DELETE /api/library/{key}                → 移出书架（key 整体百分号编码）
 *   GET  /img/cover?source=&url=&token=      → 封面二进制
 *   GET  /img/page?url=&token=               → 页图二进制（T55 阅读器用）
 *
 * 所有非 2xx 都是 `{code,message}` → `EngineApiError(status, code, message)`。
 */

import type { EngineInfo } from '../types'
import type { MangaEntry } from '../data/manga'
import { hueForId, langBadge, statusLabel } from '../data/manga'

// --- wire DTO（与 engine-server/WireModels.kt 对应；字段缺失都有默认值） -----------------

export interface WireSource {
  id: string
  name: string
  lang: string
  extension: string
  supportsLatest: boolean
  iconUrl: string | null
}

interface WireSourcesResponse {
  sources: WireSource[]
}

export interface WireManga {
  sourceId: string
  url: string
  title: string
  author: string | null
  artist: string | null
  description: string | null
  genres: string[]
  status: string
  thumbnailUrl: string | null
  chapterCount: number | null
  inLibrary: boolean
  unreadCount: number
  lastUpdate: number
  dateAdded: number
  trackerScore: number | null
  downloadCount: number
  isLocal: boolean
  categories: string[]
  key: string
  coverPath: string | null
}

interface WireLibraryResponse {
  entries: WireManga[]
  total: number
  unreadTotal: number
}

/** `GET /api/manga` 的一章（T53 §3.3）。`read`/`lastPageRead` 来自引擎数据库。 */
export interface WireChapter {
  url: string
  name: string
  chapterNumber: number | null
  scanlator: string | null
  uploadedAt: number
  read: boolean
  bookmark: boolean
  pageCount: number
  /** 0 基页号；0 与「读过第 1 页」不可区分时按接口原样展示（+1 显示）。 */
  lastPageRead: number
}

/** 阅读进度汇总（`GET /api/manga` 的 `progress`）。 */
export interface WireReadingProgress {
  lastReadChapterUrl: string | null
  lastReadChapterName: string | null
  readChapters: number
  totalChapters: number
}

export interface WireMangaDetails {
  manga: WireManga
  chapters: WireChapter[]
  /** T44 字段，T53 保留 */
  lastReadChapterUrl: string | null
  progress: WireReadingProgress
}

/** browse / search 共用的分页响应（T53 §2.1）。 */
export interface WireMangaPage {
  sourceId: string
  /** browse 回显 popular/latest；search 没有 */
  order?: string
  /** 仅 search 回显 */
  query?: string
  page: number
  /** 本次响应条目数（引擎硬上限 200，truncated=true 表示被截断） */
  pageSize: number
  truncated: boolean
  mangas: WireManga[]
  hasNextPage: boolean
}

export interface WireLibraryAddResponse {
  added: boolean
  alreadyInLibrary: boolean
  entry: WireManga
}

export interface WireLibraryRemoveResponse {
  removed: boolean
  key: string
  /** 删除前的书架行快照；仅已下载内容过滤时可能为 null，删除仍生效。 */
  entry: WireManga | null
}

/** `/api/reader/pages` 的一页（T53 §3.4；`url` 是引擎相对路径 `/img/page?url=…`）。 */
export interface WireReaderPage {
  index: number
  number: number
  /** 引擎相对图片路径；由 `EngineClient.imageUrl()` 追加 token。 */
  url: string
  /** 宽/高提示（来源给的排版预留，不是图片解码后的真实比例）。 */
  aspectRatio: number
}

/**
 * T55：章节行里**真实落库**的阅读状态。
 *
 * `progress` 为 null 表示数据库里还没有这一章的行（详情页没装饰过/从未写入），
 * 此时阅读器从第 1 页打开，写入也会以 `saved=false` 如实回来。
 */
export interface WireChapterReadingState {
  /** 0 基页号（`Chapter.lastPageRead`）；0 同时表示「第 1 页」和「没翻过」。 */
  pageIndex: number
  /** 是否已读（阅读器到达最后一页时由引擎置位）。 */
  read: boolean
}

export interface WireReaderPagesResponse {
  /** 回显解析后的源（请求可省略 source，由引擎从书架反查）。 */
  sourceId: string
  manga: string
  chapter: string
  pageCount: number
  pages: WireReaderPage[]
  /** 已落库的阅读位置；null = 数据库没有这一章的行。 */
  progress: WireChapterReadingState | null
  /**
   * T79：这部作品自己的阅读模式（`mangas.viewer` 的 flagValue，0 = 跟随默认）。
   * 由 `PUT /api/reader/mode` 写入，重新打开本章时原样回来。
   */
  viewer: number
}

/** T79：`PUT /api/reader/mode` 的响应，`viewer` 是写后回读的列值。 */
export interface WireReaderModeResponse {
  /** false = 这部作品还没有数据库行（未打开过详情），什么都没写。 */
  saved: boolean
  viewer: number
  /** 阅读器现在应采用的模式：作品自己的，或 `default`（没存过任何值）。 */
  mode: string
}

/** T55：`PUT /api/reader/progress` 的请求体（sourceId 必填：阅读器来自详情页）。 */
export interface ReaderProgressInput {
  sourceId: string
  mangaUrl: string
  chapterUrl: string
  pageIndex: number
  pageCount: number
}

/**
 * T55：进度写入结果。`saved` 是**回读事实**，不是请求回显：只有引擎把
 * `pageIndex` 真的读回来才为 true；无行/无痕模式会如实返回 false。
 */
export interface WireReaderProgressResponse {
  sourceId: string
  mangaUrl: string
  chapterUrl: string
  pageIndex: number
  pageCount: number
  saved: boolean
  chapterRead: boolean
  /** 章节行上真实存着的 0 基页号；null = 没有行。 */
  lastPageRead: number | null
}

// --- T57：阅读闭环之外的 seam（历史 / 更新 / 分类 / 统计 / 设置 / 存储 / 扩展） -------------
//
// 形状逐字段对齐 engine-server/WireSeams.kt（docs/tasks/T57-engine-rest.md §3 有实测 JSON）。
// 这里不重排、不改名：字段名就是文档里给前端看的字段名。

export interface WireHistoryEntry {
  id: number
  mangaId: number
  sourceId: string
  mangaUrl: string
  title: string
  chapterName: string
  /** epoch millis；0 = 引擎不知道 */
  readAt: number
  thumbnailUrl: string | null
  coverSeed: number
  read: boolean
  lastPageRead: number
  coverPath: string | null
}

export interface WireHistoryPage {
  entries: WireHistoryEntry[]
  page: number
  pageSize: number
  total: number
  hasNextPage: boolean
  truncated: boolean
}

export interface WireUpdateEntry {
  mangaId: number
  sourceId: string
  mangaUrl: string
  title: string
  latestUpload: number
  unreadCount: number
  chapterCount: number
  lastReadAt: number
  thumbnailUrl: string | null
  coverSeed: number
  coverPath: string | null
}

export interface WireUpdatesPage {
  entries: WireUpdateEntry[]
  page: number
  pageSize: number
  total: number
  hasNextPage: boolean
  truncated: boolean
}

export interface WireUpdateCheck {
  mangaChecked: number
  mangaUpdated: number
  newChapters: number
  updatedChapters: number
  failed: number
  skipped: number
  durationMillis: number
  hasFailures: boolean
  failureSummaries: string[]
}

export interface WireUpdateFailure {
  errorId: number
  mangaId: number
  mangaTitle: string
  mangaUrl: string | null
  sourceId: string
  sourceName: string
  reason: string
  message: string
  detail: string
  lastUpdate: number
  thumbnailUrl: string | null
  coverSeed: number
  coverPath: string | null
}

export interface WireUpdateErrorsPage {
  errors: WireUpdateFailure[]
  page: number
  pageSize: number
  total: number
  hasNextPage: boolean
  truncated: boolean
}

export interface WireCategory {
  id: number
  name: string
  order: number
  isSystem: boolean
  hidden: boolean
  mangaCount: number
}

export interface WireCategoriesResponse {
  categories: WireCategory[]
  total: number
}

export interface WireCategoryMutation {
  created?: boolean
  renamed?: boolean
  category: WireCategory
}

/** 一部书架作品当前属于哪些分类（`GET /api/library/{key}/categories`，T57 §3.3）。 */
export interface WireLibraryCategoriesResponse {
  key: string
  mangaId: number
  /** 分类 id 集合；空数组 = 未加入任何显式分类（即「默认分类」语义）。 */
  categoryIds: number[]
}

/** `POST /api/library/{key}/categories` 的响应：写完后从 `mangas_categories` 重读的集合。 */
export interface WireLibraryCategoriesUpdateResponse {
  key: string
  mangaId: number
  categoryIds: number[]
  /** 回显本次用的 mode（replace / add / remove）。 */
  mode?: string
}

/** 排序标签（`GET /api/sort-tags`，T57 §3.4）：`index` 就是库内顺序。 */
export interface WireSortTag {
  name: string
  index: number
}

export interface WireSortTagsResponse {
  tags: WireSortTag[]
  total: number
}

export interface WireSortTagMutation {
  created?: boolean
  tag: WireSortTag
}

/** `PATCH /api/sort-tags/{name}`：上移/下移一位后的完整标签列表。 */
export interface WireSortTagMoveResponse {
  moved: boolean
  name: string
  tags: WireSortTag[]
}

export interface WireStatisticsSourceSlice {
  sourceId: string
  sourceName: string | null
  mangaCount: number
}

export interface WireStatisticsCategorySlice {
  categoryId: number
  categoryName: string
  mangaCount: number
}

export interface WireStatistics {
  libraryMangaCount: number
  chapterCount: number
  readChapterCount: number
  unreadChapterCount: number
  bookmarkedChapterCount: number
  historyEntryCount: number
  readDurationMillis: number
  isEmpty: boolean
  bySource: WireStatisticsSourceSlice[]
  byCategory: WireStatisticsCategorySlice[]
}

export interface WireLibrarySort {
  type: string
  ascending: boolean
}

/** `GET /api/settings` 的 settings 段：字段名就是可写字段名（T57 §2.5）。 */
export interface WireSettings {
  themeMode: string
  themePreset: string
  customThemeSeed: number
  amoledDark: boolean
  panoramaCovers: boolean
  readerMode: string
  /** T79: 页面布局 — `single` / `double` / `automatic` (upstream `page_layout`). */
  readerPageLayout: string
  /** T79: 双页切分 — a two-page spread scan is shown one half at a time. */
  readerDualPageSplit: boolean
  /** T79: 双页切分反向 — swaps the halves; only meaningful while `readerDualPageSplit` is on. */
  readerDualPageInvert: boolean
  /** T80: 图像缩放 — `fit_screen` / `stretch` / `fit_width` / `fit_height` / `original_size`. */
  readerImageScale: string
  /** T81: 阅读器主题 — `white` / `black` / `gray` / `automatic`（上游 `pref_reader_theme_key`）。 */
  readerTheme: string
  /** T81: 显示页码 — 阅读区右下角的「第 N / M 页」。 */
  readerShowPageNumber: boolean
  /** T82: 裁剪白边 — 翻页模式先裁掉统一的浅色边框再适配（上游 `crop_borders`）。 */
  readerCropBorders: boolean
  /** T83: 灰度 / 反色 — 阅读页图滤镜（上游 `pref_grayscale` / `pref_inverted_colors`）。 */
  readerGrayscale: boolean
  readerInvertedColors: boolean
  /** T84: 自定义颜色滤镜 — 开关 / ARGB 颜色 / 混合模式（上游 `pref_color_filter_key` 等）。 */
  readerColorFilter: boolean
  readerColorFilterValue: number
  readerColorFilterMode: string
  /** T86: 长条图像缩放 — `fit` / `4_3` / `3_2` / `16_9` / `20_9`。 */
  readerWebtoonScale: string
  readerMaxZoom: number
  tapZoneMode: string
  libraryColumns: number
  libraryDisplayMode: string
  librarySort: WireLibrarySort
  libraryDownloadBadge: boolean
  libraryLocalBadge: boolean
  libraryLanguageBadge: boolean
  libraryLanguageIcon: boolean
  librarySourceBadge: boolean
  libraryContinueReadingButton: boolean
  libraryCategoryLabels: boolean
  showUnreadBadges: boolean
  defaultCategoryId: number | null
  libraryDownloadedOnly: boolean
  incognitoMode: boolean
  downloadConcurrency: number
  downloadDirectory: string | null
  onboardingDone: boolean
  searchConcurrency: number
}

export interface WireScheduledUpdate {
  enabled: boolean
  intervalHours: number
  nextRunAt: number | null
  lastRunAt: number | null
}

export interface WireSettingsOptions {
  libraryColumnsMin: number
  libraryColumnsMax: number
  readerMaxZoomMin: number
  readerMaxZoomMax: number
  searchConcurrencyMin: number
  searchConcurrencyMax: number
  downloadConcurrencyMin: number
  downloadConcurrencyMax: number
  scheduledUpdateIntervalHours: number[]
}

export interface WireSettingsResponse {
  settings: WireSettings
  scheduledUpdate: WireScheduledUpdate
  options: WireSettingsOptions
}

/**
 * `PUT /api/settings` 的请求体：只发改过的字段（部分更新）。
 * 引擎对未知字段返回 400 `bad_parameter`，所以这里不接受任意键。
 */
export interface SettingsPatch extends Partial<Omit<WireSettings, 'librarySort' | 'defaultCategoryId'>> {
  librarySort?: WireLibrarySort
  /** 清空默认分类用这个开关，而不是 `defaultCategoryId: null`（null 与「未提供」不可区分）。 */
  clearDefaultCategory?: boolean
  scheduledUpdate?: { enabled?: boolean; intervalHours?: number }
}

export interface WireStorageUsage {
  available: boolean
  dataDirectory: string
  logDirectory: string
  downloadDirectory: string
  cacheDirectory: string
  totalBytes: number
  downloadBytes: number
  cacheBytes: number
  logBytes: number
}

export interface WireExtension {
  packageName: string
  versionName: string
  fileName: string
  displayName: string | null
  lang: string | null
  sourceNames: string[]
  sourceIds: string[]
  isConfigurable: boolean
  iconUrl: string | null
  loaded: boolean
  loadError: string | null
}

export interface WireExtensionsResponse {
  directory: string
  extensions: WireExtension[]
  total: number
}

/** `POST /api/extensions/install` 的响应：`ok=false` 仍然是 HTTP 200，原因在 code/message。 */
export interface WireExtensionInstallResponse {
  ok: boolean
  /** `ExtensionInstallCode`（INSTALLED / UPGRADED / ALREADY_INSTALLED / FILE_CORRUPT / …）。 */
  code: string
  message: string
  packageName: string | null
  versionName: string | null
  previousVersionName: string | null
  addedSources: string[]
}

/** `DELETE /api/extensions/{packageName}` 的响应（removedSources 是卸载前宿主报的源名）。 */
export interface WireExtensionUninstallResponse {
  ok: boolean
  /** `ExtensionUninstallCode`（UNINSTALLED / NOT_FOUND / IO_ERROR）。 */
  code: string
  message: string
  packageName: string
  removedSources: string[]
}

/** `PUT /api/extensions/preferences` 的响应：preferences 是**写入后重新读出**的同一形状。 */
export interface WireExtensionPreferenceUpdate {
  ok: boolean
  /** `ExtensionPreferenceUpdateCode`（UPDATED / UNKNOWN_KEY / NOT_CONFIGURABLE / …）。 */
  code: string
  message: string
  preferences: SourcePreferences | null
}

/** 一次扩展偏好写入（BOOLEAN/LIST/TEXT 用 value，MULTI_SELECT 用 values）。 */
export interface ExtensionPreferenceInput {
  sourceId: string
  key: string
  value?: string
  values?: string[]
}

export interface WireBackupCounts {
  mangas: number
  chapters: number
  categories: number
  categoryLinks: number
  history: number
  metadataEdits: number
  preferences: number
}

export interface WireBackupExport {
  exported: boolean
  fileName: string
  path: string
  bytes: number
  counts: WireBackupCounts
}

export interface WireBackupImpact {
  added: number
  overwritten: number
  kept: number
}

export interface WireBackupImport {
  imported: boolean
  mode: string
  impact: {
    mode: string
    backup: {
      schemaVersion: number
      supportedSchemaVersion: number
      appVersion: string
      databaseSchemaVersion: number
      createdAtIso: string
      counts: WireBackupCounts
      isSupported: boolean
    }
    mangas: WireBackupImpact
    chapters: WireBackupImpact
    categories: WireBackupImpact
    categoryLinks: WireBackupImpact
    history: WireBackupImpact
    metadataEdits: WireBackupImpact
    preferences: WireBackupImpact
    totalAdded: number
    totalOverwritten: number
    totalKept: number
  }
  durationMillis: number
}

/** `GET /health`（免鉴权）：引擎版本与 pid 的真实来源。 */
export interface WireHealth {
  status: string
  service: string
  apiVersion: number
  version: string
  pid: number
}

// --- 客户端 -------------------------------------------------------------------------------

export interface SourceInfo {
  id: string
  name: string
  lang: string
  extension: string
}

/** `/api/sources` 的一条（源目录用；带扩展与图标字段）。 */
export interface SourceSummary extends SourceInfo {
  supportsLatest: boolean
  iconUrl: string | null
}

/** `/api/sources/{id}`：源详情（列表 DTO 之外的扩展元数据）。 */
export interface SourceDetail {
  id: string
  name: string
  displayName: string
  lang: string
  supportsLatest: boolean
  contentWarning: string
  isConfigurable: boolean
  iconUrl: string | null
  extensionName: string | null
  extensionPackage: string | null
  extensionVersion: string | null
}

export interface SourcePreferenceEntry {
  value: string
  label: string
}

/** 扩展设置树的一行（`type` 是 BOOLEAN/LIST/TEXT/MULTI_SELECT/GROUP/UNKNOWN）。 */
export interface SourcePreference {
  key: string | null
  type: string
  title: string | null
  summary: string | null
  enabled: boolean
  visible: boolean
  defaultValue: string | null
  defaultValues: string[]
  value: string | null
  values: string[]
  entries: SourcePreferenceEntry[]
  children: SourcePreference[]
}

export interface SourcePreferences {
  sourceId: string
  sourceName: string
  supported: boolean
  preferences: SourcePreference[]
  diagnostics: string[]
  readOnlyReason: string | null
}

/** 筛选树的一个节点（T50 seam；宿主未提供时为空树）。 */
export interface SourceFilter {
  type: string
  name: string
  value: string | null
  checked: boolean | null
  state: string | null
  options: string[]
  selected: number | null
  ascending: boolean | null
  hint: string | null
  values: string[]
  suggestions: string[]
  children: SourceFilter[]
}

export interface SourceFilters {
  sourceId: string
  filters: SourceFilter[]
  unsupportedReason: string | null
}

/** 源内浏览的顺序：hot = 热门（`Catalogue.popular`），latest = 最新（`Catalogue.latest`）。 */
export type BrowseOrder = 'popular' | 'latest'

export interface LibraryData {
  entries: MangaEntry[]
  total: number
  unreadTotal: number
  sources: SourceInfo[]
  engine: { baseUrl: string; version: string | null; host: string | null }
}

export class EngineApiError extends Error {
  readonly status: number
  readonly code: string

  constructor(status: number, code: string, message: string) {
    super(message)
    this.name = 'EngineApiError'
    this.status = status
    this.code = code
  }
}

/** T70：下载队列（上游 DownloadService 的对应物）。 */
export interface WireDownloadItem {
  chapterId: number
  mangaId: number
  sourceId: number
  mangaTitle: string
  chapterName: string
  state: 'QUEUING' | 'DOWNLOADING' | 'COMPLETED' | 'ERROR' | 'CANCELED'
  downloadedPages: number
  totalPages: number
  errorKind: string | null
  errorMessage: string | null
}

export interface WireDownloadedChapter {
  chapterId: number
  chapterName: string
  pageCount: number
  bytes: number
}

export interface WireDownloadedManga {
  mangaId: number
  title: string
  totalBytes: number
  chapters: WireDownloadedChapter[]
}

export interface WireDownloadedLibrary {
  chapterCount: number
  totalBytes: number
  groups: WireDownloadedManga[]
}

export interface WireDownloadsResponse {
  paused: boolean
  concurrency: number
  total: number
  active: number
  queuing: number
  downloading: number
  completed: number
  errors: number
  canceled: number
  totalPages: number
  downloadedPages: number
  items: WireDownloadItem[]
  downloaded: WireDownloadedLibrary
}

export interface WireDownloadEnqueueResponse {
  queued: boolean
  downloads: WireDownloadsResponse
}

export type DownloadAction =
  | 'pause'
  | 'resume'
  | 'cancel'
  | 'retry'
  | 'remove'
  | 'cancel-all'
  | 'remove-completed'

/** T71：全局多源搜索。`completed + failed = sources`，部分失败不会被说成「没有结果」。 */
export interface WireSearchGroup {
  sourceId: string
  sourceName: string
  lang: string
  mangas: WireManga[]
  hasNextPage: boolean
}

export interface WireSearchFailure {
  sourceId: string
  sourceName: string
  message: string
}

export interface WireGlobalSearchResponse {
  query: string
  page: number
  sources: number
  completed: number
  failed: number
  timeoutMillis: number
  groups: WireSearchGroup[]
  failures: WireSearchFailure[]
}

/** T72：书架批量操作。keys 是 `GET /api/library` 的 entry.key（`<sourceId>/<url>`）。 */
export type LibraryBatchAction =
  | 'remove'
  | 'mark-read'
  | 'mark-unread'
  | 'category-add'
  | 'category-remove'

export interface WireLibraryBatchResponse {
  action: string
  requested: number
  updated: number
  skipped: number
  chaptersChanged: number
  failures: Array<{ key: string; message: string }>
}

/** T76: extension repository index entry. */
export interface WireRepositoryExtension {
  name: string
  packageName: string
  versionName: string
  versionCode: number
  lang: string
  apkUrl: string
  installedVersion?: string | null
}

export interface WireRepositoryResponse {
  url: string
  requestedUrl?: string
  repositoryName: string
  format?: string
  total: number
  extensions: WireRepositoryExtension[]
}

/** T87: one saved extension repository. */
export interface WireRepositoryStore {
  indexUrl: string
  sourceUrl: string
  name: string
  badgeLabel: string
  signingKey: string
  contactWebsite: string
  contactDiscord?: string | null
  isLegacy: boolean
  enabled: boolean
  addedAt: number
  extensionCount: number
}

export interface WireRepositoriesResponse {
  total: number
  repositories: WireRepositoryStore[]
}

export interface WireRepositoryMutationResponse {
  ok: boolean
  message: string
  repository?: WireRepositoryStore | null
  total: number
}

/** T87: one store of the aggregated catalogue (a failing store keeps its error). */
export interface WireRepositoryStoreExtensions {
  indexUrl: string
  sourceUrl: string
  name: string
  badgeLabel: string
  signingKey: string
  enabled: boolean
  skipped: boolean
  ok: boolean
  format?: string | null
  errorCode?: string | null
  error?: string | null
  extensions: WireRepositoryExtension[]
}

export interface WireRepositoriesExtensionsResponse {
  total: number
  storeCount: number
  failures: number
  stores: WireRepositoryStoreExtensions[]
}

/** T77: local source configuration. */
export interface WireLocalSource {
  path: string
  active: boolean
  series: number
}

export interface EngineClient {
  readonly baseUrl: string
  readonly version: string | null
  readonly host: string | null
  library(): Promise<LibraryData>
  /** T71：把一个关键词并发发到所有已安装书源（部分失败会如实列出）。 */
  globalSearch(query: string, page?: number): Promise<WireGlobalSearchResponse>
  /** T77：本地图源的固定目录（<data>/local）与当前作品数。 */
  localSource(): Promise<WireLocalSource>
  /** T76：读取扩展仓库索引（省略 url 时用内置默认仓库）。 */
  extensionRepository(url?: string): Promise<WireRepositoryResponse>
  /** T76：从仓库条目下载并安装（引擎下载，宿主安装）。 */
  installFromRepository(url: string): Promise<WireExtensionInstallResponse>
  /** T87：已保存的扩展仓库（含停用项）。 */
  extensionRepositories(): Promise<WireRepositoriesResponse>
  /** T87：添加仓库（引擎先读取索引校验，再保存）。 */
  addExtensionRepository(url: string): Promise<WireRepositoryMutationResponse>
  /** T87：启用/停用仓库；停用后扩展列表不再读取它。 */
  setExtensionRepositoryEnabled(url: string, enabled: boolean): Promise<WireRepositoryMutationResponse>
  /** T87：删除仓库（已安装扩展保留）。 */
  removeExtensionRepository(url: string): Promise<WireRepositoryMutationResponse>
  /** T87：所有启用仓库的合并目录；单仓库失败如实报告。 */
  extensionRepositoryCatalog(): Promise<WireRepositoriesExtensionsResponse>
  /** T72：对多部作品执行同一操作（移出书架 / 标记已读 / 加分类…）。 */
  libraryBatchAction(
    keys: string[],
    action: LibraryBatchAction,
    categoryId?: number,
  ): Promise<WireLibraryBatchResponse>
  /** T52：全部已安装扩展源。 */
  sources(): Promise<SourceSummary[]>
  /** T52：单个源的扩展元数据。 */
  sourceDetail(sourceId: string): Promise<SourceDetail>
  /** T52：扩展设置界面（配置界面）。 */
  sourcePreferences(sourceId: string): Promise<SourcePreferences>
  /** T52：筛选树。 */
  sourceFilters(sourceId: string): Promise<SourceFilters>
  /** T53：源内浏览分页（order 缺省 popular）。 */
  sourceBrowse(sourceId: string, order?: BrowseOrder, page?: number): Promise<WireMangaPage>
  /** T53：源内搜索分页（空关键词引擎会 400，调用方应先挡掉）。 */
  sourceSearch(sourceId: string, query: string, page?: number): Promise<WireMangaPage>
  /** T53：详情 + 章节 + 阅读进度。未知源 → 404 source_not_found；源侧失败 → 502 catalogue_error。 */
  mangaDetails(sourceId: string, mangaUrl: string): Promise<WireMangaDetails>
  /** T55：一章的页列表 + 已落库的阅读位置（`progress=null` = 数据库还没有这一章的行）。 */
  readerPages(sourceId: string, mangaUrl: string, chapterUrl: string): Promise<WireReaderPagesResponse>
  /** T55：把当前页写进引擎数据库；`saved=false` 时调用方必须如实展示「未写入」。 */
  saveReaderProgress(input: ReaderProgressInput): Promise<WireReaderProgressResponse>
  /**
   * T79：把这部作品的阅读模式写进 `mangas.viewer`（按作品生效，全局默认不受影响）。
   * `saved=false` 表示这部作品还没有数据库行（未打开过详情），什么都没写。
   */
  saveReaderMode(input: { sourceId: string; mangaUrl: string; mode: string }): Promise<WireReaderModeResponse>
  /** T53：加入书架（幂等；已在书架时 added=false / alreadyInLibrary=true）。 */
  addToLibrary(sourceId: string, mangaUrl: string): Promise<WireLibraryAddResponse>
  /** T53：移出书架；key = `<sourceId>/<url>`（未编码的原始值，内部整体 encode）。 */
  removeFromLibrary(key: string): Promise<WireLibraryRemoveResponse>
  /** T70：下载队列 + 已下载聚合（磁盘占用来自引擎实测）。 */
  downloads(): Promise<WireDownloadsResponse>
  /** T70：一部作品里已完整下载（可离线阅读）的章节 URL。 */
  downloadStatus(sourceId: string, mangaUrl: string): Promise<{ chapterUrls: string[] }>
  /** T70：把一章加入下载队列；已下载/已排队时 queued=false。 */
  enqueueDownload(
    sourceId: string,
    mangaUrl: string,
    chapterUrl: string,
  ): Promise<WireDownloadEnqueueResponse>
  /** T70：暂停、继续、取消、重试、删除（逐章或整队）。 */
  downloadAction(action: DownloadAction, chapterId?: number): Promise<WireDownloadsResponse>
  /** T57：阅读历史（每部漫画一行，按最近阅读倒序）。 */
  history(page?: number, pageSize?: number): Promise<WireHistoryPage>
  /** T57：删一条历史（只清 last_read，章节进度保留）。 */
  deleteHistory(id: number): Promise<{ deleted: boolean; id: number; remaining: number }>
  /** T57：清空历史。 */
  clearHistory(): Promise<{ cleared: boolean; removed: number; remaining: number }>
  /** T57：书架更新列表（每部漫画最新章节时间 / 未读数）。 */
  updates(page?: number, pageSize?: number): Promise<WireUpdatesPage>
  /** T57：手动检查更新（无请求体）；返回真实的检查 totals。 */
  checkUpdates(): Promise<WireUpdateCheck>
  /** T57：更新失败列表。 */
  updateErrors(page?: number, pageSize?: number): Promise<WireUpdateErrorsPage>
  /** T57：忽略一条更新失败。 */
  deleteUpdateError(errorId: number): Promise<{ deleted: boolean; errorId: number; remaining: number }>
  /** T57：清空更新失败列表。 */
  clearUpdateErrors(): Promise<{ cleared: boolean; removed: number; remaining: number }>
  /** T57：分类列表（含默认分类与每类作品数）。 */
  categories(): Promise<WireCategoriesResponse>
  /** T57：新建分类；重名 → 409 category_duplicate_name。 */
  createCategory(name: string): Promise<{ created: boolean; category: WireCategory }>
  /** T57：分类改名。 */
  renameCategory(id: number, name: string): Promise<{ renamed: boolean; category: WireCategory }>
  /** T57：删除分类（deleteManga=true 时同时移出书架）。 */
  deleteCategory(id: number, deleteManga: boolean): Promise<{ deleted: boolean; id: number; deleteManga: boolean }>
  /** T57：一部书架作品当前属于哪些分类（id 集合；用于归属管理的回读）。 */
  libraryCategories(key: string): Promise<WireLibraryCategoriesResponse>
  /** T57：把作品加入/移出/替换分类（mode 缺省 replace；add/remove 时 categoryIds 不能为空）。 */
  setLibraryCategories(
    key: string,
    categoryIds: number[],
    mode?: 'replace' | 'add' | 'remove',
  ): Promise<WireLibraryCategoriesUpdateResponse>
  /** T57：排序标签列表（按 index 升序，就是库内顺序）。 */
  sortTags(): Promise<WireSortTagsResponse>
  /** T57：新建排序标签（重名 → 409 sort_tag_duplicate_name）。 */
  createSortTag(name: string): Promise<WireSortTagMutation>
  /** T57：上移/下移一位；响应带移动后的完整顺序（回读事实）。 */
  moveSortTag(name: string, up: boolean): Promise<WireSortTagMoveResponse>
  /** T57：删除排序标签。 */
  deleteSortTag(name: string): Promise<{ deleted: boolean; name: string }>
  /** T57：统计快照（全部是 SQL 聚合的真实数字）。 */
  statistics(): Promise<WireStatistics>
  /** T57：全量设置快照 + 定时更新状态 + 取值范围。 */
  settings(): Promise<WireSettingsResponse>
  /** T57：部分写设置；响应是写入后的回读快照。 */
  updateSettings(patch: SettingsPatch): Promise<WireSettingsResponse>
  /** T57：数据/日志/下载/缓存目录与实测大小。 */
  storageUsage(): Promise<WireStorageUsage>
  /** T57：已安装扩展清单 + 扩展目录。 */
  extensions(): Promise<WireExtensionsResponse>
  /** T60：安装 .apk/.jar（路径来自原生文件对话框，引擎自己解析/校验/热加载）。 */
  installExtension(path: string): Promise<WireExtensionInstallResponse>
  /** T60：按包名卸载（宿主删除 jar 并热重载；removedSources 是卸载前它提供的源）。 */
  uninstallExtension(packageName: string): Promise<WireExtensionUninstallResponse>
  /** T60：扩展设置界面（与 `GET /api/sources/{id}/preferences` 同构，写端点只有扩展侧这一个）。 */
  extensionPreferences(sourceId: string): Promise<SourcePreferences>
  /** T60：写一条扩展设置；响应里的 preferences 为刷新后的界面（回读事实的一部分）。 */
  setExtensionPreference(input: ExtensionPreferenceInput): Promise<WireExtensionPreferenceUpdate>
  /** T57：导出备份到指定绝对路径（JSON-in-zip）。 */
  exportBackup(path: string): Promise<WireBackupExport>
  /** T57：导入备份（merge 保留现有行 / overwrite 先清空）。 */
  importBackup(path: string, mode: 'merge' | 'overwrite'): Promise<WireBackupImport>
  /** 引擎健康信息（免鉴权的真实接口，关于页的版本/pid 来源）。 */
  health(): Promise<WireHealth>
  imageUrl(path: string | null | undefined): string | null
}

/**
 * 只有 ready 且拿到 port/token 时才创建客户端；否则返回 null，
 * UI 显示「引擎未就绪/已断开」而不是拿 undefined 去 fetch。
 */
export function createEngineClient(info: EngineInfo): EngineClient | null {
  if (info.status !== 'ready' || !info.baseUrl || !info.token) return null
  const baseUrl = info.baseUrl.replace(/\/+$/, '')
  const token = info.token

  const imageUrl = (path: string | null | undefined): string | null => {
    if (!path) return null
    const separator = path.includes('?') ? '&' : '?'
    return `${baseUrl}${path}${separator}token=${encodeURIComponent(token)}`
  }

  async function request<T>(
    path: string,
    init: { method?: string; body?: unknown } = {},
  ): Promise<T> {
    const headers: Record<string, string> = { Authorization: `Bearer ${token}` }
    if (init.body !== undefined) headers['Content-Type'] = 'application/json'

    let response: Response
    try {
      response = await fetch(`${baseUrl}${path}`, {
        method: init.method ?? 'GET',
        headers,
        body: init.body === undefined ? undefined : JSON.stringify(init.body),
        cache: 'no-store',
      })
    } catch (error) {
      const detail = error instanceof Error ? error.message : String(error)
      throw new EngineApiError(0, 'network_error', `无法连接本地引擎：${detail}`)
    }

    const text = await response.text()
    let body: unknown = null
    try {
      body = text ? JSON.parse(text) : null
    } catch {
      body = null
    }
    if (!response.ok) {
      const shape = body as { code?: unknown; message?: unknown } | null
      const code = typeof shape?.code === 'string' ? shape.code : `http_${response.status}`
      const message =
        typeof shape?.message === 'string' && shape.message
          ? shape.message
          : `引擎返回 HTTP ${response.status}`
      throw new EngineApiError(response.status, code, message)
    }
    return body as T
  }

  return {
    baseUrl,
    version: info.version,
    host: info.host,
    imageUrl,
    async sources(): Promise<SourceSummary[]> {
      const response = await request<WireSourcesResponse>('/api/sources')
      return (response.sources ?? []).map((source) => ({
        id: source.id,
        name: source.name,
        lang: source.lang,
        extension: source.extension,
        supportsLatest: Boolean(source.supportsLatest),
        iconUrl: source.iconUrl ?? null,
      }))
    },
    globalSearch: (query: string, page = 1): Promise<WireGlobalSearchResponse> =>
      request<WireGlobalSearchResponse>(`/api/search?q=${encodeURIComponent(query)}&page=${page}`),
    sourceDetail: (sourceId: string): Promise<SourceDetail> =>
      request<SourceDetail>(`/api/sources/${encodeURIComponent(sourceId)}`),
    sourcePreferences: (sourceId: string): Promise<SourcePreferences> =>
      request<SourcePreferences>(`/api/sources/${encodeURIComponent(sourceId)}/preferences`),
    sourceFilters: (sourceId: string): Promise<SourceFilters> =>
      request<SourceFilters>(`/api/sources/${encodeURIComponent(sourceId)}/filters`),
    sourceBrowse: (sourceId: string, order: BrowseOrder = 'popular', page = 1): Promise<WireMangaPage> =>
      request<WireMangaPage>(
        `/api/sources/${encodeURIComponent(sourceId)}/browse?order=${order}&page=${page}`,
      ),
    sourceSearch: (sourceId: string, query: string, page = 1): Promise<WireMangaPage> =>
      request<WireMangaPage>(
        `/api/sources/${encodeURIComponent(sourceId)}/search?q=${encodeURIComponent(query)}&page=${page}`,
      ),
    mangaDetails: (sourceId: string, mangaUrl: string): Promise<WireMangaDetails> =>
      request<WireMangaDetails>(
        `/api/manga?source=${encodeURIComponent(sourceId)}&url=${encodeURIComponent(mangaUrl)}`,
      ),
    readerPages: (
      sourceId: string,
      mangaUrl: string,
      chapterUrl: string,
    ): Promise<WireReaderPagesResponse> =>
      request<WireReaderPagesResponse>(
        `/api/reader/pages?source=${encodeURIComponent(sourceId)}` +
          `&manga=${encodeURIComponent(mangaUrl)}&chapter=${encodeURIComponent(chapterUrl)}`,
      ),
    saveReaderProgress: (input: ReaderProgressInput): Promise<WireReaderProgressResponse> =>
      request<WireReaderProgressResponse>('/api/reader/progress', {
        method: 'PUT',
        body: input,
      }),
    saveReaderMode: (input: { sourceId: string; mangaUrl: string; mode: string }): Promise<WireReaderModeResponse> =>
      request<WireReaderModeResponse>('/api/reader/mode', {
        method: 'PUT',
        body: input,
      }),
    addToLibrary: (sourceId: string, mangaUrl: string): Promise<WireLibraryAddResponse> =>
      request<WireLibraryAddResponse>('/api/library', {
        method: 'POST',
        body: { sourceId, url: mangaUrl },
      }),
    removeFromLibrary: (key: string): Promise<WireLibraryRemoveResponse> =>
      request<WireLibraryRemoveResponse>(`/api/library/${encodeURIComponent(key)}`, {
        method: 'DELETE',
      }),
    localSource: (): Promise<WireLocalSource> => request<WireLocalSource>('/api/local-source'),
    extensionRepository: (url?: string): Promise<WireRepositoryResponse> =>
      request<WireRepositoryResponse>(
        url && url.trim() ? `/api/extensions/repository?url=${encodeURIComponent(url.trim())}` : '/api/extensions/repository',
      ),
    installFromRepository: (url: string): Promise<WireExtensionInstallResponse> =>
      request<WireExtensionInstallResponse>('/api/extensions/repository/install', { method: 'POST', body: { url } }),
    extensionRepositories: (): Promise<WireRepositoriesResponse> =>
      request<WireRepositoriesResponse>('/api/extensions/repositories'),
    addExtensionRepository: (url: string): Promise<WireRepositoryMutationResponse> =>
      request<WireRepositoryMutationResponse>('/api/extensions/repositories', {
        method: 'POST',
        body: { url },
      }),
    setExtensionRepositoryEnabled: (url: string, enabled: boolean): Promise<WireRepositoryMutationResponse> =>
      request<WireRepositoryMutationResponse>('/api/extensions/repositories', {
        method: 'PUT',
        body: { url, enabled },
      }),
    removeExtensionRepository: (url: string): Promise<WireRepositoryMutationResponse> =>
      request<WireRepositoryMutationResponse>(`/api/extensions/repositories?url=${encodeURIComponent(url)}`, {
        method: 'DELETE',
      }),
    extensionRepositoryCatalog: (): Promise<WireRepositoriesExtensionsResponse> =>
      request<WireRepositoriesExtensionsResponse>('/api/extensions/repositories/extensions'),
    libraryBatchAction: (keys: string[], action: LibraryBatchAction, categoryId?: number) =>
      request<WireLibraryBatchResponse>('/api/library/actions', {
        method: 'POST',
        body: categoryId === undefined ? { keys, action } : { keys, action, categoryId },
      }),
    history: (page = 1, pageSize = 50): Promise<WireHistoryPage> =>
      request<WireHistoryPage>(`/api/history?page=${page}&pageSize=${pageSize}`),
    downloads: () => request<WireDownloadsResponse>('/api/downloads'),
    downloadStatus: (sourceId: string, mangaUrl: string) =>
      request<{ chapterUrls: string[] }>(
        `/api/downloads/status?source=${encodeURIComponent(sourceId)}&manga=${encodeURIComponent(mangaUrl)}`,
      ),
    enqueueDownload: (sourceId: string, mangaUrl: string, chapterUrl: string) =>
      request<WireDownloadEnqueueResponse>('/api/downloads', {
        method: 'POST',
        body: { sourceId, mangaUrl, chapterUrl },
      }),
    downloadAction: (action: DownloadAction, chapterId?: number) =>
      request<WireDownloadsResponse>('/api/downloads/actions', {
        method: 'POST',
        body: chapterId === undefined ? { action } : { action, chapterId },
      }),
    deleteHistory: (id: number) =>
      request<{ deleted: boolean; id: number; remaining: number }>(`/api/history/${id}`, {
        method: 'DELETE',
      }),
    clearHistory: () =>
      request<{ cleared: boolean; removed: number; remaining: number }>('/api/history', {
        method: 'DELETE',
      }),
    updates: (page = 1, pageSize = 50): Promise<WireUpdatesPage> =>
      request<WireUpdatesPage>(`/api/updates?page=${page}&pageSize=${pageSize}`),
    checkUpdates: () => request<WireUpdateCheck>('/api/updates/check', { method: 'POST' }),
    updateErrors: (page = 1, pageSize = 50): Promise<WireUpdateErrorsPage> =>
      request<WireUpdateErrorsPage>(`/api/updates/errors?page=${page}&pageSize=${pageSize}`),
    deleteUpdateError: (errorId: number) =>
      request<{ deleted: boolean; errorId: number; remaining: number }>(`/api/updates/errors/${errorId}`, {
        method: 'DELETE',
      }),
    clearUpdateErrors: () =>
      request<{ cleared: boolean; removed: number; remaining: number }>('/api/updates/errors', {
        method: 'DELETE',
      }),
    categories: () => request<WireCategoriesResponse>('/api/categories'),
    createCategory: (name: string) =>
      request<{ created: boolean; category: WireCategory }>('/api/categories', {
        method: 'POST',
        body: { name },
      }),
    renameCategory: (id: number, name: string) =>
      request<{ renamed: boolean; category: WireCategory }>(`/api/categories/${id}`, {
        method: 'PATCH',
        body: { name },
      }),
    deleteCategory: (id: number, deleteManga: boolean) =>
      request<{ deleted: boolean; id: number; deleteManga: boolean }>(
        `/api/categories/${id}?deleteManga=${deleteManga ? 'true' : 'false'}`,
        { method: 'DELETE' },
      ),
    libraryCategories: (key: string): Promise<WireLibraryCategoriesResponse> =>
      request<WireLibraryCategoriesResponse>(`/api/library/${encodeURIComponent(key)}/categories`),
    setLibraryCategories: (
      key: string,
      categoryIds: number[],
      mode: 'replace' | 'add' | 'remove' = 'replace',
    ): Promise<WireLibraryCategoriesUpdateResponse> =>
      request<WireLibraryCategoriesUpdateResponse>(
        `/api/library/${encodeURIComponent(key)}/categories`,
        { method: 'POST', body: { categoryIds, mode } },
      ),
    sortTags: () => request<WireSortTagsResponse>('/api/sort-tags'),
    createSortTag: (name: string) =>
      request<WireSortTagMutation>('/api/sort-tags', { method: 'POST', body: { name } }),
    moveSortTag: (name: string, up: boolean) =>
      request<WireSortTagMoveResponse>(`/api/sort-tags/${encodeURIComponent(name)}`, {
        method: 'PATCH',
        body: { up },
      }),
    deleteSortTag: (name: string) =>
      request<{ deleted: boolean; name: string }>(`/api/sort-tags/${encodeURIComponent(name)}`, {
        method: 'DELETE',
      }),
    statistics: () => request<WireStatistics>('/api/statistics'),
    settings: () => request<WireSettingsResponse>('/api/settings'),
    updateSettings: (patch: SettingsPatch) =>
      request<WireSettingsResponse>('/api/settings', { method: 'PUT', body: patch }),
    storageUsage: () => request<WireStorageUsage>('/api/storage/usage'),
    extensions: () => request<WireExtensionsResponse>('/api/extensions'),
    installExtension: (path: string) =>
      request<WireExtensionInstallResponse>('/api/extensions/install', {
        method: 'POST',
        body: { path },
      }),
    uninstallExtension: (packageName: string) =>
      request<WireExtensionUninstallResponse>(
        `/api/extensions/${encodeURIComponent(packageName)}`,
        { method: 'DELETE' },
      ),
    extensionPreferences: (sourceId: string): Promise<SourcePreferences> =>
      request<SourcePreferences>(
        `/api/extensions/preferences?source=${encodeURIComponent(sourceId)}`,
      ),
    setExtensionPreference: (input: ExtensionPreferenceInput) =>
      request<WireExtensionPreferenceUpdate>('/api/extensions/preferences', {
        method: 'PUT',
        body: input,
      }),
    exportBackup: (path: string) =>
      request<WireBackupExport>('/api/backup/export', { method: 'POST', body: { path } }),
    importBackup: (path: string, mode: 'merge' | 'overwrite') =>
      request<WireBackupImport>('/api/backup/import', { method: 'POST', body: { path, mode } }),
    health: () => request<WireHealth>('/health'),
    async library(): Promise<LibraryData> {
      const [library, sourcesResponse] = await Promise.all([
        request<WireLibraryResponse>('/api/library'),
        request<WireSourcesResponse>('/api/sources'),
      ])
      const sources = sourcesResponse.sources ?? []
      const byId = new Map(sources.map((source) => [source.id, source]))
      const entries = (library.entries ?? []).map((wire) => toMangaEntry(wire, (id) => byId.get(id), imageUrl))
      return {
        entries,
        total: library.total ?? entries.length,
        unreadTotal: library.unreadTotal ?? entries.reduce((sum, entry) => sum + entry.unread, 0),
        sources: sources.map((source) => ({
          id: source.id,
          name: source.name,
          lang: source.lang,
          extension: source.extension,
        })),
        engine: { baseUrl, version: info.version, host: info.host },
      }
    },
  }
}

/** 源查找：book shelf 用 Map，源内浏览用单源兜底（同一形状，不另造一套）。 */
export type SourceLookup = (sourceId: string) => Pick<WireSource, 'id' | 'name' | 'lang'> | undefined

/** wire → UI 视图模型；所有字段都有诚实兜底，不把 null 变成「未知」以外的假数据。 */
export function toMangaEntry(
  wire: WireManga,
  lookup: SourceLookup,
  imageUrl: (path: string | null | undefined) => string | null,
): MangaEntry {
  const source = lookup(wire.sourceId)
  const id = wire.key && wire.key.length > 0 ? wire.key : `${wire.sourceId}/${wire.url}`
  const author = wire.author && wire.author.trim() ? wire.author : '未知作者'
  const description = wire.description && wire.description.trim() ? wire.description : '（引擎没有提供简介）'
  const dataCover = wire.thumbnailUrl && wire.thumbnailUrl.startsWith('data:') ? wire.thumbnailUrl : null

  return {
    id,
    sourceId: wire.sourceId,
    url: wire.url,
    title: wire.title,
    author,
    synopsis: description,
    sourceName: source ? source.name : `来源 ${wire.sourceId}`,
    lang: source ? langBadge(source.lang) : null,
    status: statusLabel(wire.status),
    totalChapters: Math.max(0, wire.chapterCount ?? 0),
    chapterCountKnown: wire.chapterCount != null,
    unread: Math.max(0, wire.unreadCount ?? 0),
    updatedAt: Number.isFinite(wire.lastUpdate) ? wire.lastUpdate : 0,
    dateAdded: Number.isFinite(wire.dateAdded) ? wire.dateAdded : 0,
    hue: hueForId(id),
    local: Boolean(wire.isLocal),
    inLibrary: Boolean(wire.inLibrary),
    downloadCount: Math.max(0, wire.downloadCount ?? 0),
    genres: Array.isArray(wire.genres) ? wire.genres : [],
    categories: Array.isArray(wire.categories) ? wire.categories : [],
    coverUrl: wire.coverPath ? imageUrl(wire.coverPath) : dataCover,
  }
}

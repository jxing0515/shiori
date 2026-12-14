export type Route = 'library' | 'updates' | 'history' | 'browse' | 'more'
export type ViewMode = 'grid' | 'list'
/** 书架排序维度（T61）定义在 lib/librarySort.ts；这里只转出，避免两处枚举漂移。 */
export type { SortMode } from './lib/librarySort'

/**
 * 「更多」hub 的 9 个入口（T58）。更新 / 历史同时也是 rail 的一级入口，
 * 它们的页面组件是同一个（UpdatesScreen / HistoryScreen）。
 */
export type MoreEntryId =
  | 'updates'
  | 'history'
  | 'categories'
  | 'statistics'
  | 'downloads'
  | 'extensions'
  | 'storage'
  | 'settings'
  | 'about'

/** 主进程发给渲染进程的命令（原生菜单 / 右键菜单 / 快捷键） */
export type ShellCommand =
  | { type: 'navigate'; route: Route }
  | { type: 'view'; view: ViewMode }
  | { type: 'checklist' }
  | { type: 'details'; id: string }
  | { type: 'read'; id: string }
  | { type: 'open-source'; id: string }
  | { type: 'refresh' }
  | { type: 'toast'; text: string }

export interface ContextMenuRequest {
  target: 'manga' | 'background'
  id?: string | null
  title?: string
  /** 触发点在 viewport 里的 CSS px 坐标；主进程换算成屏幕坐标后定位原生菜单 */
  clientX?: number
  clientY?: number
}

export interface AppInfo {
  productName: string
  version: string
  versions: { electron: string; chromium: string; node: string }
  userData: string
  frame: boolean
}

// ---------------------------------------------------------------------------
// 引擎（阶段 2-B）
//
// 这些字段来自 desktop-shell/preload.js 的 `window.shiori.engine.info()`；
// 端口/token 来自 JVM 的 stdout 握手行，主进程不生成、不猜测。
// ---------------------------------------------------------------------------

export type EngineStatus = 'idle' | 'starting' | 'ready' | 'crashed' | 'failed' | 'stopping'

export interface EngineErrorInfo {
  message: string
  stderrTail?: string[]
  exitCode?: number | null
  signal?: string | null
}

export interface EngineInfo {
  status: EngineStatus
  port: number | null
  baseUrl: string | null
  /** 只在 status === 'ready' 时存在；引擎断开后主进程会清掉 */
  token: string | null
  apiVersion: number | null
  version: string | null
  pid: number | null
  /** 宿主模式：native（真实扩展宿主）/ fixture（离线夹具）；旧版本可能是 real。 */
  host: string | null
  /** T52：native 模式下引擎实际使用的 host-dist 目录（只读展示）。 */
  hostDist?: string | null
  dataDir?: string | null
  error: EngineErrorInfo | null
}

export interface EngineRestartResult {
  accepted: boolean
  status?: EngineStatus
  reason?: string
}

export interface EngineBridge {
  info(): Promise<EngineInfo>
  restart(): Promise<EngineRestartResult>
  onState(callback: (info: EngineInfo) => void): () => void
}

/** preload 通过 contextBridge 暴露的窄接口；浏览器预览里不存在 */
export interface ShioriApi {
  versions: { electron: string; chromium: string; node: string }
  engine: EngineBridge
  showContextMenu(request: ContextMenuRequest): Promise<void>
  onCommand(callback: (command: ShellCommand) => void): () => void
  copyText(text: string): Promise<void>
  openExternal(url: string): Promise<boolean>
  appInfo(): Promise<AppInfo>
  /** 打开应用自己的文件夹（只接受这三个名字，主进程解析路径）。 */
  openFolder(target: 'data' | 'logs' | 'extensions' | 'local'): Promise<{ ok: boolean; reason?: string }>
  /**
   * T60：原生「打开文件」对话框，只能选扩展包（.apk/.jar）。
   * 返回的 `path` 是用户在真实对话框里选中的绝对路径；取消时 `canceled=true`、`path=null`。
   */
  pickExtensionPackage(): Promise<PickedPackage>
  /**
   * T62：备份导出的原生「保存文件」对话框（过滤器写死 .zip）。
   * 路径由用户在真实对话框里决定；取消时 `canceled=true`、`path=null`。
   */
  pickBackupSaveTarget(): Promise<PickedBackupTarget>
  /** T62：备份导入的原生「打开文件」对话框（.zip / .tachibk）。 */
  pickBackupFile(): Promise<PickedBackupTarget>
  /**
   * T62：只读解析备份文件（导入前预览）。主进程只接受本次会话里由原生对话框返回过的路径；
   * 返回 `{ ok:false, code }` 表示文件不是可识别的备份（不是渲染层异常）。
   */
  inspectBackup(path: string): Promise<BackupPreview>
  /** T62：缓存读数（引擎缓存目录来自引擎 dataDir；外壳 HTTP 缓存由主进程实测）。 */
  cacheInfo(): Promise<ShellCacheInfo>
  /** T62：清理缓存（引擎 cache 目录 + 外壳 HTTP 缓存）；无参数，返回清理前后实测。 */
  clearCache(): Promise<CacheClearResult>
}

/** 原生文件对话框的返回值（preload 白名单方法唯一形状）。 */
export interface PickedPackage {
  canceled: boolean
  path: string | null
  fileName: string | null
}

/** T62：与 PickedPackage 同形状（保存 / 打开两个对话框都用它）。 */
export type PickedBackupTarget = PickedPackage

/** 备份里的条目计数；`null` 表示这种格式不携带该段（官方 .tachibk 没有偏好/编辑）。 */
export interface BackupEntityCounts {
  mangas: number
  chapters: number
  categories: number
  categoryLinks: number | null
  history: number
  metadataEdits: number | null
  preferences: number | null
}

/** 预览里的一部备份作品（身份字段 + 章节/分类数量，用于和当前书架比对）。 */
export interface BackupPreviewManga {
  source: string
  url: string
  title: string
  chapterCount: number
  categories: string[]
  hasEdit: boolean
}

/** 导入前预览（成功）：备份内容 + 与当前库比对所需的作品身份。 */
export interface BackupPreviewOk {
  ok: true
  /** `shiori` = 本应用的 JSON zip；`tachibk` = 官方 Komikku gzip+protobuf。 */
  kind: 'shiori' | 'tachibk'
  path: string
  fileName: string
  bytes: number
  modifiedIso: string
  format: 'shiori-backup' | 'komikku-tachibk'
  schemaVersion: number | null
  supportedSchemaVersion: number
  appVersion: string | null
  databaseSchemaVersion: number | null
  createdAtIso: string | null
  counts: BackupEntityCounts
  mangas: BackupPreviewManga[]
  mangasTruncated: boolean
  categoryNames: string[]
  preferenceKeys: string[]
  entries: { name: string; bytes: number }[]
  warnings: string[]
}

export interface BackupPreviewFailure {
  ok: false
  code: string
  message: string
}

export type BackupPreview = BackupPreviewOk | BackupPreviewFailure

/** T62：缓存读数（主进程实测）。 */
export interface ShellCacheInfo {
  ok: boolean
  engineReady: boolean
  engineCacheDirectory: string | null
  shellCacheDirectory: string
  shellCacheBytes: number
  shellCacheFiles: number
}

export interface CacheClearPart {
  beforeBytes: number
  afterBytes: number
  freedBytes: number
  filesBefore?: number
  filesAfter?: number
  removedFiles?: number
  failed?: string[]
}

/** T62：清理缓存的结果：两侧各给清理前后实测，失败项如实列出。 */
export interface CacheClearResult {
  ok: boolean
  code?: string
  message?: string
  at?: number
  engineCacheDirectory?: string
  engine?: CacheClearPart
  shell?: CacheClearPart & { cacheDirectory: string; error: string | null }
}

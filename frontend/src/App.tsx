import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import type { MouseEvent as ReactMouseEvent } from 'react'
import { Rail } from './components/Rail'
import { Icon } from './components/Icon'
import type { IconName } from './components/Icon'
import { TopBar } from './components/TopBar'
import { LibraryControls } from './components/LibraryControls'
import { LibraryToolbar } from './components/LibraryToolbar'
import { LibraryView } from './components/LibraryView'
import { ShelfActionMenu } from './components/ShelfActionMenu'
import { ShelfBookmark } from './components/ShelfBookmark'
import { chooseReadingTarget } from './components/detailReading'
import { classifyShelf } from './lib/libraryMembership'
import { ScrollArea } from './components/ScrollArea'
import { ShellOverlay } from './components/ShellOverlay'
import { SourceCatalogue } from './components/SourceCatalogue'
import { SourcePage } from './components/SourcePage'
import type { SourceTab } from './components/SourcePage'
import { MangaDetailPage } from './components/MangaDetailPage'
import { ReaderScreen } from './components/ReaderScreen'
import { Toast } from './components/Toast'
import { MoreHub } from './components/MoreHub'
import { SettingsPage } from './components/SettingsPage'
import type { SettingsCategoryId } from './components/SettingsPage'
import { AboutPage } from './components/AboutPage'
import { UpdatesPage } from './components/UpdatesPage'
import { HistoryPage } from './components/HistoryPage'
import { CategoriesPage } from './components/CategoriesPage'
import { StatisticsPage } from './components/StatisticsPage'
import { DownloadsPage } from './components/DownloadsPage'
import { ExtensionsPage } from './components/ExtensionsPage'
import { DataStoragePage } from './components/DataStoragePage'
import { EngineBanner, EngineErrorView, LibraryEmpty, LibraryLoading } from './components/LibraryStates'
import type { MangaEntry } from './data/manga'
import { EngineApiError, createEngineClient } from './lib/engine'
import type {
  BrowseOrder,
  LibraryData,
  SettingsPatch,
  SourceSummary,
  WireCategory,
  WireChapter,
  WireManga,
  WireSettingsResponse,
  WireSortTag,
} from './lib/engine'
import { measureLayout } from './lib/layout'
import { installProbe, removeProbe } from './lib/probe'
import {
  applyAppearance,
  applyDefaultAppearance,
  cardMarkersFrom,
  libraryColumnsFrom,
  readerImageScaleOrDefault,
  readerLayoutOrDefault,
  readerModeOrDefault,
  readerColorFilterModeOrDefault,
  readerThemeOrDefault,
  readerWebtoonScaleOrDefault,
} from './lib/settings'
import {
  SORT_LABELS,
  engineSortFor,
  readStoredCategoryFilter,
  readStoredSort,
  sortLibraryEntries,
  sortOptions,
  storeCategoryFilter,
  storeSort,
} from './lib/librarySort'
import type { CategoryFilter, SortMode } from './lib/librarySort'
import { openExternal, shellApi } from './lib/shell'
import type { EngineInfo, MoreEntryId, Route, ViewMode } from './types'

const ROUTE_TITLES: Record<Route, string> = {
  library: '书架',
  updates: '更新',
  history: '历史',
  browse: '源目录',
  more: '更多',
}

/** T91: 未接入页的空态图标（不再用单个汉字）。 */
const ROUTE_ICONS: Record<Route, IconName> = {
  library: 'library',
  updates: 'updates',
  history: 'history',
  browse: 'browse',
  more: 'more',
}

/** 「更多」子页的标题与 eyebrow（T58）。更新/历史在 ROUTE_TITLES 里。 */
const MORE_TITLES: Record<MoreEntryId, string> = {
  updates: '更新',
  history: '历史',
  categories: '分类',
  statistics: '统计',
  downloads: '下载',
  extensions: '扩展',
  storage: '数据与存储',
  settings: '设置',
  about: '关于 Shiori',
}

const VIEW_STORAGE_KEY = 'shiori.library.view'

function readStoredView(): ViewMode {
  try {
    return window.localStorage.getItem(VIEW_STORAGE_KEY) === 'list' ? 'list' : 'grid'
  } catch {
    return 'grid'
  }
}

/**
 * 页面状态机（T54）：
 *  - route：左侧 rail 的 5 个主入口（书架 / 更新 / 历史 / 源目录 / 更多）；
 *  - source：某个扩展源内的「浏览/搜索」页（从源目录点进去）；
 *  - detail：漫画详情页（从书架卡片、浏览网格、搜索结果都能进）。
 * 详情页记住来源，返回时回到进入它的那一页（书架或源页），而不是永远跳书架。
 */
type DetailOrigin = { kind: 'library' } | { kind: 'source'; source: SourceSummary }

/** 详情页状态：阅读器退出后要回到这张详情页（并重新取数读回已读标记）。 */
type DetailScreen = {
  kind: 'detail'
  sourceId: string
  url: string
  title: string
  sourceName: string
  origin: DetailOrigin
}

type Screen =
  | { kind: 'route' }
  | { kind: 'source'; source: SourceSummary }
  | DetailScreen
  | { kind: 'reader'; detail: DetailScreen; chapter: WireChapter }
  /** 「更多」hub 下的子页（T58）；更新/历史不在此列，它们是 rail 一级路由。 */
  | { kind: 'more'; entry: Exclude<MoreEntryId, 'updates' | 'history'>; returnRoute?: Route }

/**
 * 连接状态与数据状态分开：
 *  - connection 描述 JVM 引擎（握手 / 崩溃 / 重连）；
 *  - library 描述一次 GET /api/library（loading / ready / error）。
 * 两者分开才能在「引擎断开但书架数据已取到」时保留数据 + 顶部横幅，而不是整页清空。
 */
type Connection =
  | { kind: 'probing' }
  | { kind: 'ready'; info: EngineInfo }
  | { kind: 'starting'; info: EngineInfo | null }
  | { kind: 'down'; info: EngineInfo | null }
  | { kind: 'no-shell' }

type LibraryState =
  | { kind: 'loading' }
  | { kind: 'ready'; data: LibraryData }
  | { kind: 'error'; message: string; detail: string | null }

/** 分类清单（T61）：筛选 chips 与「管理分类」页共用同一份 `GET /api/categories`。 */
type CategoriesState =
  | { kind: 'loading' }
  | { kind: 'ready'; value: WireCategory[] }
  | { kind: 'error'; message: string; detail: string | null }

/** 排序标签（T61）：只有拿到 `GET /api/sort-tags` 的顺序后，标签排序才会出现在下拉里。 */
type TagsState =
  | { kind: 'loading' }
  | { kind: 'ready'; value: WireSortTag[] }
  | { kind: 'error'; message: string; detail: string | null }

/**
 * 书的分类归属（T61）。
 *
 * 为什么不直接用 `GET /api/library` 的 `categories` 名称：书架 DTO 里给的是分类**名字**，
 * 分类筛选与卡片标签需要的是分类 **id**。归属端点 `GET /api/library/{key}/categories` 直接读
 * `mangas_categories`，所以在书架加载后逐部回读一次 id 集合；评价分类筛选/卡片标签都用这份
 * 回读值。失败时回退到 wire 名称并标注。
 *
 * T65 之后 `GET /api/library` 读前会 refresh，分类名字本身也是请求时刻的值——
 * 逐部回读只是为了 id，不再是为了绕过「旧快照」。
 */
type MembershipState = {
  kind: 'idle' | 'loading' | 'ready'
  byKey: Record<string, number[]>
  error: string | null
}

/** 设置快照（T58）：与书架数据分开 —— 设置读不到时书架照常可用，反之亦然。 */
type SettingsState =
  | { kind: 'loading' }
  | { kind: 'ready'; value: WireSettingsResponse }
  | { kind: 'error'; message: string; detail: string | null }

function describeError(error: unknown): { message: string; detail: string | null } {
  if (error instanceof EngineApiError) {
    return { message: error.message, detail: `HTTP ${error.status} · ${error.code}` }
  }
  return { message: error instanceof Error ? error.message : String(error), detail: null }
}

function engineErrorDetail(info: EngineInfo | null): string[] {
  if (!info || !info.error) return []
  const lines: string[] = []
  const exitCode = info.error.exitCode
  if ((typeof exitCode === 'number' && Number.isFinite(exitCode)) || info.error.signal) {
    lines.push(
      `exit=${typeof exitCode === 'number' ? exitCode : '—'}${info.error.signal ? ` signal=${info.error.signal}` : ''}`,
    )
  }
  for (const line of info.error.stderrTail ?? []) lines.push(line)
  return lines
}

export default function App() {
  const [route, setRoute] = useState<Route>('library')
  const [screen, setScreen] = useState<Screen>({ kind: 'route' })
  const [view, setView] = useState<ViewMode>(readStoredView)
  // T61：排序维度与分类筛选是视图偏好（localStorage）；标签/分类归属本身来自引擎接口。
  const [sort, setSort] = useState<SortMode>(readStoredSort)
  const [categoryFilter, setCategoryFilter] = useState<CategoryFilter>(readStoredCategoryFilter)
  const [query, setQuery] = useState('')
  // T72: shelf multi-select. Keys are the same `entry.key` values the engine uses.
  const [selectMode, setSelectMode] = useState(false)
  const [selectedKeys, setSelectedKeys] = useState<Set<string>>(() => new Set())
  const [batchBusy, setBatchBusy] = useState<string | null>(null)
  const [batchConfirmRemove, setBatchConfirmRemove] = useState(false)
  const [batchCategoryId, setBatchCategoryId] = useState('')
  // T75: in-app per-manga actions (needs engine data, so not the native menu).
  const [actionEntry, setActionEntry] = useState<MangaEntry | null>(null)
  const [sourceTab, setSourceTab] = useState<SourceTab>('browse')
  const [browseOrder, setBrowseOrder] = useState<BrowseOrder>('popular')
  const [checklistOpen, setChecklistOpen] = useState(false)
  const [toast, setToast] = useState<{ text: string } | null>(null)
  const [connection, setConnection] = useState<Connection>({ kind: 'probing' })
  const [library, setLibrary] = useState<LibraryState>({ kind: 'loading' })
  const [categoriesState, setCategoriesState] = useState<CategoriesState>({ kind: 'loading' })
  const [tagsState, setTagsState] = useState<TagsState>({ kind: 'loading' })
  const [membership, setMembership] = useState<MembershipState>({ kind: 'idle', byKey: {}, error: null })
  const [settings, setSettings] = useState<SettingsState>({ kind: 'loading' })
  const [settingsCategory, setSettingsCategory] = useState<SettingsCategoryId>('appearance')
  const [reconnecting, setReconnecting] = useState(false)
  /** T61：写设置（排序/仅下载）后「请求 → GET 回读」的一行事实 */
  const [libraryReadback, setLibraryReadback] = useState<string | null>(null)
  const [downloadedBusy, setDownloadedBusy] = useState(false)

  const [openingBookmark, setOpeningBookmark] = useState(false)
  const readTicket = useRef(0)
  const returnFocus = useRef<{ catalogue: Element | null; detail: Element | null }>({ catalogue: null, detail: null })
  const previousScreen = useRef(screen.kind)
  const searchRef = useRef<HTMLInputElement>(null)
  const requestIdRef = useRef(0)
  const settingsRequestRef = useRef(0)
  const categoriesRequestRef = useRef(0)
  const tagsRequestRef = useRef(0)
  const membershipRequestRef = useRef(0)
  const libraryRef = useRef<LibraryState>({ kind: 'loading' })

  const notify = useCallback((text: string) => setToast({ text }), [])

  const toggleSelectMode = useCallback(() => {
    setSelectMode((active) => {
      if (active) setSelectedKeys(new Set())
      setBatchConfirmRemove(false)
      return !active
    })
  }, [])

  const toggleSelected = useCallback((key: string) => {
    setSelectedKeys((previous) => {
      const next = new Set(previous)
      if (next.has(key)) next.delete(key)
      else next.add(key)
      return next
    })
    setBatchConfirmRemove(false)
  }, [])

  useEffect(() => {
    libraryRef.current = library
  }, [library])

  useEffect(() => {
    try {
      window.localStorage.setItem(VIEW_STORAGE_KEY, view)
    } catch {
      /* file:// 下 localStorage 不可用时忽略：视图偏好不是关键数据 */
    }
  }, [view])

  // T61：持久化的分类筛选若指向一个已经删掉的分类，回到「全部」并说明原因。
  useEffect(() => {
    if (categoriesState.kind !== 'ready') return
    if (categoryFilter === 'all' || categoryFilter === 0) return
    if (categoriesState.value.some((category) => category.id === categoryFilter)) return
    setCategoryFilter('all')
    storeCategoryFilter('all')
    notify(`分类 ${categoryFilter} 已不存在，筛选回到「全部」`)
  }, [categoriesState, categoryFilter, notify])

  // T61：标签排序依赖 GET /api/sort-tags；标签被删空后回退到标题排序（并如实提示）。
  useEffect(() => {
    if (tagsState.kind !== 'ready') return
    if (sort !== 'tag' || tagsState.value.length > 0) return
    setSort('title')
    storeSort('title')
    notify('排序标签已为空，排序回退为「标题」')
  }, [notify, sort, tagsState])

  useEffect(() => {
    if (!toast) return
    const timer = window.setTimeout(() => setToast(null), 2800)
    return () => window.clearTimeout(timer)
  }, [toast])

  // -------------------------------------------------------------------------
  // 引擎数据：GET /api/library + /api/sources
  // -------------------------------------------------------------------------
  const loadLibrary = useCallback(
    async (info: EngineInfo, options: { announce?: boolean } = {}) => {
      const client = createEngineClient(info)
      if (!client) {
        setLibrary({
          kind: 'error',
          message: '引擎没有给出 port/token 握手信息，无法请求书架。',
          detail: null,
        })
        return
      }
      const requestId = ++requestIdRef.current
      setLibrary(previous => previous.kind === 'ready' ? previous : { kind: 'loading' })
      try {
        // 验收辅助：主进程的 SHIORI_PROBE=wire-loading 会在 URL 上带 wireProbeDelay，
        // 让真实 fetch 在途期间骨架屏保持可见（正常启动没有这个参数）。
        const probeDelayRaw = new URLSearchParams(window.location.search).get('wireProbeDelay')
        const probeDelay = probeDelayRaw ? Number.parseInt(probeDelayRaw, 10) : 0
        const pending = client.library()
        // 延迟期间若请求先失败，避免 unhandled rejection；真正的错误在下面的 await 处理。
        pending.catch(() => undefined)
        if (Number.isFinite(probeDelay) && probeDelay > 0) {
          await new Promise((resolve) => window.setTimeout(resolve, probeDelay))
        }
        const data = await pending
        if (requestId !== requestIdRef.current) return
        setLibrary({ kind: 'ready', data })
        if (options.announce) {
          notify(`书架已刷新：${data.total} 部作品，未读 ${data.unreadTotal} 话`)
        }
      } catch (error) {
        if (requestId !== requestIdRef.current) return
        const { message, detail } = describeError(error)
        if (libraryRef.current.kind === 'ready') notify(`书架刷新失败，已保留上次内容：${message}`)
        else setLibrary({ kind: 'error', message, detail })
      }
    },
    [notify],
  )

  /**
   * 设置快照：GET /api/settings。
   *  - 连接 ready 时取一次；设置页也可以自己触发重取；
   *  - 取不到时 `settings.kind='error'`，书架与阅读不受影响（阅读模式/主题回到默认值）；
   *  - 写入走设置页的 PUT，成功后由 `handleSettingsUpdated` 把回读快照放回这里，
   *    所以主题与「默认阅读模式」用的都是引擎里真实存着的值。
   */
  const loadSettings = useCallback(async (info: EngineInfo) => {
    const client = createEngineClient(info)
    if (!client) {
      setSettings({
        kind: 'error',
        message: '引擎没有给出 port/token 握手信息，无法读取设置。',
        detail: null,
      })
      return
    }
    const requestId = ++settingsRequestRef.current
    setSettings({ kind: 'loading' })
    try {
      const value = await client.settings()
      if (requestId !== settingsRequestRef.current) return
      setSettings({ kind: 'ready', value })
    } catch (error) {
      if (requestId !== settingsRequestRef.current) return
      const { message, detail } = describeError(error)
      setSettings({ kind: 'error', message, detail })
    }
  }, [])

  const handleSettingsUpdated = useCallback((next: WireSettingsResponse) => {
    setSettings({ kind: 'ready', value: next })
  }, [])

  /**
   * T79: 阅读器面板里改的全局偏好（页面布局 / 双页切分）走这里 —— 写引擎、再把回读快照放回
   * `settings`。这样同一会话里退出阅读器再打开，拿到的是新值，而不是挂载时的旧 props。
   */
  const patchEngineSettings = useCallback(async (patch: SettingsPatch) => {
    if (connection.kind !== 'ready') throw new Error('引擎未连接，设置没有写入。')
    const client = createEngineClient(connection.info)
    if (!client) throw new Error('引擎未连接，设置没有写入。')
    await client.updateSettings(patch)
    handleSettingsUpdated(await client.settings())
  }, [connection, handleSettingsUpdated])

  /**
   * 分类清单：`GET /api/categories`。
   * 书架的「分类 chips」需要它（名称 + 作品数），「管理分类」页自己也会再取一次；
   * 两处读同一个端点，不共享可变状态，避免页面之间互相覆盖。
   */
  const loadCategories = useCallback(async (info: EngineInfo) => {
    const client = createEngineClient(info)
    if (!client) {
      setCategoriesState({ kind: 'error', message: '引擎未就绪：没有 port/token 握手信息。', detail: null })
      return
    }
    const requestId = ++categoriesRequestRef.current
    setCategoriesState({ kind: 'loading' })
    try {
      const value = await client.categories()
      if (requestId !== categoriesRequestRef.current) return
      setCategoriesState({ kind: 'ready', value: value.categories })
    } catch (error) {
      if (requestId !== categoriesRequestRef.current) return
      const { message, detail } = describeError(error)
      setCategoriesState({ kind: 'error', message, detail })
    }
  }, [])

  /** 排序标签：`GET /api/sort-tags`（顺序即引擎偏好里的 index）。 */
  const loadSortTags = useCallback(async (info: EngineInfo) => {
    const client = createEngineClient(info)
    if (!client) {
      setTagsState({ kind: 'error', message: '引擎未就绪：没有 port/token 握手信息。', detail: null })
      return
    }
    const requestId = ++tagsRequestRef.current
    setTagsState({ kind: 'loading' })
    try {
      const value = await client.sortTags()
      if (requestId !== tagsRequestRef.current) return
      setTagsState({ kind: 'ready', value: value.tags })
    } catch (error) {
      if (requestId !== tagsRequestRef.current) return
      const { message, detail } = describeError(error)
      setTagsState({ kind: 'error', message, detail })
    }
  }, [])

  // The shelf already includes current category names. On large libraries, do not send
  // one HTTP request per title merely to draw the first screen. Query ids only for ambiguities.
  useEffect(() => {
    if (connection.kind !== 'ready' || library.kind !== 'ready' || categoriesState.kind !== 'ready') return
    const client = createEngineClient(connection.info)
    if (!client) return
    const ticket = ++membershipRequestRef.current
    const { byKey, unresolved } = classifyShelf(library.data.entries, categoriesState.value)
    let cursor = 0
    let error: string | null = null
    const publish = () => { if (ticket === membershipRequestRef.current) setMembership({ kind: 'ready', byKey, error }) }
    if (!unresolved.length) { publish(); return }
    setMembership({ kind: 'loading', byKey: {}, error: null })
    const worker = async () => {
      while (ticket === membershipRequestRef.current && cursor < unresolved.length) {
        const book = unresolved[cursor++]
        try { byKey[book.id] = (await client.libraryCategories(book.id)).categoryIds }
        catch (cause) { error ??= describeError(cause).message }
      }
    }
    void Promise.all(Array.from({ length: Math.min(6, unresolved.length) }, worker)).then(publish)
    return () => { ++membershipRequestRef.current }
  }, [connection, library, categoriesState])

  // 外观落到 <html>：主题模式 / 强调色预设 / 纯黑 / 强调色（来自 customThemeSeed）。
  useEffect(() => {
    if (settings.kind === 'ready') applyAppearance(settings.value.settings)
    else applyDefaultAppearance()
  }, [settings])

  // 「跟随系统」时监听系统的浅/深变化（桌面外壳把原生主题固定为深色，所以通常不触发）。
  useEffect(() => {
    if (settings.kind !== 'ready' || settings.value.settings.themeMode !== 'system') return
    const query = window.matchMedia('(prefers-color-scheme: light)')
    const handler = () => {
      if (settings.kind === 'ready') applyAppearance(settings.value.settings)
    }
    query.addEventListener('change', handler)
    return () => query.removeEventListener('change', handler)
  }, [settings])

  /**
   * 一次连接生命周期：先订阅状态事件，再主动问一次当前状态。
   *  - ready：建客户端取数；
   *  - crashed/failed：进入 down（已有数据保留，由横幅提示）；
   *  - starting：重连进行中；
   *  - 没有 preload：浏览器预览，明确报「请在外壳中运行」，不假装有数据。
   */
  useEffect(() => {
    const api = shellApi()
    if (!api) {
      setConnection({ kind: 'no-shell' })
      setLibrary({
        kind: 'error',
        message: '未在 Electron 外壳中运行：这个页面没有 preload 引擎接口，也没有 Node 权限。',
        detail: '请用 desktop-shell 的 npm start 打开 Shiori；浏览器预览不会读取真实书架。',
      })
      return
    }

    let alive = true
    const applyEngineInfo = (info: EngineInfo) => {
      if (!alive) return
      if (info.status === 'ready') {
        setConnection({ kind: 'ready', info })
        void loadLibrary(info)
        void loadSettings(info)
        void loadCategories(info)
        void loadSortTags(info)
        return
      }
      if (info.status === 'crashed' || info.status === 'failed') {
        setConnection({ kind: 'down', info })
        setLibrary((previous) => {
          if (previous.kind === 'ready') return previous // 保留已取到的书架，横幅提示
          return {
            kind: 'error',
            message: info.error?.message ?? '引擎不可用。',
            detail: engineErrorDetail(info).join('\n') || null,
          }
        })
        return
      }
      setConnection({ kind: 'starting', info })
    }

    const unsubscribe = api.engine.onState(applyEngineInfo)
    void api.engine
      .info()
      .then(applyEngineInfo)
      .catch((error: unknown) => {
        if (!alive) return
        const { message, detail } = describeError(error)
        setConnection({ kind: 'down', info: null })
        setLibrary({ kind: 'error', message: `无法读取引擎状态：${message}`, detail })
      })

    return () => {
      alive = false
      unsubscribe()
    }
  }, [loadCategories, loadLibrary, loadSettings, loadSortTags])

  /** 重连：主进程重拉 JVM + 重新握手，成功后重写 CSP 并重新加载本页。 */
  const reconnect = useCallback(async () => {
    const api = shellApi()
    if (!api) {
      notify('浏览器预览里没有引擎可重连：请在 Electron 外壳中运行')
      return
    }
    if (reconnecting) return
    setReconnecting(true)
    setConnection((previous) =>
      previous.kind === 'ready' || previous.kind === 'down' || previous.kind === 'starting'
        ? { kind: 'starting', info: previous.info }
        : previous,
    )
    try {
      const result = await api.engine.restart()
      if (!result.accepted) notify(result.reason ?? '重连请求未被接受')
    } catch (error) {
      notify(`重连失败：${error instanceof Error ? error.message : String(error)}`)
    } finally {
      setReconnecting(false)
    }
  }, [notify, reconnecting])

  const refreshLibrary = useCallback(() => {
    if (connection.kind === 'ready') {
      void loadLibrary(connection.info, { announce: true })
      return
    }
    void reconnect()
  }, [connection, loadLibrary, reconnect])

  /**
   * T72: one batch action for the current selection. The engine answers per-key; the toast reports
   * what actually applied instead of assuming every key succeeded.
   */
  const runBatch = useCallback(
    async (action: 'remove' | 'mark-read' | 'mark-unread' | 'category-add' | 'category-remove') => {
      if (connection.kind !== 'ready' || selectedKeys.size === 0) return
      const client = createEngineClient(connection.info)
      if (!client) return
      const categoryId = Number.parseInt(batchCategoryId, 10)
      if (action.startsWith('category-') && !Number.isFinite(categoryId)) {
        notify('先选择一个分类')
        return
      }
      setBatchBusy(action)
      try {
        const result = await client.libraryBatchAction(
          Array.from(selectedKeys),
          action,
          action.startsWith('category-') ? categoryId : undefined,
        )
        const parts = [`已处理 ${result.updated} 部`]
        if (result.skipped > 0) parts.push(`跳过 ${result.skipped} 部`)
        if (result.failures.length > 0) parts.push(`失败 ${result.failures.length} 部`)
        if (result.chaptersChanged > 0) parts.push(`章节变更 ${result.chaptersChanged} 话`)
        notify(parts.join(' · '))
        setSelectMode(false)
        setSelectedKeys(new Set())
        setBatchConfirmRemove(false)
        await loadLibrary(connection.info)
        await loadCategories(connection.info)
      } catch (error) {
        notify(`批量操作失败：${describeError(error).message}`)
      } finally {
        setBatchBusy(null)
      }
    },
    [batchCategoryId, connection, loadCategories, loadLibrary, notify, selectedKeys],
  )

  /** 详情页加入/移出书架后刷新书架（App 是书架数据的唯一持有者）。 */
  const handleLibraryChanged = useCallback(() => {
    if (connection.kind === 'ready') void loadLibrary(connection.info)
  }, [connection, loadLibrary])

  /**
   * 分类归属 / 分类增删改 / 排序标签变更后：书架（categories 字段）、分类清单、标签顺序
   * 都可能变，三份一起重取。分类页只负责写接口，不自己持有书架数据。
   */
  const handleTaxonomyChanged = useCallback(() => {
    if (connection.kind !== 'ready') return
    void loadLibrary(connection.info)
    void loadCategories(connection.info)
    void loadSortTags(connection.info)
  }, [connection, loadCategories, loadLibrary, loadSortTags])

  /**
   * T66：备份导入会新增作品/分类/归属。T65 之后服务端在导入成功后自己刷新书架快照、
   * `GET /api/library` 也读前 refresh，所以前端只需要**重取**一次书架与分类（不重启引擎）。
   */
  const handleBackupImported = useCallback(() => {
    if (connection.kind !== 'ready') return
    void loadLibrary(connection.info)
    void loadCategories(connection.info)
  }, [connection, loadCategories, loadLibrary])

  /**
   * T61：切换排序。
   *  - 选择本身是视图偏好（localStorage），立即可见；
   *  - 引擎支持的四个维度同时 `PUT /api/settings {librarySort}`，随后**再 GET 一次**
   *    用回读值写回读行（不把 PUT 的 200 当成功）；
   *  - 「标签顺序」不能写进引擎：`LibrarySortType` 没有 TAG_LIST（T57 §2.5），
   *    PUT 会 400，所以回读行如实写「视图排序」。
   */
  const handleSortChange = useCallback(
    async (next: SortMode) => {
      setSort(next)
      storeSort(next)
      const engineSort = engineSortFor(next)
      if (!engineSort) {
        setLibraryReadback(
          '排序选择=视图偏好（localStorage）· 标签顺序不写入引擎 librarySort（LibrarySortType 无 TAG_LIST）',
        )
        return
      }
      if (connection.kind !== 'ready') {
        setLibraryReadback(`排序选择=${next} 只保存在视图偏好：引擎未就绪，未写 librarySort`)
        return
      }
      const client = createEngineClient(connection.info)
      if (!client) return
      try {
        await client.updateSettings({ librarySort: engineSort })
        const snapshot = await client.settings()
        handleSettingsUpdated(snapshot)
        const read = snapshot.settings.librarySort
        setLibraryReadback(
          `PUT librarySort=${engineSort.type},${engineSort.ascending ? 'ASC' : 'DESC'} → ` +
            `GET 回读 ${read.type},${read.ascending ? 'ASC' : 'DESC'}`,
        )
        notify(`排序已更新：${SORT_LABELS[next]}`)
      } catch (error) {
        const { message, detail } = describeError(error)
        setLibraryReadback(`PUT librarySort 失败：${message}${detail ? `（${detail}）` : ''}`)
        notify(`排序保存失败：${message}`)
      }
    },
    [connection, handleSettingsUpdated, notify],
  )

  /** T61：分类筛选。视图偏好写 localStorage；分类归属本身来自 GET /api/library。 */
  const handleCategoryFilterChange = useCallback((next: CategoryFilter) => {
    setCategoryFilter(next)
    storeCategoryFilter(next)
    setLibraryReadback(null)
  }, [])

  /**
   * T61：仅显示已下载。
   *
   * 引擎设置 `libraryDownloadedOnly` 是真的（`PUT /api/settings` 写进偏好、重启仍在），
   * 但 engine-server 的 `GET /api/library` 不应用这个过滤（组合根没有调用
   * `LibraryStore.setDownloadedOnly`，与 Compose 侧不同）。所以这里：
   *  1. 先写引擎设置并 GET 回读；
   *  2. 再用条目自身的 `downloadCount`（引擎给的真实字段）在视图层过滤。
   */
  const handleDownloadedOnlyChange = useCallback(
    async (next: boolean) => {
      if (connection.kind !== 'ready') {
        notify('引擎未就绪，无法写 libraryDownloadedOnly')
        return
      }
      const client = createEngineClient(connection.info)
      if (!client) return
      setDownloadedBusy(true)
      try {
        await client.updateSettings({ libraryDownloadedOnly: next })
        const snapshot = await client.settings()
        handleSettingsUpdated(snapshot)
        const read = snapshot.settings.libraryDownloadedOnly
        setLibraryReadback(
          `PUT libraryDownloadedOnly=${next} → GET 回读 ${read}` +
            (read === next ? '（一致）' : '（不一致，界面按回读值渲染）'),
        )
        notify(read ? '仅显示已下载的作品' : '已显示全部作品')
      } catch (error) {
        const { message, detail } = describeError(error)
        setLibraryReadback(`PUT libraryDownloadedOnly 失败：${message}${detail ? `（${detail}）` : ''}`)
        notify(`写入失败：${message}`)
      } finally {
        setDownloadedBusy(false)
      }
    },
    [connection, handleSettingsUpdated, notify],
  )

  const reloadPage = useCallback(() => {
    // 重连成功后主进程会自己重载；这里给「HTTP 失败但引擎还活着」的情况一个手动出口。
    window.location.reload()
  }, [])

  // -------------------------------------------------------------------------
  // 导航
  // -------------------------------------------------------------------------
  const navigate = useCallback((next: Route) => {
    if (next !== 'library') {
      setSelectMode(false)
      setSelectedKeys(new Set())
    }
    ++readTicket.current
    setOpeningBookmark(false)
    setChecklistOpen(false)
    setRoute(next)
    setScreen({ kind: 'route' })
    setSourceTab('browse')
    setBrowseOrder('popular')
  }, [])

  const openSource = useCallback((source: SourceSummary) => {
    returnFocus.current.catalogue = document.activeElement
    setRoute('browse')
    setSourceTab('browse')
    setBrowseOrder('popular')
    setScreen({ kind: 'source', source })
  }, [])

  const openEntryDetail = useCallback((entry: MangaEntry) => {
    ++readTicket.current
    setOpeningBookmark(false)
    returnFocus.current.detail = document.activeElement
    setScreen({
      kind: 'detail',
      sourceId: entry.sourceId,
      url: entry.url,
      title: entry.title,
      sourceName: entry.sourceName,
      origin: { kind: 'library' },
    })
  }, [])

  const openBrowseDetail = useCallback(
    (manga: WireManga) => {
      returnFocus.current.detail = document.activeElement
      setScreen((previous) => ({
        kind: 'detail',
        sourceId: manga.sourceId,
        url: manga.url,
        title: manga.title,
        sourceName:
          previous.kind === 'source'
            ? previous.source.name
            : libraryRef.current.kind === 'ready'
              ? (libraryRef.current.data.sources.find((source) => source.id === manga.sourceId)?.name ??
                `来源 ${manga.sourceId}`)
              : `来源 ${manga.sourceId}`,
        origin:
          previous.kind === 'source'
            ? { kind: 'source', source: previous.source }
            : { kind: 'library' },
      }))
    },
    [],
  )

  /** 「更多」hub → 子页；更新/历史走 rail 一级路由（同一个页面组件）。 */
  const openMoreEntry = useCallback(
    (entry: MoreEntryId) => {
      if (entry === 'updates' || entry === 'history') {
        navigate(entry)
        return
      }
      ++readTicket.current
      setOpeningBookmark(false)
      setRoute('more')
      setScreen({ kind: 'more', entry, returnRoute: route })
    },
    [navigate, route],
  )

  const openSettingsAt = useCallback((category: SettingsCategoryId) => {
    setSettingsCategory(category)
    setRoute('more')
    setScreen({ kind: 'more', entry: 'settings' })
  }, [])

  /** 更新 / 历史行 → 详情页；返回时回到来路（route 不变）。 */
  const openMangaRef = useCallback((sourceId: string, url: string, title: string) => {
    setScreen({
      kind: 'detail',
      sourceId,
      url,
      title,
      sourceName: (libraryRef.current.kind === 'ready' && libraryRef.current.data.sources.find(item => item.id === sourceId)?.name) || '漫画源',
      origin: { kind: 'library' },
    })
  }, [])

  const closeDetail = useCallback(() => {
    setScreen((previous) => {
      if (previous.kind !== 'detail') return previous
      return previous.origin.kind === 'source'
        ? { kind: 'source', source: previous.origin.source }
        : { kind: 'route' }
    })
  }, [])

  const openChapter = useCallback((chapter: WireChapter) => {
    setScreen((previous) => (previous.kind === 'detail' ? { kind: 'reader', detail: previous, chapter } : previous))
  }, [])

  /** 阅读器退出：回到进入它的那张详情页，并刷新书架（未读数来自真实进度）。 */
  /** T74: hand the next chapter to the same detail screen; reader remounts with the new URL. */
  const switchReaderChapter = useCallback((chapter: WireChapter) => {
    setScreen((previous) => (previous.kind === 'reader' ? { ...previous, chapter } : previous))
  }, [])

  const closeReader = useCallback(() => {
    setScreen((previous) => (previous.kind === 'reader' ? previous.detail : previous))
    if (connection.kind === 'ready') void loadLibrary(connection.info)
  }, [connection, loadLibrary])

  const openReaderForEntry = useCallback(
    (entry: MangaEntry) => {
      if (connection.kind !== 'ready') {
        notify('引擎未就绪，无法打开阅读器')
        return
      }
      const client = createEngineClient(connection.info)
      if (!client) {
        notify('引擎没有给出 port/token 握手信息，无法打开阅读器')
        return
      }
      const detail: DetailScreen = {
        kind: 'detail',
        sourceId: entry.sourceId,
        url: entry.url,
        title: entry.title,
        sourceName: entry.sourceName,
        origin: { kind: 'library' },
      }
      const ticket = ++readTicket.current
      setOpeningBookmark(true)
      void (async () => {
        try {
          const details = await client.mangaDetails(entry.sourceId, entry.url)
          if (ticket !== readTicket.current) return
          const target = chooseReadingTarget(details)
          if (!target) { notify('这部作品还没有可阅读的章节'); return }
          setScreen({ kind: 'reader', detail, chapter: target.chapter })
        } catch (error) {
          if (ticket === readTicket.current) notify(`暂时无法打开章节：${describeError(error).message}`)
        } finally {
          if (ticket === readTicket.current) setOpeningBookmark(false)
        }
      })()
    },
    [connection, notify],
  )

  const backToCatalogue = useCallback(() => {
    setScreen({ kind: 'route' })
    setRoute('browse')
  }, [])

  // -------------------------------------------------------------------------
  // 外壳命令 / 快捷键 / 验收 probe
  // -------------------------------------------------------------------------
  const requestContextMenu = useCallback(
    async (id?: string, point?: { x: number; y: number }) => {
      const api = shellApi()
      if (!api) {
        notify('右键菜单由 Electron 主进程 Menu.popup() 弹出；浏览器预览里没有系统菜单')
        return
      }
      const manga = library.kind === 'ready' ? library.data.entries.find((entry) => entry.id === id) : undefined
      await api.showContextMenu({
        target: manga ? 'manga' : 'background',
        id: manga?.id ?? null,
        title: manga?.title,
        clientX: point?.x,
        clientY: point?.y,
      })
    },
    [library, notify],
  )

  const findEntry = useCallback(
    (id: string | null | undefined): MangaEntry | undefined =>
      library.kind === 'ready' ? library.data.entries.find((entry) => entry.id === id) : undefined,
    [library],
  )

  useEffect(() => {
    const api = shellApi()
    if (!api) return
    return api.onCommand((command) => {
      switch (command.type) {
        case 'navigate':
          navigate(command.route)
          break
        case 'view':
          setView(command.view)
          break
        case 'checklist':
          setChecklistOpen((open) => !open)
          break
        case 'details': {
          const entry = findEntry(command.id)
          if (entry) openEntryDetail(entry)
          else notify('没有找到这部漫画（书架可能已刷新）')
          break
        }
        case 'read': {
          const entry = findEntry(command.id)
          if (entry) openReaderForEntry(entry)
          else notify('没有找到这部漫画（书架可能已刷新）')
          break
        }
        case 'refresh':
          refreshLibrary()
          break
        case 'open-source': {
          const manga = findEntry(command.id)
          if (!manga) {
            notify('没有找到这部漫画（书架可能已刷新）')
            break
          }
          if (/^https?:\/\//i.test(manga.url)) {
            openExternal(manga.url)
            notify('已在系统浏览器打开来源页面')
          } else {
            notify(`该来源不提供网页地址（引擎内部 URL：${manga.url}）`)
          }
          break
        }
        case 'toast':
          notify(command.text)
          break
      }
    })
  }, [findEntry, navigate, notify, openEntryDetail, openReaderForEntry, refreshLibrary])

  useEffect(() => {
    installProbe({
      layout: measureLayout,
      setView: (mode) => setView(mode),
      openChecklist: () => setChecklistOpen(true),
      openDetail: (id) => {
        const current = libraryRef.current
        if (current.kind !== 'ready') return
        const entry = current.data.entries.find((item) => item.id === id)
        if (!entry) return
        setScreen({
          kind: 'detail',
          sourceId: entry.sourceId,
          url: entry.url,
          title: entry.title,
          sourceName: entry.sourceName,
          origin: { kind: 'library' },
        })
      },
      openContextMenu: (id) => {
        const selector = id ? `[data-manga-id="${id}"]` : '.content-column'
        const element = document.querySelector<HTMLElement>(selector)
        if (!element) return
        const rect = element.getBoundingClientRect()
        element.dispatchEvent(
          new MouseEvent('contextmenu', {
            bubbles: true,
            cancelable: true,
            clientX: rect.left + Math.min(72, rect.width / 2),
            clientY: rect.top + 48,
          }),
        )
      },
      navigate: (next) => navigate(next),
    })
    return () => removeProbe()
  }, [navigate])

  useEffect(() => {
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.defaultPrevented || event.isComposing || event.repeat) return
      const backKey = event.key === 'Escape' || (event.altKey && event.key === 'ArrowLeft')
      if (backKey) {
        if (checklistOpen) { event.preventDefault(); setChecklistOpen(false); return }
        if (screen.kind === 'reader') return // reader flushes progress before exit
        if (event.target instanceof Element && event.target.closest('select, [role="combobox"]')) return
        if (screen.kind === 'detail') { event.preventDefault(); closeDetail() }
        else if (screen.kind === 'source') { event.preventDefault(); backToCatalogue() }
        else if (screen.kind === 'more') { event.preventDefault(); navigate(screen.returnRoute ?? 'more') }
        return
      }
      // Electron 里 F1 由原生菜单 accelerator 处理；只有浏览器预览才在页面里兜底
      if (event.key === 'F1' && !window.shiori) {
        event.preventDefault()
        setChecklistOpen((open) => !open)
        return
      }
      if (event.key === '/' && route === 'library' && screen.kind === 'route') {
        const active = document.activeElement
        const tag = active?.tagName
        if (tag !== 'INPUT' && tag !== 'TEXTAREA' && tag !== 'SELECT') {
          event.preventDefault()
          searchRef.current?.focus()
        }
      }
    }
    window.addEventListener('keydown', onKeyDown)
    return () => window.removeEventListener('keydown', onKeyDown)
  }, [backToCatalogue, checklistOpen, closeDetail, navigate, route, screen])

  useEffect(() => {
    const from = previousScreen.current
    previousScreen.current = screen.kind
    if (from === screen.kind || screen.kind === 'reader') return
    const origin = from === 'detail' ? returnFocus.current.detail : from === 'source' ? returnFocus.current.catalogue : null
    const frame = requestAnimationFrame(() => {
      if (origin instanceof HTMLElement && origin.isConnected && !origin.closest('[hidden]')) origin.focus({ preventScroll: true })
      else document.querySelector<HTMLElement>('.scroll-area:not([hidden]) .scroll-body')?.focus({ preventScroll: true })
    })
    return () => cancelAnimationFrame(frame)
  }, [screen.kind])

  // -------------------------------------------------------------------------
  // 书架搜索 / 分类筛选 / 仅下载筛选 / 排序 / 计数
  // 数据来自引擎；筛选只在已取到的真实条目上做，不在前端伪造 total。
  // -------------------------------------------------------------------------
  const settingsValue = settings.kind === 'ready' ? settings.value : null
  const downloadedOnly = settingsValue?.settings.libraryDownloadedOnly ?? false
  const categoriesValue = categoriesState.kind === 'ready' ? categoriesState.value : []
  const tagsValue = tagsState.kind === 'ready' ? tagsState.value : []
  const filterActive = categoryFilter !== 'all' || downloadedOnly
  const membershipReady = membership.kind === 'ready'

  /** id ↔ 名称：分类清单来自 `GET /api/categories`，归属来自 `GET /api/library/{key}/categories`。 */
  const categoryNameById = useMemo(
    () => new Map(categoriesValue.map((category) => [category.id, category.name])),
    [categoriesValue],
  )

  /** 「默认分类」成员 = 没有任何显式分类的作品（与引擎 libraryView 的 coalesce 语义一致）。 */
  const defaultCategoryCount = useMemo(() => {
    if (library.kind !== 'ready') return 0
    if (membershipReady) {
      return library.data.entries.filter((entry) => (membership.byKey[entry.id]?.length ?? entry.categories.length) === 0).length
    }
    return library.data.entries.filter((entry) => entry.categories.length === 0).length
  }, [library, membership, membershipReady])

  /** 筛选空态里的「显示全部作品」：清掉分类筛选，并（真的写引擎）关掉仅下载。 */
  const showAllEntries = useCallback(() => {
    handleCategoryFilterChange('all')
    if (downloadedOnly) void handleDownloadedOnlyChange(false)
  }, [downloadedOnly, handleCategoryFilterChange, handleDownloadedOnlyChange])

  const activeCategoryName = useMemo(() => {
    if (categoryFilter === 'all') return null
    if (categoryFilter === 0) return '默认分类'
    const category = categoriesValue.find((item) => item.id === categoryFilter)
    if (category) return category.name
    return categoriesState.kind === 'ready'
      ? `分类 ${categoryFilter}（已不存在）`
      : `分类 ${categoryFilter}（清单未就绪）`
  }, [categoriesState.kind, categoriesValue, categoryFilter])

  const entries = useMemo(() => {
    const source = library.kind === 'ready' ? library.data.entries : []
    const needle = query.trim().toLowerCase()
    let filtered = needle
      ? source.filter((manga) =>
          `${manga.title}\n${manga.author}\n${manga.sourceName}`.toLowerCase().includes(needle),
        )
      : [...source]

    // 分类筛选：默认分类 = 没有任何显式分类；其它分类按真实归属 id 匹配。
    if (categoryFilter === 0) {
      filtered = filtered.filter((manga) =>
        membershipReady
          ? (membership.byKey[manga.id] ?? []).length === 0
          : manga.categories.length === 0,
      )
    } else if (categoryFilter !== 'all' && categoriesState.kind === 'ready') {
      const name = categoriesValue.find((item) => item.id === categoryFilter)?.name
      if (name) {
        // 回读就绪时按 id 过滤（归属写入后立即正确）；未就绪时退回 wire 名称并标注可能滞后。
        if (membershipReady) {
          filtered = filtered.filter((manga) => membership.byKey[manga.id]?.includes(categoryFilter) ?? manga.categories.includes(name))
        } else {
          filtered = filtered.filter((manga) => manga.categories.includes(name))
        }
      }
    }

    // 仅显示已下载：用 wire 的 downloadCount（引擎统计的真实已下载章节数）。
    if (downloadedOnly) filtered = filtered.filter((manga) => manga.downloadCount > 0)

    return sortLibraryEntries(filtered, sort, tagsValue)
  }, [
    categoriesState.kind,
    categoriesValue,
    categoryFilter,
    downloadedOnly,
    library,
    membership,
    membershipReady,
    query,
    sort,
    tagsValue,
  ])

  /**
   * 渲染用的条目：归属回读到 id 集合后，用分类清单把 id 换回名称覆盖 `categories`，
   * 这样书架卡片上的分类标签与筛选结果一致（wire 名称在归属写入后可能滞后，见 MembershipState）。
   */
  const displayEntries = useMemo(() => {
    if (!membershipReady) return entries
    return entries.map((entry) => {
      const ids = membership.byKey[entry.id]
      if (!ids) return entry
      const names = ids
        .map((id) => categoryNameById.get(id))
        .filter((name): name is string => Boolean(name))
      return { ...entry, categories: names }
    })
  }, [categoryNameById, entries, membership, membershipReady])

  /** 无筛选时用引擎给的 total/unreadTotal；有搜索/分类/仅下载筛选时用过滤后的结果。 */
  const totals = useMemo(() => {
    if (library.kind !== 'ready') return { count: 0, unread: 0 }
    if (!query.trim() && !filterActive) {
      return { count: library.data.total, unread: library.data.unreadTotal }
    }
    return { count: entries.length, unread: entries.reduce((sum, entry) => sum + entry.unread, 0) }
  }, [entries, filterActive, library, query])

  const libraryKeys = useMemo(() => library.kind === 'ready' ? new Set(library.data.entries.map(book => book.id)) : undefined, [library])

  const engineStateAttr =
    connection.kind === 'ready'
      ? 'ready'
      : connection.kind === 'down'
        ? connection.info?.status ?? 'failed'
        : connection.kind === 'starting'
          ? 'starting'
          : connection.kind === 'no-shell'
            ? 'no-shell'
            : 'probing'

  // 数据已取到但条目为空（或搜索无结果）时对外标记 empty：验收脚本按它截图空态。
  const libraryStateAttr =
    library.kind === 'ready' ? (entries.length === 0 ? 'empty' : 'ready') : library.kind

  const onCardContext = useCallback(
    (event: ReactMouseEvent, id: string) => {
      event.preventDefault()
      event.stopPropagation()
      void requestContextMenu(id, { x: event.clientX, y: event.clientY })
    },
    [requestContextMenu],
  )

  const onRootContext = useCallback(
    (event: ReactMouseEvent<HTMLDivElement>) => {
      if (event.target instanceof Element && event.target.closest('input, textarea, [contenteditable="true"]')) return
      event.preventDefault()
      void requestContextMenu(undefined, { x: event.clientX, y: event.clientY })
    },
    [requestContextMenu],
  )

  // -------------------------------------------------------------------------
  // 内容列：`.app[data-view]` 决定 `--content-max`（网格 1440 / 列表 840），
  // 每个页面渲染的内容列自己带 `data-content-column` + `data-view`。
  // -------------------------------------------------------------------------
  const appView: ViewMode =
    screen.kind === 'detail'
      ? 'list'
      : screen.kind === 'reader'
        ? 'list'
        : screen.kind === 'source'
          ? sourceTab === 'browse'
            ? 'grid'
            : 'list'
          : route === 'library'
            ? view
            : 'list'

  const screenKey =
    screen.kind === 'source'
      ? `source:${screen.source.id}:${sourceTab}:${browseOrder}`
      : screen.kind === 'detail'
        ? `detail:${screen.sourceId}:${screen.url}`
        : screen.kind === 'reader'
          ? `reader:${screen.detail.sourceId}:${screen.chapter.url}`
          : screen.kind === 'more'
            ? `more:${screen.entry}${screen.entry === 'settings' ? `:${settingsCategory}` : ''}`
            : `route:${route}`

  // -------------------------------------------------------------------------
  // 书架区域：加载 / 空 / 错误 / 数据 四态（断线横幅在 main 顶部统一渲染）
  // -------------------------------------------------------------------------
  const renderLibraryArea = () => {
    if (connection.kind === 'no-shell') {
      return (
        <EngineErrorView
          eyebrow="DESKTOP SHELL REQUIRED"
          title="请在 Electron 外壳中运行"
          message="这个页面没有 preload 引擎接口，也没有 Node 权限；浏览器预览不会读取真实书架。"
          detailLines={['请用 desktop-shell 的 npm start 启动 Shiori。']}
          actions={[{ label: '重新加载页面', onClick: reloadPage, dataAction: 'reload-page' }]}
        />
      )
    }

    if (library.kind === 'ready') {
      if (query.trim().length > 0 && entries.length === 0) {
        return (
          <LibraryEmpty
            query={query}
            onDiscover={() => navigate('browse')}
            onBackup={() => openMoreEntry('storage')}
            onClearSearch={() => setQuery('')}
            onRefresh={refreshLibrary}
          />
        )
      }
      // T61：分类 / 仅下载筛选把书架筛空时，空态必须说清是哪个条件（不是「书架本来就空」）。
      if (entries.length === 0 && (activeCategoryName !== null || downloadedOnly)) {
        return (
          <LibraryEmpty
            query=""
            onDiscover={() => navigate('browse')}
            onBackup={() => openMoreEntry('storage')}
            onClearSearch={() => setQuery('')}
            onRefresh={refreshLibrary}
            categoryName={activeCategoryName}
            downloadedOnly={downloadedOnly}
            onShowAll={showAllEntries}
            onOpenCategories={() => openMoreEntry('categories')}
          />
        )
      }
      if (library.data.entries.length === 0) {
        return (
          <LibraryEmpty
            query=""
            onDiscover={() => navigate('browse')}
            onBackup={() => openMoreEntry('storage')}
            onClearSearch={() => setQuery('')}
            onRefresh={refreshLibrary}
          />
        )
      }
      return (
        <LibraryView
          entries={displayEntries}
          view={view}
          selectable={selectMode}
          selectedIds={selectedKeys}
          onToggleSelect={toggleSelected}
          onOpen={openEntryDetail}
          onActions={(entry) => setActionEntry(entry)}
          onContext={onCardContext}
          columns={libraryColumns}
          markers={cardMarkers}
        />
      )
    }

    if (connection.kind === 'down' || connection.kind === 'starting') {
      const info = connection.info
      const starting = connection.kind === 'starting'
      return (
        <EngineErrorView
          eyebrow={starting ? 'ENGINE RESTARTING' : 'ENGINE UNAVAILABLE'}
          title={starting ? '正在重启引擎…' : '引擎未就绪'}
          message={
            info?.error?.message ??
            (starting ? '主进程正在重新拉起 JVM 子进程并等待 stdout 握手。' : '没有可用的引擎握手信息（port/token）。')
          }
          detailLines={engineErrorDetail(info)}
          actions={[
            ...(starting
              ? []
              : [{ label: '重连引擎', onClick: reconnect, variant: 'primary' as const, dataAction: 'reconnect-engine' }]),
            { label: '重新加载页面', onClick: reloadPage, dataAction: 'reload-page' },
          ]}
        />
      )
    }

    if (library.kind === 'error') {
      return (
        <EngineErrorView
          eyebrow="LIBRARY REQUEST FAILED"
          title="书架读取失败"
          message={library.message}
          detailLines={[library.detail ?? '', ...engineErrorDetail(connection.kind === 'ready' ? connection.info : null)].filter(Boolean)}
          actions={[
            ...(connection.kind === 'ready'
              ? [{ label: '重试', onClick: () => void loadLibrary(connection.info), variant: 'primary' as const, dataAction: 'retry-library' }]
              : []),
            { label: '重连引擎', onClick: reconnect, dataAction: 'reconnect-engine' },
            { label: '重新加载页面', onClick: reloadPage, dataAction: 'reload-page' },
          ]}
        />
      )
    }

    return <LibraryLoading view={view} />
  }

  const engineInfoOrNull = connection.kind === 'ready' ? connection.info : null
  const cardMarkers = cardMarkersFrom(settingsValue?.settings)
  const libraryColumns = libraryColumnsFrom(settingsValue?.settings)

  const renderDrillDown = () => {
    if (screen.kind === 'detail') {
      return (
        <MangaDetailPage
          info={engineInfoOrNull}
          sourceId={screen.sourceId}
          url={screen.url}
          sourceName={screen.sourceName}
          onBack={closeDetail}
          onNotify={notify}
          onLibraryChanged={handleLibraryChanged}
          onOpenChapter={openChapter}
        />
      )
    }

    if (screen.kind === 'more') {
      switch (screen.entry) {
        case 'categories':
          return (
            <CategoriesPage
              info={engineInfoOrNull}
              onNotify={notify}
              onDataChanged={handleTaxonomyChanged}
            />
          )
        case 'statistics':
          return <StatisticsPage info={engineInfoOrNull} />
        case 'downloads':
          return <DownloadsPage info={engineInfoOrNull} onOpenSettings={() => openSettingsAt('downloads')} />
        case 'extensions':
          return <ExtensionsPage info={engineInfoOrNull} onNotify={notify} />
        case 'storage':
          return (
            <DataStoragePage info={engineInfoOrNull} onNotify={notify} onImported={handleBackupImported} />
          )
        case 'settings':
          return (
            <SettingsPage
              info={engineInfoOrNull}
              value={settingsValue}
              loading={settings.kind === 'loading'}
              error={settings.kind === 'error' ? { message: settings.message, detail: settings.detail } : null}
              onReload={() => {
                if (connection.kind === 'ready') void loadSettings(connection.info)
              }}
              onUpdated={handleSettingsUpdated}
              onNotify={notify}
              initialCategory={settingsCategory}
            />
          )
        case 'about':
          return <AboutPage info={engineInfoOrNull} />
      }
    }

    return null
  }

  const renderRoute = () => {
    if (route === 'library') {
      return (
        <div
          className="library-state-host"
          data-library-state={libraryStateAttr}
          data-library-filter={categoryFilter === 'all' ? 'all' : String(categoryFilter)}
          data-library-filter-name={activeCategoryName ?? ''}
          data-library-downloaded-only={String(downloadedOnly)}
          data-library-sort={sort}
        >
          {screen.kind === 'route' && connection.kind === 'ready' && library.kind === 'ready' && library.data.total > 0 &&
            !filterActive && !query.trim() && settings.kind === 'ready' && !settings.value.settings.incognitoMode && (
              <ShelfBookmark info={connection.info} entries={library.data.entries} busy={openingBookmark} onRead={openReaderForEntry} onDetail={openEntryDetail} />
          )}
          {selectMode && (
            <div className="batch-bar" data-batch-bar data-batch-count={selectedKeys.size}>
              <span className="batch-count">已选 <strong>{selectedKeys.size}</strong> 部</span>
              <label className="batch-category">
                <span>分类</span>
                <select value={batchCategoryId} onChange={(event) => setBatchCategoryId(event.target.value)}
                  aria-label="批量操作使用的分类" data-batch-category>
                  <option value="">选择分类…</option>
                  {categoriesValue.filter((category) => !category.isSystem).map((category) => (
                    <option key={category.id} value={String(category.id)}>{category.name}</option>
                  ))}
                </select>
              </label>
              <button type="button" className="btn-ghost" data-action="batch-category-add"
                disabled={batchBusy !== null || selectedKeys.size === 0}
                onClick={() => void runBatch('category-add')}>加入分类</button>
              <button type="button" className="btn-ghost" data-action="batch-category-remove"
                disabled={batchBusy !== null || selectedKeys.size === 0}
                onClick={() => void runBatch('category-remove')}>移出分类</button>
              <button type="button" className="btn-ghost" data-action="batch-mark-read"
                disabled={batchBusy !== null || selectedKeys.size === 0}
                onClick={() => void runBatch('mark-read')}>标记已读</button>
              <button type="button" className="btn-ghost" data-action="batch-mark-unread"
                disabled={batchBusy !== null || selectedKeys.size === 0}
                onClick={() => void runBatch('mark-unread')}>标记未读</button>
              {batchConfirmRemove ? (
                <button type="button" className="btn-primary batch-danger" data-action="batch-remove-confirm"
                  disabled={batchBusy !== null || selectedKeys.size === 0}
                  onClick={() => void runBatch('remove')}>确认移出 {selectedKeys.size} 部</button>
              ) : (
                <button type="button" className="btn-ghost batch-danger" data-action="batch-remove"
                  disabled={batchBusy !== null || selectedKeys.size === 0}
                  onClick={() => setBatchConfirmRemove(true)}>移出书架</button>
              )}
              {batchConfirmRemove && <button type="button" className="btn-ghost"
                onClick={() => setBatchConfirmRemove(false)}>取消</button>}
            </div>
          )}
          {library.kind === 'ready' && (library.data.total > 0 || filterActive) && (
            <LibraryToolbar
              view={view}
              categories={categoriesValue}
              categoriesState={categoriesState.kind}
              filter={categoryFilter}
              onFilterChange={handleCategoryFilterChange}
              totalCount={library.data.total}
              defaultCount={defaultCategoryCount}
              downloadedOnly={downloadedOnly}
              settingsReady={settings.kind === 'ready'}
              downloadedBusy={downloadedBusy}
              onDownloadedOnlyChange={(next) => void handleDownloadedOnlyChange(next)}
              onOpenCategories={() => openMoreEntry('categories')}
              sort={sort}
              engineSort={settingsValue?.settings.librarySort ?? null}
              tags={tagsValue}
              membershipSource={
                membership.kind === 'ready' ? 'ids' : membership.kind === 'loading' ? 'loading' : 'names'
              }
              membershipError={membership.error}
              readback={libraryReadback}
            />
          )}
          {renderLibraryArea()}
        </div>
      )
    }

    if (route === 'browse') {
      return <SourceCatalogue info={engineInfoOrNull} onOpenSource={openSource} onManageExtensions={() => openMoreEntry('extensions')} onOpenManga={openBrowseDetail} />
    }

    if (route === 'updates') {
      return <UpdatesPage info={engineInfoOrNull} onNotify={notify} onOpenManga={openMangaRef} />
    }

    if (route === 'history') {
      return <HistoryPage info={engineInfoOrNull} onNotify={notify} onOpenManga={openMangaRef} />
    }

    if (route === 'more') {
      return <MoreHub onOpen={openMoreEntry} onDiagnostics={() => setChecklistOpen(true)} />
    }

    return (
      <div className="content-column route-empty" data-content-column data-view="list">
        <div className="empty-mark" aria-hidden="true"><Icon name={ROUTE_ICONS[route]} size={30} strokeWidth={1.6} /></div>
        <p className="empty-title">{ROUTE_TITLES[route]}页尚未接入</p>
        <p className="empty-sub">
          这一页还没有对应组件；入口不会指向它（rail 与「更多」里的每一项都已接线）。
        </p>
        <button type="button" className="btn-ghost" onClick={() => navigate('library')}>
          返回书架
        </button>
      </div>
    )
  }

  // -------------------------------------------------------------------------
  // 顶栏：标题 + 每屏自己的操作 + 元信息行
  // -------------------------------------------------------------------------
  const isRoot = screen.kind === 'route'
  const shelfOpen = route === 'library' && isRoot
  const drill = screen.kind === 'detail' ? screen : screen.kind === 'reader' ? screen.detail : null
  const sourceInTrail = screen.kind === 'source' ? screen.source : drill?.origin.kind === 'source' ? drill.origin.source : null
  const retainRoot = route === 'library' || route === 'browse'
  const shelfMeta = library.kind === 'ready'
    ? <><strong className="meta-strong">{totals.count} 部作品</strong>{filterActive || query.trim() ? ' · 当前结果' : ''}<span aria-hidden="true"> / </span>{totals.unread} 话未读</>
    : null

  return (
    <div
      className="app"
      data-view={appView}
      data-engine-state={engineStateAttr}
      data-screen={screen.kind}
      data-route={route}
      onContextMenu={onRootContext}
    >
      {screen.kind !== 'reader' && <Rail route={route} onNavigate={navigate} onDiagnostics={() => setChecklistOpen(true)} />}
      <main className="main" hidden={screen.kind === 'reader'} inert={checklistOpen} aria-label="主内容">
        {shelfOpen && <TopBar title="书架" meta={shelfMeta} actions={library.kind === 'ready' && library.data.total > 0 && (
          <LibraryControls query={query} onQueryChange={setQuery} view={view} onViewChange={setView}
            sort={sort} onSortChange={next => void handleSortChange(next)} sortOptions={sortOptions(tagsValue)} searchRef={searchRef}
            selectionActive={selectMode} selectedCount={selectedKeys.size}
            onToggleSelection={toggleSelectMode}
            onSelectAll={() => setSelectedKeys(new Set(displayEntries.map((entry) => entry.id)))} />
        )} />}
        {screen.kind === 'more' && <nav className="subpage-trail aligned" aria-label="页面位置">
          <button type="button" className="btn-ghost" data-action="back-from-more" onClick={() => navigate(screen.returnRoute ?? 'more')}>
            <Icon name="chevron-left" size={15} /> {ROUTE_TITLES[screen.returnRoute ?? 'more']}
          </button><span aria-hidden="true">/</span><span>{MORE_TITLES[screen.entry]}</span>
        </nav>}
        {(connection.kind === 'down' || connection.kind === 'starting') && <EngineBanner info={connection.info} busy={reconnecting} onReconnect={reconnect} />}
        {(isRoot || retainRoot) && <ScrollArea key={`root:${route}`} hidden={!isRoot} label={ROUTE_TITLES[route]}
          resetKey={route === 'library' ? `${view}:${categoryFilter}:${downloadedOnly}:${sort}:${query}` : route}>
          {renderRoute()}
        </ScrollArea>}
        {sourceInTrail && <ScrollArea key={`source:${sourceInTrail.id}`} hidden={screen.kind !== 'source'} label={sourceInTrail.name} resetKey={`${sourceTab}:${browseOrder}`}>
          <SourcePage info={engineInfoOrNull} source={sourceInTrail} tab={sourceTab} onTabChange={setSourceTab}
            order={browseOrder} onOrderChange={setBrowseOrder} view={sourceTab === 'browse' ? 'grid' : 'list'}
            onBack={backToCatalogue} onOpenManga={openBrowseDetail} onNotify={notify} libraryKeys={libraryKeys} />
        </ScrollArea>}
        {(screen.kind === 'detail' || screen.kind === 'more') && <ScrollArea key="drilldown" label={screen.kind === 'detail' ? '作品详情' : MORE_TITLES[screen.entry]} resetKey={screenKey}>
          {renderDrillDown()}
        </ScrollArea>}
      </main>

      {screen.kind === 'reader' && (
        <ReaderScreen
          key={screen.chapter.url}
          info={engineInfoOrNull}
          sourceId={screen.detail.sourceId}
          mangaUrl={screen.detail.url}
          mangaTitle={screen.detail.title}
          sourceName={screen.detail.sourceName}
          chapterUrl={screen.chapter.url}
          chapterName={screen.chapter.name}
          defaultMode={readerModeOrDefault(settingsValue?.settings.readerMode)}
          pageLayout={readerLayoutOrDefault(settingsValue?.settings.readerPageLayout)}
          dualPageSplit={Boolean(settingsValue?.settings.readerDualPageSplit)}
          dualPageInvert={Boolean(settingsValue?.settings.readerDualPageInvert)}
          imageScale={readerImageScaleOrDefault(settingsValue?.settings.readerImageScale)}
          theme={readerThemeOrDefault(settingsValue?.settings.readerTheme)}
          showPageNumber={settingsValue?.settings.readerShowPageNumber !== false}
          cropBorders={Boolean(settingsValue?.settings.readerCropBorders)}
          grayscale={Boolean(settingsValue?.settings.readerGrayscale)}
          invertedColors={Boolean(settingsValue?.settings.readerInvertedColors)}
          colorFilter={Boolean(settingsValue?.settings.readerColorFilter)}
          colorFilterValue={settingsValue?.settings.readerColorFilterValue ?? 0}
          colorFilterMode={readerColorFilterModeOrDefault(settingsValue?.settings.readerColorFilterMode)}
          webtoonScale={readerWebtoonScaleOrDefault(settingsValue?.settings.readerWebtoonScale)}
          tapZoneMode={
            settingsValue?.settings.tapZoneMode === 'halves' || settingsValue?.settings.tapZoneMode === 'disabled'
              ? settingsValue.settings.tapZoneMode
              : 'thirds'
          }
          maxZoom={settingsValue?.settings.readerMaxZoom ?? 4}
          onExit={closeReader}
          onSwitchChapter={switchReaderChapter}
          onPatchSettings={patchEngineSettings}
        />
      )}

      {actionEntry && (
        <ShelfActionMenu
          entry={actionEntry}
          client={connection.kind === 'ready' ? createEngineClient(connection.info) : null}
          categories={categoriesValue}
          onClose={() => setActionEntry(null)}
          onChanged={() => {
            if (connection.kind === 'ready') {
              void loadLibrary(connection.info)
              void loadCategories(connection.info)
            }
          }}
          onNotify={notify}
          onOpenDetail={() => {
            const entry = actionEntry
            setActionEntry(null)
            if (entry) openEntryDetail(entry)
          }}
        />
      )}
      {checklistOpen && (
        <ShellOverlay
          engine={connection.kind === 'ready' || connection.kind === 'down' ? connection.info : null}
          onClose={() => setChecklistOpen(false)}
        />
      )}
      {toast && <Toast text={toast.text} onDone={() => setToast(null)} />}
    </div>
  )
}

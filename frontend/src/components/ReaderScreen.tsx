import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import type { CSSProperties, TouchEvent as ReactTouchEvent } from 'react'
import { ReaderControls } from './ReaderControls'
import { ReaderSettingsPanel } from './ReaderSettingsPanel'
import { Icon } from './Icon'
import type { EngineInfo } from '../types'
import type { EngineClient, SettingsPatch, WireChapter, WireReaderPage, WireReaderPagesResponse } from '../lib/engine'
import { createEngineClient } from '../lib/engine'
import type { LoadState } from '../lib/state'
import { describeError } from '../lib/state'
import { READER_MODE_OPTIONS, READER_WEBTOON_SCALE_RATIO, cssRgbaFromArgb, isStripMode } from '../lib/settings'
import type {
  ReaderColorFilterModeKey,
  ReaderImageScaleKey,
  ReaderModeKey,
  ReaderPageLayoutKey,
  ReaderThemeKey,
  ReaderWebtoonScaleKey,
} from '../lib/settings'

/**
 * 阅读器（T55，T79 起按上游 Komikku 的模型）。
 *
 * 模式（T79）：上游有六档 `ReadingMode`，本组件的 `mode` 是其中**具体的一档**
 * （`ltr` / `rtl` / `vertical` / `webtoon` / `continuous_vertical`），
 * 「跟随默认」（`default`）由引擎解析成设置里的默认模式后传进来，所以渲染层永远只有一个确定的值。
 * 阅读方向不再是独立设置：LTR / RTL 就是两档模式（上游同样如此）。
 *
 * 页面结构：
 *  - 顶栏保留返回与标题；底栏是翻页、跳页、缩放、章节切换、阅读设置与返回；
 *  - 翻页模式（ltr/rtl/vertical）：一屏一页；页面布局选「双页」或「自动」时并排两页，
 *    跨页宽图（宽 > 高）仍然独占一屏；缩放同样在整块舞台内生效；
 *  - 长条模式（webtoon / continuous_vertical）：垂直连续滚动，**只保留当前页 ±2 页的 DOM**，
 *    上下用 spacer 撑出总高度；`continuous_vertical` 每页之间留 15px（上游 `isContinuous=false`）；
 *  - 双页切分（上游 `pref_dual_page_split`）：跨页宽图按左右两半分别显示，一半一屏；
 *    进度仍按「页」记录，与上游一致。
 *
 * 进度：
 *  - 打开时 `GET /api/reader/pages` 返回 `progress`（章节行真实值）与 `viewer`（本作品模式），
 *    从该页继续、用该模式显示；
 *  - 每次页号变化（防抖 320ms）与退出时 `PUT /api/reader/progress`；
 *  - HUD 显示的是**回读结果**：`saved=false`（例如无行/无痕模式）会明确写「进度未写入」。
 *
 * 视觉约束（T40）：本组件与 reader.css 不使用 transform / opacity / animation。
 */

/** 长条模式保留视口附近的页数（验收要求的 ±2）。 */
const WINDOW_RADIUS = 2

/** 页号变化的落库防抖：滚动时不必每帧写一次数据库。 */
const SAVE_DEBOUNCE_MS = 320

/** 长条模式里 `continuous_vertical` 的页间隙（上游 `WebtoonPageHolder` 的 15dp）。 */
const CONTINUOUS_VERTICAL_GAP = 15

/** 宽高比超过这个值就当作跨页图（上游 `ImageUtil.isWideImage` 用的是「宽 > 高」）。 */
const WIDE_ASPECT_THRESHOLD = 1.02

/**
 * T82 裁剪白边的判定参数：把图缩到 128 宽后逐行/逐列看，**整条**（≥98%）像素都算「浅白」
 * 才算边框。阈值取每通道 ≥232 且三通道差 ≤18 —— 对应上游 `isWhite()`（r+g+b>740）的
 * 亮度要求，另加一点抗噪。最多裁掉 45%，整页 90% 以上都是浅色时直接不裁（避免把纯色页吃掉）。
 */
const CROP_SAMPLE_WIDTH = 128
const CROP_WHITE_CHANNEL = 232
const CROP_CHANNEL_SPREAD = 18
const CROP_LINE_RATIO = 0.98
const CROP_MAX_FRACTION = 0.45
const CROP_SKIP_PAGE_RATIO = 0.9

type CropInsets = { left: number; top: number; right: number; bottom: number }

/** 在缩放后的样本上找四条白边，返回占全图的比例；没有可裁的边返回 null。 */
function detectCrop(image: HTMLImageElement): CropInsets | null {
  try {
    if (!image.naturalWidth || !image.naturalHeight) return null
    const width = CROP_SAMPLE_WIDTH
    const height = Math.max(8, Math.round((image.naturalHeight / image.naturalWidth) * width))
    const canvas = document.createElement('canvas')
    canvas.width = width
    canvas.height = height
    const context = canvas.getContext('2d', { willReadFrequently: true })
    if (!context) return null
    context.drawImage(image, 0, 0, width, height)
    const { data } = context.getImageData(0, 0, width, height)
    const isLight = (x: number, y: number): boolean => {
      const index = (y * width + x) * 4
      const r = data[index]
      const g = data[index + 1]
      const b = data[index + 2]
      return Math.min(r, g, b) >= CROP_WHITE_CHANNEL
        && Math.max(r, g, b) - Math.min(r, g, b) <= CROP_CHANNEL_SPREAD
    }
    const rowLight = (y: number): number => {
      let light = 0
      for (let x = 0; x < width; x += 1) if (isLight(x, y)) light += 1
      return light / width
    }
    const columnLight = (x: number): number => {
      let light = 0
      for (let y = 0; y < height; y += 1) if (isLight(x, y)) light += 1
      return light / height
    }
    let lightCount = 0
    for (let y = 0; y < height; y += 1) {
      for (let x = 0; x < width; x += 1) if (isLight(x, y)) lightCount += 1
    }
    if (lightCount / (width * height) > CROP_SKIP_PAGE_RATIO) return null

    const maxTop = Math.floor(height * CROP_MAX_FRACTION)
    const maxSide = Math.floor(width * CROP_MAX_FRACTION)
    let top = 0
    while (top < maxTop && rowLight(top) >= CROP_LINE_RATIO) top += 1
    let bottom = 0
    while (bottom < maxTop && rowLight(height - 1 - bottom) >= CROP_LINE_RATIO) bottom += 1
    let left = 0
    while (left < maxSide && columnLight(left) >= CROP_LINE_RATIO) left += 1
    let right = 0
    while (right < maxSide && columnLight(width - 1 - right) >= CROP_LINE_RATIO) right += 1
    if (top + bottom + left + right === 0) return null
    return { left: left / width, right: right / width, top: top / height, bottom: bottom / height }
  } catch {
    // 画布被污染或图片尚未解码：按「不裁」处理。
    return null
  }
}

type SaveState =
  | { kind: 'idle' }
  | { kind: 'saving' }
  | { kind: 'saved'; pageIndex: number }
  | { kind: 'not-saved'; pageIndex: number; detail: string }
  | { kind: 'error'; message: string; detail: string | null }

const FALLBACK_ASPECT_RATIO = 0.72
/** 长条模式一页的最大宽度：宽窗下不让图片铺满，和内容列的取舍一致（BIGSCREEN-CONTENT-COLUMN §3）。 */
const READER_PAGE_MAX_WIDTH = 920

function clamp(value: number, min: number, max: number): number {
  return Math.min(Math.max(value, min), max)
}

/** 模式的中文名（页头徽标与说明都用它，避免两处各写一份映射）。 */
function modeLabelOf(key: ReaderModeKey): string {
  return READER_MODE_OPTIONS.find((option) => option.key === key)?.label ?? key
}

/**
 * `mangas.viewer` 的 flagValue → 阅读模式。0 / 未知值返回 null = 「这部作品没有自己的模式」，
 * 调用方回落到设置里的默认模式。
 */
function modeFromViewer(viewer: number): ReaderModeKey | null {
  switch (viewer) {
    case 1: return 'ltr'
    case 2: return 'rtl'
    case 3: return 'vertical'
    case 4: return 'webtoon'
    case 5: return 'continuous_vertical'
    default: return null
  }
}

interface ReaderScreenProps {
  info: EngineInfo | null
  sourceId: string
  mangaUrl: string
  mangaTitle: string
  sourceName: string | null
  chapterUrl: string
  chapterName: string | null
  /**
   * 设置 → 阅读 → 默认阅读模式（T79：六档，具体值）。作品自己的模式优先
   * （`GET /api/reader/pages` 的 `viewer`），它才是「跟随默认」的落点。
   */
  defaultMode: ReaderModeKey
  /** 设置 → 阅读 → 页面布局：单页 / 双页 / 自动（上游 `page_layout`）。 */
  pageLayout: ReaderPageLayoutKey
  /** 设置 → 阅读 → 双页切分：跨页宽图按两半显示。 */
  dualPageSplit: boolean
  /** 设置 → 阅读 → 双页切分反向：交换左右半。 */
  dualPageInvert: boolean
  /** T80: 图像缩放（上游 `pref_image_scale_type_key`），只对翻页模式生效。 */
  imageScale: ReaderImageScaleKey
  /** T81: 阅读器主题（上游 `pref_reader_theme_key`）与显示页码。 */
  theme: ReaderThemeKey
  showPageNumber: boolean
  /** T82: 裁剪白边（上游 `crop_borders`），只对翻页模式生效。 */
  cropBorders: boolean
  /** T83: 灰度 / 反色（上游 `pref_grayscale` / `pref_inverted_colors`）。 */
  grayscale: boolean
  invertedColors: boolean
  /** T84: 自定义颜色滤镜（上游 `pref_color_filter_key` / `color_filter_value` / `color_filter_mode`）。 */
  colorFilter: boolean
  colorFilterValue: number
  colorFilterMode: ReaderColorFilterModeKey
  /** T86: 长条模式的图像缩放（上游 `pref_webtoon_scale_type_key`）。 */
  webtoonScale: ReaderWebtoonScaleKey
  /** 设置 → 阅读 → 点击区域（上游 reader_tap_zones）。 */
  tapZoneMode: 'thirds' | 'halves' | 'disabled'
  /** 设置 → 阅读 → 最大缩放；阅读器里的 +/- 与 Ctrl+滚轮都以此为上限。 */
  maxZoom: number
  /** 退出（进度已尽力写完）；由 App 回到详情页。 */
  onExit: () => void
  /** T74: jump to the neighbouring chapter (progress of this one is flushed first). */
  onSwitchChapter: (chapter: WireChapter) => void
  /**
   * T79: 面板里的全局偏好（页面布局 / 双页切分）由 App 代写，写完全量刷新它的 settings 快照——
   * 阅读器只持有自己的副本；不刷新的话，同一会话里退出再进会退回旧值（T79 验收 P2）。
   */
  onPatchSettings?: (patch: SettingsPatch) => Promise<void>
}

export function ReaderScreen(props: ReaderScreenProps) {
  const { info, sourceId, mangaUrl, mangaTitle, sourceName, chapterUrl, chapterName, onExit, onSwitchChapter } = props
  const tapZoneMode = props.tapZoneMode ?? 'thirds'
  const zoomLimit = clamp(Number.isFinite(props.maxZoom) ? props.maxZoom : 4, 1, 8)
  const defaultMode: ReaderModeKey = props.defaultMode === 'default' ? 'rtl' : props.defaultMode
  const client: EngineClient | null = useMemo(() => (info ? createEngineClient(info) : null), [info])

  const [pages, setPages] = useState<LoadState<WireReaderPagesResponse>>({ kind: 'loading' })
  const [mode, setMode] = useState<ReaderModeKey>(defaultMode)
  const [viewer, setViewer] = useState(0)
  const [layout, setLayout] = useState<ReaderPageLayoutKey>(props.pageLayout ?? 'single')
  const [split, setSplit] = useState(Boolean(props.dualPageSplit))
  const [invert, setInvert] = useState(Boolean(props.dualPageInvert))
  const [imageScale, setImageScale] = useState<ReaderImageScaleKey>(props.imageScale ?? 'fit_screen')
  const [theme, setTheme] = useState<ReaderThemeKey>(props.theme ?? 'black')
  const [showPageNumber, setShowPageNumber] = useState(props.showPageNumber !== false)
  const [cropBorders, setCropBorders] = useState(Boolean(props.cropBorders))
  /**
   * T85: 双页配对方式（上游 `PagerConfig.shiftDoublePage`）。上游是**运行时开关、不持久化**：
   * 默认按页码对齐（false），点底栏按钮切到「从当前页起」（true）。
   */
  const [shiftDoublePage, setShiftDoublePage] = useState(false)
  const [grayscale, setGrayscale] = useState(Boolean(props.grayscale))
  const [invertedColors, setInvertedColors] = useState(Boolean(props.invertedColors))
  const [colorFilter, setColorFilter] = useState(Boolean(props.colorFilter))
  const [colorFilterValue, setColorFilterValue] = useState(props.colorFilterValue ?? 0)
  const [colorFilterMode, setColorFilterMode] = useState<ReaderColorFilterModeKey>(props.colorFilterMode ?? 'default')
  /** T86: 长条图像缩放（上游 `pref_webtoon_scale_type_key`），默认 FIT = 本来的按宽度铺。 */
  const [webtoonScale, setWebtoonScale] = useState<ReaderWebtoonScaleKey>(props.webtoonScale ?? 'fit')
  /** T82: 每页的原始像素尺寸（裁剪几何要用），以及检测出的白边比例。 */
  const [sizes, setSizes] = useState<Record<number, { w: number; h: number }>>({})
  const [crops, setCrops] = useState<Record<number, CropInsets | null>>({})
  /** T81: 「自动背景」按每页平均亮度在黑 / 白之间选，结果按页缓存。 */
  const [autoShade, setAutoShade] = useState<Record<number, 'black' | 'white'>>({})
  const [half, setHalf] = useState(0)
  const [index, setIndex] = useState(0)
  const [saveState, setSaveState] = useState<SaveState>({ kind: 'idle' })
  const [retryTick, setRetryTick] = useState(0)
  const [failedPages, setFailedPages] = useState<ReadonlySet<number>>(() => new Set())
  const [retryKeys, setRetryKeys] = useState<ReadonlyMap<number, number>>(() => new Map())
  const [chapters, setChapters] = useState<WireChapter[]>([])
  const [zoom, setZoom] = useState(1)
  const [chromeHidden, setChromeHidden] = useState(false)
  const [panelOpen, setPanelOpen] = useState(false)
  const [panelError, setPanelError] = useState<string | null>(null)
  const [panelBusy, setPanelBusy] = useState(false)

  const shellRef = useRef<HTMLDivElement>(null)
  const [exiting, setExiting] = useState(false)
  const [loadedImage, setLoadedImage] = useState<string | null>(null)
  /** 图片解码后的真实宽高比，用来纠正引擎给的排版提示（跨页判定要准）。 */
  const [measured, setMeasured] = useState<Record<number, number>>({})
  const indexRef = useRef(0)
  indexRef.current = index
  const pagesRef = useRef(pages)
  pagesRef.current = pages
  const exitingRef = useRef(false)
  const modeRef = useRef(mode)
  modeRef.current = mode
  const zoomRef = useRef(zoom)
  zoomRef.current = zoom
  const halfRef = useRef(half)
  halfRef.current = half
  const splitRef = useRef(split)
  splitRef.current = split
  const themeRef = useRef(theme)
  themeRef.current = theme
  const cropRef = useRef(cropBorders)
  cropRef.current = cropBorders

  useEffect(() => { shellRef.current?.focus({ preventScroll: true }) }, [])

  // --- 取页列表 + 恢复位置 ---------------------------------------------------------------
  const loadSequence = useRef(0)
  const load = useCallback(async () => {
    const sequence = ++loadSequence.current
    if (!client) {
      setPages({
        kind: 'error',
        message: '尚未连接阅读引擎。',
        detail: null,
      })
      return
    }
    setPages({ kind: 'loading' })
    setLoadedImage(null)
    // Chapter list for the prev/next controls; a failure only hides them.
    void client.mangaDetails(sourceId, mangaUrl)
      .then((details) => setChapters(details.chapters))
      .catch(() => setChapters([]))
    setFailedPages(new Set())
    setRetryKeys(new Map())
    setMeasured({})
    setSaveState({ kind: 'idle' })
    try {
      const value = await client.readerPages(sourceId, mangaUrl, chapterUrl)
      if (sequence !== loadSequence.current) return
      setPages({ kind: 'ready', value })
      // T79: this work's own mode wins; `viewer = 0` means "inherit the default".
      setViewer(value.viewer)
      const resolved = modeFromViewer(value.viewer) ?? defaultMode
      modeRef.current = resolved
      setMode(resolved)
      const stored = value.progress?.pageIndex ?? 0
      const start = clamp(stored, 0, Math.max(0, value.pageCount - 1))
      indexRef.current = start
      setIndex(start)
      setHalf(0)
      // 长条模式打开时也要落在保存的位置：等 strip 量到宽度后一次性滚过去。
      if (isStripMode(resolved)) pendingJumpRef.current = start
    } catch (error) {
      if (sequence !== loadSequence.current) return
      setPages({ kind: 'error', ...describeError(error) })
    }
  }, [client, sourceId, mangaUrl, chapterUrl, defaultMode])

  useEffect(() => {
    void load()
    return () => { loadSequence.current++ }
  }, [load, retryTick])

  // --- 写入进度（回读结果决定 HUD 文案） ---------------------------------------------------
  const saveChainRef = useRef<Promise<void>>(Promise.resolve())
  const flushOnce = useCallback(
    async (targetIndex: number): Promise<void> => {
      const current = pagesRef.current
      if (!client || current.kind !== 'ready') return
      const pageCount = current.value.pageCount
      if (pageCount <= 0) return
      const pageIndex = clamp(targetIndex, 0, pageCount - 1)
      setSaveState({ kind: 'saving' })
      try {
        const result = await client.saveReaderProgress({
          sourceId,
          mangaUrl,
          chapterUrl,
          pageIndex,
          pageCount,
        })
        if (exitingRef.current) return
        setSaveState(
          result.saved
            ? { kind: 'saved', pageIndex }
            : {
                kind: 'not-saved',
                pageIndex,
                detail: `saved=false · lastPageRead=${result.lastPageRead ?? 'null'}`,
              },
        )
      } catch (error) {
        if (exitingRef.current) return
        const { message, detail } = describeError(error)
        setSaveState({ kind: 'error', message, detail })
      }
    },
    [client, sourceId, mangaUrl, chapterUrl],
  )
  /**
   * 串行化写入：滚动时可能已有一个 PUT 在途，退出时又立刻写当前页。
   * 若两个请求并发，先发的旧页码可能在后退回，把最后位置覆盖回去；这里按调用顺序排队。
   */
  const flush = useCallback(
    (targetIndex: number): Promise<void> => {
      const next = saveChainRef.current.then(
        () => flushOnce(targetIndex),
        () => flushOnce(targetIndex),
      )
      saveChainRef.current = next.catch(() => undefined)
      return next
    },
    [flushOnce],
  )
  const flushRef = useRef(flush)
  flushRef.current = flush

  const saveTimerRef = useRef<number | null>(null)
  const scheduleSave = useCallback((pageIndex: number) => {
    if (saveTimerRef.current != null) window.clearTimeout(saveTimerRef.current)
    saveTimerRef.current = window.setTimeout(() => {
      saveTimerRef.current = null
      void flushRef.current(pageIndex)
    }, SAVE_DEBOUNCE_MS)
  }, [])

  useEffect(() => {
    if (pages.kind !== 'ready' || pages.value.pageCount <= 0) return
    if (exitingRef.current) return
    scheduleSave(index)
  }, [index, pages, scheduleSave])

  useEffect(
    () => () => {
      if (saveTimerRef.current != null) window.clearTimeout(saveTimerRef.current)
    },
    [],
  )

  // --- 退出（先落进度，再交给 App） ---------------------------------------------------------
  const exit = useCallback(async () => {
    if (exitingRef.current) return
    exitingRef.current = true
    setExiting(true)
    if (saveTimerRef.current != null) {
      window.clearTimeout(saveTimerRef.current)
      saveTimerRef.current = null
    }
    const current = pagesRef.current
    if (current.kind === 'ready' && current.value.pageCount > 0) {
      await flushRef.current(indexRef.current)
    }
    onExit()
  }, [onExit])

  const chapterIndex = chapters.findIndex((item) => item.url === chapterUrl)
  const previousChapter = chapterIndex > 0 ? chapters[chapterIndex - 1] : null
  const nextChapter = chapterIndex >= 0 && chapterIndex < chapters.length - 1 ? chapters[chapterIndex + 1] : null

  /** Flush this chapter, then hand the next one to App (which remounts the reader). */
  const switchChapter = useCallback(async (target: WireChapter) => {
    if (exitingRef.current) return
    exitingRef.current = true
    setExiting(true)
    if (saveTimerRef.current != null) {
      window.clearTimeout(saveTimerRef.current)
      saveTimerRef.current = null
    }
    const current = pagesRef.current
    if (current.kind === 'ready' && current.value.pageCount > 0) {
      await flushRef.current(indexRef.current)
    }
    onSwitchChapter(target)
  }, [onSwitchChapter])

  // --- 舞台尺寸（「自动」布局按窗口形状决定单页/双页） ---------------------------------------
  const stageRef = useRef<HTMLDivElement>(null)
  const singleRef = useRef<HTMLDivElement>(null)
  const [stageSize, setStageSize] = useState({ width: 0, height: 0 })
  /** `.reader-single` 的可视内容尺寸：出现滚动条时比舞台小，裁剪几何要按它算（T82 验收）。 */
  const [singleSize, setSingleSize] = useState({ width: 0, height: 0 })
  const stripMode = isStripMode(mode)
  useLayoutEffect(() => {
    if (stripMode || pages.kind !== 'ready' || pages.value.pageCount === 0) return
    const element = stageRef.current
    if (!element) return
    const measure = () => {
      setStageSize({ width: element.clientWidth, height: element.clientHeight })
      const single = singleRef.current
      if (single) setSingleSize({ width: single.clientWidth, height: single.clientHeight })
    }
    measure()
    const observer = new ResizeObserver(measure)
    observer.observe(element)
    const single = singleRef.current
    if (single) observer.observe(single)
    return () => observer.disconnect()
  }, [stripMode, pages.kind, pages.kind === 'ready' ? pages.value.pageCount : 0])

  /**
   * T92：工具栏改成浮层后，底栏会盖住阅读区右下角，页码叠层需要一个「底栏有多高」的值
   * 把自己抬上去。量出来的高度只写到 shell 的 CSS 变量里，不参与舞台布局——舞台尺寸与
   * 图片尺寸依旧与工具栏显隐无关。
   */
  useLayoutEffect(() => {
    const shell = shellRef.current
    const footer = shell?.querySelector<HTMLElement>('.reader-footer')
    if (!shell || !footer) return
    const apply = () => shell.style.setProperty('--reader-chrome-bottom', `${footer.offsetHeight}px`)
    apply()
    const observer = new ResizeObserver(apply)
    observer.observe(footer)
    return () => observer.disconnect()
  }, [])

  // --- 模式 / 布局的推导 -------------------------------------------------------------------
  const direction: 'ltr' | 'rtl' = mode === 'rtl' ? 'rtl' : 'ltr'
  const stripGap = mode === 'continuous_vertical' ? CONTINUOUS_VERTICAL_GAP : 0

  const pageCount = pages.kind === 'ready' ? pages.value.pageCount : 0

  const aspectOf = useCallback(
    (pageIndex: number): number => {
      const known = measured[pageIndex]
      if (typeof known === 'number' && Number.isFinite(known) && known > 0) return known
      const page = pages.kind === 'ready' ? pages.value.pages[pageIndex] : undefined
      const hint = page && Number.isFinite(page.aspectRatio) && page.aspectRatio > 0 ? page.aspectRatio : FALLBACK_ASPECT_RATIO
      return hint
    },
    [measured, pages],
  )
  const isWide = useCallback((pageIndex: number) => aspectOf(pageIndex) > WIDE_ASPECT_THRESHOLD, [aspectOf])

  /**
   * 双页布局是否生效：只在翻页模式、且没有开「双页切分」时（上游
   * `doublePages = pageLayout==DOUBLE_PAGES && !dualPageSplit`）。
   * 「自动」= 舞台比高度宽时并排。
   */
  const doubleOn =
    !stripMode &&
    !split &&
    pageCount > 0 &&
    (layout === 'double' || (layout === 'automatic' && stageSize.width > stageSize.height && stageSize.width > 0))

  /**
   * 当前屏显示的页。T85 起按上游的两种配对方式（`PagerConfig.shiftDoublePage`）：
   *  - 默认「对齐」：按章节页码配对（0-1、2-3…），从中间进入时当前页可能是这一屏的第二页；
   *  - 「错位」：从当前页起配对（今天的行为），当前页永远是这一屏的第一页。
   * 跨页宽图（宽 > 高）永远独占一屏；宽图不会和别的页配对。
   */
  const pairInfo = useMemo<{ start: number; pages: number[] } | null>(() => {
    if (!doubleOn) return null
    if (isWide(index)) return { start: index, pages: [index] }
    let start = index
    if (!shiftDoublePage) {
      start = index - (index % 2)
      // 偶数位那一页本身就是宽图时，当前页自己起一屏。
      if (start !== index && isWide(start)) return { start: index, pages: [index] }
    }
    const second = start + 1
    if (second >= pageCount || isWide(second)) return { start, pages: [start] }
    return { start, pages: [start, second] }
  }, [doubleOn, index, pageCount, isWide, shiftDoublePage])

  const pair = pairInfo ? pairInfo.pages : null

  const splitView = !stripMode && split && pageCount > 0 && isWide(index)
  const pageStepRef = useRef(1)
  pageStepRef.current = pair ? pair.length : 1
  const pairStartRef = useRef(0)
  pairStartRef.current = pairInfo ? pairInfo.start : index
  const isWideRef = useRef(isWide)
  isWideRef.current = isWide
  const shiftDoubleRef = useRef(shiftDoublePage)
  shiftDoubleRef.current = shiftDoublePage

  // --- 长条模式：spacer / 窗口 / 高度 -----------------------------------------------------
  const stripRef = useRef<HTMLDivElement>(null)
  const [stripWidth, setStripWidth] = useState(0)
  const [stripHeight, setStripHeight] = useState(0)
  const pendingJumpRef = useRef<number | null>(null)
  const rafRef = useRef<number | null>(null)
  // Explicit jumps must survive scroll events caused by scrollTop being clamped near the end.
  const alignedTop = useRef<number | null>(null)

  /**
   * 长条页高 = 页宽 / `aspectRatio`，**固定**，不随图片解码变化。
   *
   * 这是引擎 DTO 的约定（`ReaderPage.aspectRatio` 是排版预留值），也是 Compose 阅读器的做法
   * （`ReaderViews.kt` 的 LazyColumn 用 `aspectRatio(page.aspectRatio)`）。固定高度让
   * spacer 与页槽的总高严格相等：跳到第 N 页就是 `sum(height(i) for i < N)`，图片加载不会
   * 改变滚动高度，因此不会出现「打开时自动跳到后面几页」的漂移。
   */
  /**
   * 长条里一页的显示宽度（T86）。`fit` = 老行为：取视口宽与 920 的小者；
   * 其余档位按上游的「目标宽高比」：页宽 = 视口高 × 比例（不超过视口宽）。
   */
  const stripPageWidth = useCallback((): number => {
    const available = stripWidth > 0 ? stripWidth : 0
    const ratio = READER_WEBTOON_SCALE_RATIO[webtoonScale] ?? 0
    if (!ratio || stripHeight <= 0 || available <= 0) return Math.min(available, READER_PAGE_MAX_WIDTH)
    return Math.max(1, Math.min(available, Math.round(stripHeight * ratio)))
  }, [stripHeight, stripWidth, webtoonScale])

  const heightOf = useCallback(
    (pageIndex: number): number => {
      const page = pages.kind === 'ready' ? pages.value.pages[pageIndex] : undefined
      const aspect = page && page.aspectRatio > 0 ? page.aspectRatio : FALLBACK_ASPECT_RATIO
      const pageWidth = stripPageWidth()
      return pageWidth > 0 ? Math.max(1, Math.round(pageWidth / aspect)) : 900
    },
    [pages, stripPageWidth],
  )
  /** 一页在长条里占的高度（页高 + T79 的页间隙），滚动定位与总高度都用它。 */
  const slotOf = useCallback((pageIndex: number): number => heightOf(pageIndex) + stripGap, [heightOf, stripGap])
  useLayoutEffect(() => {
    if (!stripMode) return
    const element = stripRef.current
    if (!element) return
    const measure = () => {
      setStripWidth(element.clientWidth)
      setStripHeight(element.clientHeight)
    }
    measure()
    const observer = new ResizeObserver(measure)
    observer.observe(element)
    return () => observer.disconnect()
  }, [stripMode, pages.kind])

  const scrollToPage = useCallback(
    (target: number) => {
      const element = stripRef.current
      const current = pagesRef.current
      if (!element || current.kind !== 'ready' || current.value.pageCount === 0) return
      const pageIndex = clamp(target, 0, current.value.pageCount - 1)
      let top = 0
      for (let i = 0; i < pageIndex; i += 1) top += slotOf(i)
      element.scrollTop = top
      alignedTop.current = element.scrollTop
      indexRef.current = pageIndex
      setIndex(pageIndex)
    },
    [slotOf],
  )

  // 切到长条 / 首次加载长条：等宽度量到后滚到当前页。
  useLayoutEffect(() => {
    if (!stripMode || pages.kind !== 'ready' || stripWidth <= 0) return
    const target = pendingJumpRef.current
    if (target == null) return
    pendingJumpRef.current = null
    scrollToPage(target)
  }, [stripMode, pages, stripWidth, scrollToPage])

  // 窗口尺寸变化：估算高度跟着变，重新对齐当前页（不把位置丢掉）。
  const lastWidthRef = useRef(0)
  useEffect(() => {
    if (!stripMode || stripWidth <= 0) return
    if (lastWidthRef.current === 0) {
      lastWidthRef.current = stripWidth
      return
    }
    if (lastWidthRef.current === stripWidth) return
    lastWidthRef.current = stripWidth
    if (pendingJumpRef.current == null && pagesRef.current.kind === 'ready') {
      scrollToPage(indexRef.current)
    }
  }, [stripMode, stripWidth, scrollToPage])

  /**
   * T86：切换长条缩放档位后整条的页高都变了，必须按当前页号重新对齐——
   * `scrollTop` 是像素值，不会自己按新页高换算（T86 验收 major）。
   */
  const lastWebtoonScaleRef = useRef(webtoonScale)
  useEffect(() => {
    if (!stripMode || stripWidth <= 0) {
      lastWebtoonScaleRef.current = webtoonScale
      return
    }
    if (lastWebtoonScaleRef.current === webtoonScale) return
    lastWebtoonScaleRef.current = webtoonScale
    if (pendingJumpRef.current == null && pagesRef.current.kind === 'ready') {
      scrollToPage(indexRef.current)
    }
  }, [stripMode, stripWidth, webtoonScale, scrollToPage])

  const onStripScroll = useCallback(() => {
    if (rafRef.current != null) return
    rafRef.current = window.requestAnimationFrame(() => {
      rafRef.current = null
      const element = stripRef.current
      const current = pagesRef.current
      if (!element || current.kind !== 'ready' || current.value.pageCount === 0) return
      if (exitingRef.current || (alignedTop.current !== null && Math.abs(element.scrollTop - alignedTop.current) < 1)) return
      alignedTop.current = null
      const atEnd = element.scrollTop > 0 && element.scrollHeight - element.clientHeight - element.scrollTop <= 1
      const anchor = atEnd ? element.scrollHeight : element.scrollTop === 0 ? 0 : element.scrollTop + element.clientHeight * 0.35
      let accumulated = 0
      let next = current.value.pageCount - 1
      for (let i = 0; i < current.value.pageCount; i += 1) {
        accumulated += slotOf(i)
        if (anchor < accumulated) {
          next = i
          break
        }
      }
      if (next !== indexRef.current) {
        indexRef.current = next
        setIndex(next)
      }
    })
  }, [slotOf])

  useEffect(
    () => () => {
      if (rafRef.current != null) window.cancelAnimationFrame(rafRef.current)
    },
    [],
  )

  const handleImageError = useCallback((pageIndex: number) => {
    setFailedPages((previous) => {
      if (previous.has(pageIndex)) return previous
      const next = new Set(previous)
      next.add(pageIndex)
      return next
    })
  }, [])

  const retryPage = useCallback((pageIndex: number) => {
    setFailedPages((previous) => {
      const next = new Set(previous)
      next.delete(pageIndex)
      return next
    })
    setRetryKeys((previous) => {
      const next = new Map(previous)
      next.set(pageIndex, (next.get(pageIndex) ?? 0) + 1)
      return next
    })
  }, [])

  const rememberSize = useCallback((pageIndex: number, image: HTMLImageElement) => {
    if (!image.naturalWidth || !image.naturalHeight) return
    const aspect = image.naturalWidth / image.naturalHeight
    setMeasured((previous) => {
      if (Math.abs((previous[pageIndex] ?? 0) - aspect) < 0.001) return previous
      return { ...previous, [pageIndex]: aspect }
    })
  }, [])

  /**
   * T81: 「自动背景」— 把图缩到 24×32 画一次，取平均亮度，暗图配黑底、亮图配白底
   * （上游 `ImageUtil.chooseBackground` 的同一思路）。图片开了 `crossOrigin="anonymous"`，
   * 引擎的 `/img/page` 带 `Access-Control-Allow-Origin: *`，所以画布可读；读不了就保持默认黑底。
   */
  const sampleShade = useCallback((pageIndex: number, image: HTMLImageElement) => {
    if (themeRef.current !== 'automatic') return
    try {
      const canvas = document.createElement('canvas')
      canvas.width = 24
      canvas.height = 32
      const context = canvas.getContext('2d', { willReadFrequently: true })
      if (!context) return
      context.drawImage(image, 0, 0, canvas.width, canvas.height)
      const { data } = context.getImageData(0, 0, canvas.width, canvas.height)
      let sum = 0
      for (let i = 0; i < data.length; i += 4) {
        sum += 0.2126 * data[i] + 0.7152 * data[i + 1] + 0.0722 * data[i + 2]
      }
      const shade: 'black' | 'white' = sum / (data.length / 4) < 128 ? 'black' : 'white'
      setAutoShade((previous) => (previous[pageIndex] === shade ? previous : { ...previous, [pageIndex]: shade }))
    } catch {
      // 画布被污染时保持默认黑色背景，不打断阅读。
    }
  }, [])

  /** 图片解码完成：记尺寸（双页/裁剪几何用）、按需采样背景亮度、按需检测白边。 */
  const rememberImage = useCallback((pageIndex: number, image: HTMLImageElement) => {
    rememberSize(pageIndex, image)
    sampleShade(pageIndex, image)
    if (!image.naturalWidth || !image.naturalHeight) return
    setSizes((previous) => {
      const known = previous[pageIndex]
      if (known && known.w === image.naturalWidth && known.h === image.naturalHeight) return previous
      return { ...previous, [pageIndex]: { w: image.naturalWidth, h: image.naturalHeight } }
    })
    if (cropRef.current) {
      setCrops((previous) => (
        pageIndex in previous ? previous : { ...previous, [pageIndex]: detectCrop(image) }
      ))
    }
  }, [rememberSize, sampleShade])

  /**
   * T81: 切到「自动」或换页时，对**已经显示**的图重新采样 —— `onLoad` 只在首次加载触发，
   * 不补这一步的话，切档当下仍是旧背景（T81 验收 minor）。
   */
  useEffect(() => {
    if (theme !== 'automatic') return
    const shell = shellRef.current
    if (!shell) return
    const image = shell.querySelector<HTMLImageElement>(
      `.reader-single .reader-page-image, [data-reader-page-index="${index}"] .reader-page-image`,
    )
    if (image && image.complete && image.naturalWidth > 0) sampleShade(index, image)
  }, [theme, index, pages.kind, sampleShade])

  // --- 导航 -------------------------------------------------------------------------------
  const goTo = useCallback(
    (target: number) => {
      const current = pagesRef.current
      if (exitingRef.current || current.kind !== 'ready' || current.value.pageCount === 0) return
      const pageIndex = clamp(target, 0, current.value.pageCount - 1)
      if (isStripMode(modeRef.current)) {
        scrollToPage(pageIndex)
        return
      }
      halfRef.current = 0
      setHalf(0)
      indexRef.current = pageIndex
      setIndex(pageIndex)
    },
    [scrollToPage],
  )

  /**
   * 翻页一步。开了双页切分时，一张跨页图的左右两半各算一步
   * （上游把跨页图拆成两页，进度仍落在同一「页」上）。
   */
  const advance = useCallback(
    (dir: 1 | -1) => {
      const current = pagesRef.current
      if (exitingRef.current || current.kind !== 'ready' || current.value.pageCount === 0) return
      const count = current.value.pageCount
      const here = indexRef.current
      if (splitRef.current && isWideRef.current(here) && !isStripMode(modeRef.current)) {
        if (dir > 0 && halfRef.current === 0) {
          halfRef.current = 1
          setHalf(1)
          return
        }
        if (dir < 0 && halfRef.current === 1) {
          halfRef.current = 0
          setHalf(0)
          return
        }
      }
      const step = pageStepRef.current
      const pairStart = pairStartRef.current
      let next = clamp(here + dir * step, 0, count - 1)
      // 双页：前进按「这一屏的开头」算；后退在对齐模式下去上一对的开头，错位模式下退一页。
      if (!isStripMode(modeRef.current) && step > 1) {
        if (dir > 0) {
          next = clamp(pairStart + step, 0, count - 1)
          // 最后一屏已经含末页时不再前进，避免末页单独再演一次。
          if (pairStart + step > count - 1) next = here
        } else {
          next = shiftDoubleRef.current ? clamp(here - 1, 0, count - 1) : clamp(pairStart - 2, 0, count - 1)
        }
      }
      const landOnRightHalf = dir < 0 && splitRef.current && isWideRef.current(next)
      halfRef.current = landOnRightHalf ? 1 : 0
      setHalf(halfRef.current)
      if (isStripMode(modeRef.current)) {
        scrollToPage(next)
      } else {
        indexRef.current = next
        setIndex(next)
      }
    },
    [scrollToPage],
  )

  const scrollByViewport = useCallback((direction: 1 | -1) => {
    const element = stripRef.current
    if (!element) return
    element.scrollTop += direction * element.clientHeight * 0.88
  }, [])

  /**
   * 切模式只改本屏的渲染方式与输入语义；**模式本身**由 `mangas.viewer` 保存
   * （阅读设置面板里选，`PUT /api/reader/mode`），所以这里不写设置。
   */
  const applyMode = useCallback((next: ReaderModeKey) => {
    if (exitingRef.current || next === modeRef.current) return
    if (isStripMode(next)) pendingJumpRef.current = indexRef.current
    modeRef.current = next
    setMode(next)
    halfRef.current = 0
    setHalf(0)
  }, [])

  const changeZoom = useCallback((next: number) => {
    setZoom((value) => clamp(Math.round((next || value) * 100) / 100, 1, zoomLimit))
  }, [zoomLimit])

  /** Physical side of a tap: in rtl the left side is the next page. */
  const tapPage = useCallback((side: 'left' | 'right') => {
    const forward = direction === 'rtl' ? side === 'left' : side === 'right'
    advance(forward ? 1 : -1)
  }, [direction, advance])

  /**
   * T92：长条模式的点击语义，对齐上游 `WebtoonViewer` 的 tapListener——
   * `MENU` 区切换工具栏、`LEFT/PREV` 向上滚动一屏、`RIGHT/NEXT` 向下滚动一屏。
   * 这里不叠透明按钮（那会挡住原生滚动），而是在滚动容器上按点击位置判区。
   * 长条只有纵向阅读，左右即上下，不随阅读方向翻转。
   */
  const onStripTap = useCallback((event: React.MouseEvent<HTMLDivElement>) => {
    if (tapZoneMode === 'disabled' || exitingRef.current) return
    const target = event.target as HTMLElement | null
    if (target?.closest('button, a, summary, [role="button"], input, label')) return
    const element = stripRef.current
    if (!element || element.clientWidth === 0) return
    const rect = element.getBoundingClientRect()
    const ratio = (event.clientX - rect.left) / rect.width
    const region = tapZoneMode === 'halves'
      ? (ratio < 0.5 ? 'left' : 'right')
      : (ratio < 1 / 3 ? 'left' : ratio > 2 / 3 ? 'right' : 'center')
    if (region === 'center') {
      setChromeHidden((hidden) => !hidden)
      return
    }
    scrollByViewport(region === 'left' ? -1 : 1)
  }, [tapZoneMode, scrollByViewport])

  const wheelAccumulatorRef = useRef(0)
  const wheelLockRef = useRef(0)
  const onWheel = useCallback(
    (event: WheelEvent) => {
      if (isStripMode(modeRef.current)) return
      if (event.ctrlKey || event.metaKey) {
        event.preventDefault()
        changeZoom(zoomRef.current + (event.deltaY < 0 ? 0.25 : -0.25))
        return
      }
      const unit = event.deltaMode === 1 ? 16 : event.deltaMode === 2 ? (stageRef.current?.clientHeight ?? 600) : 1
      // 放大后滚轮用于平移，否则每滚一格就翻页，用户永远看不到放大区域的另一半（T89）。
      // 点击区覆盖层盖在页面上，滚轮的目标不是 .reader-single，原生滚动不会发生；这里手动转交。
      if (zoomRef.current > 1) {
        const scroller = stageRef.current?.querySelector<HTMLElement>('.reader-single')
        if (!scroller) return
        event.preventDefault()
        const beforeTop = scroller.scrollTop
        scroller.scrollTop += event.deltaY * unit
        // 宽图 / 双页在放大后只有横向溢出：纵向滚轮改平移横向，避免滚轮在这个档位毫无反馈。
        if (scroller.scrollTop === beforeTop) scroller.scrollLeft += event.deltaY * unit
        scroller.scrollLeft += event.deltaX * unit
        return
      }
      if (pagesRef.current.kind !== 'ready' || event.altKey || event.shiftKey) return
      const now = Date.now()
      if (now < wheelLockRef.current) return
      wheelAccumulatorRef.current += event.deltaY * unit
      if (Math.abs(wheelAccumulatorRef.current) < 40) return
      const step: 1 | -1 = wheelAccumulatorRef.current > 0 ? 1 : -1
      wheelAccumulatorRef.current = 0
      wheelLockRef.current = now + 220
      advance(step)
    },
    [advance, changeZoom],
  )

  /**
   * 滚轮要能 `preventDefault()`（Ctrl+滚轮缩放不能带着页面一起滚），所以用原生监听器 +
   * `passive: false`；React 的 onWheel 在 17+ 是 passive，调用 preventDefault 会报
   * "Unable to preventDefault inside passive event listener"（T80 验收记录到的既有问题）。
   */
  useEffect(() => {
    if (isStripMode(mode)) return
    const element = stageRef.current
    if (!element) return
    const handler = (event: WheelEvent) => onWheel(event)
    element.addEventListener('wheel', handler, { passive: false })
    return () => element.removeEventListener('wheel', handler)
  }, [mode, onWheel, pages.kind])

  const touchStart = useRef<{ id: number; x: number; y: number } | null>(null)
  const startSwipe = (event: ReactTouchEvent<HTMLDivElement>) => {
    const touch = event.touches[0]
    const interactive = event.target instanceof Element && event.target.closest('button, input, a, select, textarea')
    touchStart.current = event.touches.length === 1 && touch && !interactive
      ? { id: touch.identifier, x: touch.clientX, y: touch.clientY } : null
  }
  const endSwipe = (event: ReactTouchEvent<HTMLDivElement>) => {
    const start = touchStart.current
    touchStart.current = null
    if (!start || event.touches.length || isStripMode(modeRef.current)) return
    if (modeRef.current === 'vertical') {
      const touch = Array.from(event.changedTouches).find((item) => item.identifier === start.id)
      if (!touch) return
      const dy = touch.clientY - start.y
      if (Math.abs(dy) < 48 || Math.abs(dy) <= 1.5 * Math.abs(touch.clientX - start.x)) return
      advance(dy < 0 ? 1 : -1)
      return
    }
    const touch = Array.from(event.changedTouches).find((item) => item.identifier === start.id)
    if (!touch) return
    const dx = touch.clientX - start.x
    if (Math.abs(dx) < 48 || Math.abs(dx) <= 1.5 * Math.abs(touch.clientY - start.y)) return
    const next = direction === 'rtl' ? dx > 0 : dx < 0
    advance(next ? 1 : -1)
  }

  // Let native text fields, jump dialog, IME, browser zoom and other windows own their keys.
  useEffect(() => {
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.defaultPrevented || event.isComposing || event.keyCode === 229 ||
          event.ctrlKey || event.metaKey || event.altKey) return
      const target = event.target instanceof Element ? event.target : null
      const shell = shellRef.current
      if (!shell || shell.querySelector('dialog[open]') ||
          (target && target !== document.body && target !== document.documentElement && !shell.contains(target)) ||
          (target instanceof HTMLElement && target.isContentEditable) ||
          target?.closest('form, input, textarea, select, dialog, [role="dialog"], [role="textbox"], [role="slider"], [role="spinbutton"], [role="combobox"]')) return
      if (event.key === 'Escape') {
        event.preventDefault()
        void exit()
        return
      }
      const current = pagesRef.current
      if (current.kind !== 'ready' || !current.value.pageCount || exitingRef.current) return
      // Space / Shift+Space：桌面阅读最顺手的翻页键（上游手机端没有键盘，这是桌面自己的习惯）。
      // 焦点在按钮/链接上时让给控件本身，避免「翻页 + 触发按钮」双动作。
      if (event.key === ' ' || event.key === 'Spacebar') {
        if (target?.closest('button, a, summary, [role="button"]')) return
        const back = event.shiftKey
        if (isStripMode(modeRef.current)) scrollByViewport(back ? -1 : 1)
        else advance(back ? -1 : 1)
        event.preventDefault()
        return
      }
      const forward: 1 | -1 = direction === 'rtl' ? -1 : 1
      switch (event.key) {
        case 'ArrowLeft': advance(forward === 1 ? -1 : 1); break
        case 'ArrowRight': advance(forward); break
        case 'ArrowUp': if (modeRef.current === 'vertical') advance(-1); break
        case 'ArrowDown': if (modeRef.current === 'vertical') advance(1); break
        case 'Home': goTo(0); break
        case 'End': goTo(current.value.pageCount - 1); break
        case 'PageUp':
        case 'PageDown': {
          const delta: 1 | -1 = event.key === 'PageUp' ? -1 : 1
          if (isStripMode(modeRef.current)) scrollByViewport(delta)
          else advance(delta)
          break
        }
        default: return
      }
      event.preventDefault()
    }
    window.addEventListener('keydown', onKeyDown)
    return () => window.removeEventListener('keydown', onKeyDown)
  }, [direction, exit, advance, goTo, scrollByViewport])

  // 翻页模式预取前后两页，翻页时少一次等待（T89：原来只取 ±1，快速翻页仍会空白）。
  useEffect(() => {
    if (stripMode || pages.kind !== 'ready' || !client) return
    const neighbours = pair && pair.length > 1
      ? [pair[0] - 1, pair[pair.length - 1] + 1]
      : [index - 2, index - 1, index + 1, index + 2]
    for (const neighbour of new Set(neighbours)) {
      const page = pages.value.pages[neighbour]
      if (!page) continue
      const src = client.imageUrl(page.url)
      if (!src) continue
      const preload = new Image()
      preload.src = src
    }
  }, [client, index, stripMode, pages, pair])

  // 长条模式只挂当前页 ±2；滚动到窗口边缘时下一页才开始下载。提前取窗口外一页，少一次空白。
  useEffect(() => {
    if (!stripMode || pages.kind !== 'ready' || !client) return
    for (const neighbour of [index - 3, index + 3]) {
      const page = pages.value.pages[neighbour]
      if (!page) continue
      const src = client.imageUrl(page.url)
      if (!src) continue
      const preload = new Image()
      preload.src = src
    }
  }, [client, index, pages, stripMode])

  // --- 阅读设置面板（上游阅读器内的「阅读模式」页） -------------------------------------------
  const openPanel = useCallback(() => {
    setPanelError(null)
    setPanelOpen(true)
  }, [])

  /** 选模式 = 写这部作品的 `mangas.viewer`（`default` 清回继承），然后立刻应用。 */
  const chooseMode = useCallback(async (key: ReaderModeKey) => {
    if (!client) return
    setPanelBusy(true)
    setPanelError(null)
    try {
      const result = await client.saveReaderMode({ sourceId, mangaUrl, mode: key })
      setViewer(result.viewer)
      if (!result.saved) {
        setPanelError('这部作品还没有数据库行（未打开过详情），模式只对本次阅读生效。')
        applyMode(key === 'default' ? defaultMode : key)
        return
      }
      applyMode(modeFromViewer(result.viewer) ?? defaultMode)
    } catch (error) {
      setPanelError(describeError(error).message)
    } finally {
      setPanelBusy(false)
    }
  }, [applyMode, client, defaultMode, mangaUrl, sourceId])

  /** 页面布局 / 双页切分是全局偏好（上游存在 ReaderPreferences 里，不按作品）。 */
  const persistSetting = useCallback(async (patch: SettingsPatch) => {
    setPanelBusy(true)
    setPanelError(null)
    try {
      if (props.onPatchSettings) {
        await props.onPatchSettings(patch)
      } else if (client) {
        await client.updateSettings(patch)
      }
    } catch (error) {
      setPanelError(describeError(error).message)
    } finally {
      setPanelBusy(false)
    }
  }, [client, props.onPatchSettings])

  const chooseLayout = useCallback((key: ReaderPageLayoutKey) => {
    setLayout(key)
    void persistSetting({ readerPageLayout: key })
  }, [persistSetting])

  const toggleSplit = useCallback((next: boolean) => {
    setSplit(next)
    setHalf(0)
    halfRef.current = 0
    void persistSetting({ readerDualPageSplit: next })
  }, [persistSetting])

  const toggleInvert = useCallback((next: boolean) => {
    setInvert(next)
    void persistSetting({ readerDualPageInvert: next })
  }, [persistSetting])

  /** T81: 图像缩放是全局偏好（上游 `pref_image_scale_type_key`），和页面布局一样走 App 代写。 */
  const chooseImageScale = useCallback((key: ReaderImageScaleKey) => {
    setImageScale(key)
    void persistSetting({ readerImageScale: key })
  }, [persistSetting])

  /** T81: 阅读器主题 — 全局偏好（上游 `pref_reader_theme_key`）。 */
  const chooseTheme = useCallback((key: ReaderThemeKey) => {
    setTheme(key)
    void persistSetting({ readerTheme: key })
  }, [persistSetting])

  /** T81: 显示页码 — 全局偏好（上游 `pref_show_page_number_key`）。 */
  const togglePageNumber = useCallback((next: boolean) => {
    setShowPageNumber(next)
    void persistSetting({ readerShowPageNumber: next })
  }, [persistSetting])

  /**
   * T82: 裁剪白边 — 全局偏好（上游 `crop_borders`）。打开的当下对**已显示**的页补检测一次，
   * 不必等重新加载（和自动背景同样的理由）。
   */
  const toggleCropBorders = useCallback((next: boolean) => {
    setCropBorders(next)
    void persistSetting({ readerCropBorders: next })
    if (!next) return
    const shell = shellRef.current
    if (!shell) return
    const image = shell.querySelector<HTMLImageElement>(
      `.reader-single .reader-page-image, [data-reader-page-index="${index}"] .reader-page-image`,
    )
    if (image && image.complete && image.naturalWidth > 0) {
      setCrops((previous) => (index in previous ? previous : { ...previous, [index]: detectCrop(image) }))
    }
  }, [index, persistSetting])

  /** T83: 灰度 / 反色 — 全局偏好（上游 `pref_grayscale` / `pref_inverted_colors`）。 */
  const toggleGrayscale = useCallback((next: boolean) => {
    setGrayscale(next)
    void persistSetting({ readerGrayscale: next })
  }, [persistSetting])

  const toggleInvertedColors = useCallback((next: boolean) => {
    setInvertedColors(next)
    void persistSetting({ readerInvertedColors: next })
  }, [persistSetting])

  /** T84: 自定义颜色滤镜 — 开关 / 颜色 / 混合模式，都是全局偏好（上游同名键）。 */
  const toggleColorFilter = useCallback((next: boolean) => {
    setColorFilter(next)
    void persistSetting({ readerColorFilter: next })
  }, [persistSetting])

  const chooseColorFilterValue = useCallback((argb: number) => {
    setColorFilterValue(argb)
    void persistSetting({ readerColorFilterValue: argb })
  }, [persistSetting])

  const chooseColorFilterMode = useCallback((key: ReaderColorFilterModeKey) => {
    setColorFilterMode(key)
    void persistSetting({ readerColorFilterMode: key })
  }, [persistSetting])

  /** T86: 长条图像缩放 — 全局偏好（上游 `pref_webtoon_scale_type_key`）。 */
  const chooseWebtoonScale = useCallback((key: ReaderWebtoonScaleKey) => {
    setWebtoonScale(key)
    void persistSetting({ readerWebtoonScale: key })
  }, [persistSetting])

  // --- 渲染 -------------------------------------------------------------------------------
  const currentPage: WireReaderPage | null =
    pages.kind === 'ready' && pageCount > 0 ? (pages.value.pages[index] ?? null) : null

  const windowRange = useMemo(() => {
    if (pages.kind !== 'ready' || pageCount === 0) {
      return { first: 0, last: -1, top: 0, bottom: 0 }
    }
    const current = clamp(index, 0, pageCount - 1)
    const first = Math.max(0, current - WINDOW_RADIUS)
    const last = Math.min(pageCount - 1, current + WINDOW_RADIUS)
    let top = 0
    for (let i = 0; i < first; i += 1) top += slotOf(i)
    let bottom = 0
    for (let i = last + 1; i < pageCount; i += 1) bottom += slotOf(i)
    return { first, last, top: Math.round(top), bottom: Math.round(bottom) }
  }, [slotOf, index, pageCount, pages.kind])

  const renderedPageIndices = useMemo(() => {
    const list: number[] = []
    for (let i = windowRange.first; i <= windowRange.last; i += 1) list.push(i)
    return list
  }, [windowRange.first, windowRange.last])

  /**
   * T81：实际生效的阅读区背景。「自动」用当前页的亮度采样结果（还没采到时先按黑色），
   * 其它档位就是设置值本身。
   */
  const effectiveTheme: ReaderThemeKey =
    theme === 'automatic' ? (autoShade[index] ?? 'black') : theme

  const saveLabel = (() => {    switch (saveState.kind) {
      case 'saving':
        return '正在保存位置…'
      case 'saved':
        return `已保存第 ${saveState.pageIndex + 1} 页`
      case 'not-saved':
        return '本次进度未保存'
      case 'error':
        return '进度保存失败'
      default:
        return pageCount > 0 ? '等待读取保存结果' : '未开始阅读'
    }
  })()

  const stateAttr =
    pages.kind === 'ready' ? (pageCount === 0 ? 'empty' : 'ready') : pages.kind
  const savedAttr =
    saveState.kind === 'saved'
      ? 'saved'
      : saveState.kind === 'not-saved'
        ? 'not-saved'
        : saveState.kind

  const imageFor = (page: WireReaderPage): string | null => client?.imageUrl(page.url) ?? null
  const retryKeyFor = (pageIndex: number): number => retryKeys.get(pageIndex) ?? 0

  const resume = pages.kind === 'ready' ? pages.value.progress?.pageIndex : undefined
  const resumeIndex = typeof resume === 'number' && resume > 0 && resume < pageCount ? resume : null
  const imageSrc = currentPage ? imageFor(currentPage) : null
  const imageKey = `${chapterUrl}:${index}:${retryKeyFor(index)}`

  /** 双页切分时半个跨页图的显示尺寸：按舞台等比放下一半（不靠 transform）。 */
  const halfGeometry = (() => {
    if (!splitView || stageSize.width <= 0 || stageSize.height <= 0) return null
    const halfAspect = Math.max(0.05, aspectOf(index) / 2)
    const height = Math.min(stageSize.height, stageSize.width / halfAspect)
    const width = height * halfAspect
    return { width: Math.round(width), height: Math.round(height) }
  })()

  /**
   * T84: 自定义颜色滤镜的叠加层。只在开关打开时渲染；`标准` 用 `normal`（半透明前景），
   * 其余模式与上游 `BlendMode` 同名（multiply / screen / overlay / lighten / darken）。
   */
  const tint = colorFilter
    ? {
        background: cssRgbaFromArgb(colorFilterValue),
        blend: (colorFilterMode === 'default' ? 'normal' : colorFilterMode) as CSSProperties['mixBlendMode'],
      }
    : null

  /**
   * T82/T84: 页面显示的几何。三种情况接管渲染：
   *  - 开了裁剪且已检测出白边（T82）；
   *  - 开了颜色滤镜（需要一块与页面等大的盒子放叠加层，T84）；
   * 都没有就返回 null，走原来的 CSS 路径（几何零风险）。
   */
  const pageGeometry = (pageIndex: number, boxWidth: number, boxHeight: number) => {
    const size = sizes[pageIndex]
    if (!size || boxWidth <= 0 || boxHeight <= 0) return null
    const useCrop = cropBorders
    const insets = crops[pageIndex]
    if (useCrop && !insets) return null
    if (!useCrop && !tint) return null
    if (imageScale === 'stretch') {
      if (useCrop) return null
      return {
        box: { width: Math.floor(boxWidth), height: Math.floor(boxHeight) },
        img: { width: Math.floor(boxWidth), height: Math.floor(boxHeight), left: 0, top: 0, fill: true },
      }
    }
    const left = useCrop ? insets!.left : 0
    const top = useCrop ? insets!.top : 0
    const right = useCrop ? insets!.right : 0
    const bottom = useCrop ? insets!.bottom : 0
    const cropWidth = size.w * (1 - left - right)
    const cropHeight = size.h * (1 - top - bottom)
    if (cropWidth < 2 || cropHeight < 2) return null
    let scale: number
    if (imageScale === 'fit_width') scale = boxWidth / cropWidth
    else if (imageScale === 'fit_height') scale = boxHeight / cropHeight
    else if (imageScale === 'original_size') scale = 1
    else {
      scale = Math.min(boxWidth / cropWidth, boxHeight / cropHeight)
      // 不裁剪时不放大（与 CSS 路径的观感一致）；裁剪是把画面重新构图，允许放大。
      if (!useCrop) scale = Math.min(scale, 1)
    }
    scale *= zoom
    return {
      box: { width: Math.floor(cropWidth * scale), height: Math.floor(cropHeight * scale) },
      img: {
        width: Math.ceil(size.w * scale),
        height: Math.ceil(size.h * scale),
        left: -Math.floor(left * size.w * scale),
        top: -Math.floor(top * size.h * scale),
        fill: false,
      },
    }
  }

  const croppedImage = (
    pageIndex: number,
    src: string,
    geometry: NonNullable<ReturnType<typeof pageGeometry>>,
    alt: string,
  ) => {
    const key = `${chapterUrl}:${pageIndex}:${retryKeyFor(pageIndex)}:box`
    return (
      <div
        className="reader-crop"
        data-reader-crop={cropBorders ? pageIndex : undefined}
        style={{ width: `${geometry.box.width}px`, height: `${geometry.box.height}px` }}
      >
        <img
          key={key}
          className="reader-page-image is-cropped"
          style={{
            left: `${geometry.img.left}px`,
            top: `${geometry.img.top}px`,
            width: `${geometry.img.width}px`,
            height: `${geometry.img.height}px`,
            objectFit: geometry.img.fill ? 'fill' : undefined,
          }}
          src={src}
          crossOrigin="anonymous"
          alt={alt}
          draggable={false}
          onLoad={(event) => {
            rememberImage(pageIndex, event.currentTarget)
            setLoadedImage(key)
          }}
          onError={() => handleImageError(pageIndex)}
        />
        {tint && (
          <span
            className="reader-tint"
            data-reader-tint={colorFilterMode}
            style={{ background: tint.background, mixBlendMode: tint.blend }}
          />
        )}
        {/* 裁剪路径以前没有载入提示：切页那一帧只有底色，看起来像「没加载出来」。 */}
        {loadedImage !== key && (
          <span className="reader-image-wait" data-reader-image-wait={pageIndex}>
            正在载入第 {pageIndex + 1} 页…
          </span>
        )}
      </div>
    )
  }

  const pagedContent = () => {
    if (splitView && imageSrc && halfGeometry) {
      // RTL 先读右半（上游在 RTL 下整章页序反转，切半也跟着反转）；「反向」再翻一次。
      const rightFirst = direction === 'rtl' ? !invert : invert
      const showRightHalf = half === 0 ? rightFirst : !rightFirst
      return (
        <div
          className="reader-half"
          data-reader-half={half}
          data-reader-half-side={showRightHalf ? 'right' : 'left'}
          style={{ width: `${halfGeometry.width}px`, height: `${halfGeometry.height}px` }}
        >
          <img
            key={`${imageKey}:${half}`}
            className="reader-page-image is-half"
            style={{ width: `${halfGeometry.width * 2}px`, height: `${halfGeometry.height}px`, left: showRightHalf ? `${-halfGeometry.width}px` : '0px' }}
            src={imageSrc}
            crossOrigin="anonymous"
            alt={`第 ${index + 1} 页${showRightHalf ? '右半' : '左半'}`}
            draggable={false}
            onLoad={(event) => rememberImage(index, event.currentTarget)}
            onError={() => handleImageError(index)}
          />
          {tint && (
            <span className="reader-tint" data-reader-tint={colorFilterMode}
              style={{ background: tint.background, mixBlendMode: tint.blend }} />
          )}
        </div>
      )
    }
    if (pair && pair.length > 1) {
      // RTL：先读的一页在右边，所以视觉顺序反过来（上游由 pager 的页序负责这件事）。
      const visualPair = direction === 'rtl' ? [...pair].reverse() : pair
      return (
        <div className={`reader-spread${zoom > 1 ? ' is-zoomed' : ''}`} data-reader-pair={pair.join(',')}>
          {visualPair.map((pageIndex) => {
            const page = pages.kind === 'ready' ? pages.value.pages[pageIndex] : undefined
            const src = page ? imageFor(page) : null
            const geometry = src ? pageGeometry(pageIndex, (singleSize.width || stageSize.width) / 2, singleSize.height || stageSize.height) : null
            return (
              <div className="reader-spread-cell" key={`spread-${pageIndex}`} data-reader-spread-page={pageIndex}>
                {src && !failedPages.has(pageIndex) ? (
                  geometry ? croppedImage(pageIndex, src, geometry, `第 ${pageIndex + 1} 页`)
                    : (
                      <img
                        key={`${chapterUrl}:${pageIndex}:${retryKeyFor(pageIndex)}`}
                        className="reader-page-image is-spread"
                        src={src}
                        crossOrigin="anonymous"
                        alt={`第 ${pageIndex + 1} 页`}
                        draggable={false}
                        onLoad={(event) => rememberImage(pageIndex, event.currentTarget)}
                        onError={() => handleImageError(pageIndex)}
                      />
                    )
                ) : (
                  <div className="reader-page-failed" data-reader-page-failed={pageIndex}>
                    <p className="reader-error-title">{src ? `第 ${pageIndex + 1} 页图片未能载入` : `第 ${pageIndex + 1} 页没有图片地址`}</p>
                    <button type="button" className="btn-ghost" onClick={() => src ? retryPage(pageIndex) : setRetryTick((t) => t + 1)}>
                      {src ? '重试此页' : '重新读取本章'}
                    </button>
                  </div>
                )}
              </div>
            )
          })}
        </div>
      )
    }
    const singleGeometry = imageSrc && !failedPages.has(index)
      ? pageGeometry(index, singleSize.width || stageSize.width, singleSize.height || stageSize.height)
      : null
    if (imageSrc && !failedPages.has(index) && singleGeometry) {
      return croppedImage(index, imageSrc, singleGeometry, `第 ${index + 1} 页`)
    }
    return imageSrc && !failedPages.has(index) ? (
      <>
        <img key={imageKey} className={zoom > 1 ? 'reader-page-image is-zoomed' : 'reader-page-image'} src={imageSrc} crossOrigin="anonymous" alt={`第 ${index + 1} 页`}
          draggable={false} onLoad={(event) => { rememberImage(index, event.currentTarget); setLoadedImage(imageKey) }} onError={() => handleImageError(index)} />
        {loadedImage !== imageKey && <span className="reader-image-wait">正在载入第 {index + 1} 页…</span>}
      </>
    ) : (
      <div className="reader-page-failed" data-reader-page-failed={index}>
        <p className="reader-error-title">{imageSrc ? `第 ${index + 1} 页图片未能载入` : `第 ${index + 1} 页没有图片地址`}</p>
        <button type="button" className="btn-ghost" onClick={() => imageSrc ? retryPage(index) : setRetryTick((t) => t + 1)}>
          {imageSrc ? '重试此页' : '重新读取本章'}
        </button>
      </div>
    )
  }

  return (
    <div ref={shellRef} tabIndex={-1} role="region" aria-label="漫画阅读器"
      className={`reader-shell${chromeHidden ? ' is-chrome-hidden' : ''}`}
      data-reader-state={stateAttr}
      data-reader-chrome={chromeHidden ? 'hidden' : 'shown'}
      data-reader-zoom={zoom}
      data-reader-tap-zones={tapZoneMode}
      data-reader-mode={mode}
      data-reader-layout={layout}
      data-reader-double={doubleOn ? 'on' : 'off'}
      data-reader-split={split ? 'on' : 'off'}
      data-reader-half={half}
      data-reader-pair={pair ? pair.join(',') : String(index)}
      data-reader-shift={shiftDoublePage ? 'on' : 'off'}
      data-reader-viewer={viewer}
      data-reader-scale={imageScale}
      data-reader-theme={effectiveTheme}
      data-reader-theme-choice={theme}
      data-reader-pagenum={showPageNumber ? 'on' : 'off'}
      data-reader-crop={cropBorders ? 'on' : 'off'}
      data-reader-grayscale={grayscale ? 'on' : 'off'}
      data-reader-invert={invertedColors ? 'on' : 'off'}
      data-reader-color-filter={colorFilter ? 'on' : 'off'}
      data-reader-color-filter-mode={colorFilter ? colorFilterMode : 'off'}
      data-reader-webtoon-scale={webtoonScale}
      data-reader-crop-insets={
        crops[index] ? `${crops[index]!.left.toFixed(3)},${crops[index]!.top.toFixed(3)},${crops[index]!.right.toFixed(3)},${crops[index]!.bottom.toFixed(3)}` : 'none'
      }
      data-reader-index={index}
      data-reader-page-count={pageCount}
      data-reader-dom-pages={stripMode ? renderedPageIndices.length : pair ? pair.length : pageCount > 0 ? 1 : 0}
      data-reader-window-first={stripMode ? windowRange.first : index}
      data-reader-window-last={stripMode ? windowRange.last : index}
      data-reader-saved={savedAttr}
      data-reader-direction={direction}
      data-reader-chapter={chapterUrl}
    >
      <header className="reader-bar">
        <button
          type="button"
          className="btn-ghost reader-back"
          data-action="reader-exit"
          disabled={exiting}
          onClick={() => void exit()}
        >
          <Icon name="chevron-left" size={15} /> {exiting ? '正在返回…' : '返回详情'}
        </button>
        <div className="reader-titles">
          <p className="reader-eyebrow" title={sourceName ? `${mangaTitle} · ${sourceName}` : mangaTitle}>
            {mangaTitle}{sourceName ? ` · ${sourceName}` : ''}
          </p>
          <h2 className="reader-chapter-name" data-reader-chapter-name title={chapterName ?? undefined}>
            {chapterName ?? '（未命名章节）'}
          </h2>
        </div>
        <div className="reader-modes">
          <span className="reader-mode-badge" data-reader-mode-badge title="当前阅读模式">
            {mode === 'default' ? defaultMode : modeLabelOf(mode)}
          </span>
        </div>
      </header>

      {pages.kind === 'loading' && (
        <div className="reader-loading" role="status" aria-busy="true">
          <span className="reader-loading-mark" aria-hidden="true" />
          <p className="reader-error-title">正在打开章节…</p>
        </div>
      )}

      {pages.kind === 'error' && (
        <div className="reader-error" role="alert" data-reader-error>
          <p className="reader-error-title">暂时打不开这一章</p>
          <p className="reader-note">{pages.detail?.includes('chapter_not_found')
            ? '来源中找不到这个章节。可以返回详情，重新选择章节。'
            : pages.detail?.includes('chapter_offline') ? '目前无法在线读取，也没有可用的本地页面。可以在连接恢复后重试。'
            : '没有读到本章的页列表。你可以重试，也可以返回详情选其他章节。'}</p>
          <div className="reader-actions">
            <button type="button" className="btn-primary" data-action="reader-retry" onClick={() => setRetryTick((t) => t + 1)}>重试本章</button>
            <button type="button" className="btn-ghost" onClick={() => void exit()}>返回详情</button>
          </div>
          <details className="reader-error-details"><summary>查看错误详情</summary><p>{pages.message}</p>{pages.detail && <p>{pages.detail}</p>}</details>
        </div>
      )}

      {pages.kind === 'ready' && pageCount === 0 && (
        <div className="reader-error" data-reader-empty>
          <p className="reader-error-title">这一章还没有可读页面</p>
          <p className="reader-note">来源返回了 0 页。可以重新读取，或返回详情选其他章节。</p>
          <div className="reader-actions">
            <button type="button" className="btn-primary" onClick={() => void exit()}>返回详情</button>
            <button type="button" className="btn-ghost" data-action="reader-retry" onClick={() => setRetryTick((t) => t + 1)}>重新读取</button>
          </div>
        </div>
      )}

      {pages.kind === 'ready' && pageCount > 0 && !stripMode && (
        <div className="reader-stage" data-reader-stage ref={stageRef} onTouchStart={startSwipe}
          onTouchEnd={endSwipe} onTouchCancel={() => { touchStart.current = null }}>
          {tapZoneMode !== 'disabled' && (
            <div className="reader-tap-zones" data-reader-zones={tapZoneMode}>
              {tapZoneMode === 'halves' ? (
                <>
                  <button type="button" className="reader-zone is-left" data-zone="left" aria-label="上一页"
                    onClick={() => tapPage('left')} />
                  <button type="button" className="reader-zone is-right" data-zone="right" aria-label="下一页"
                    onClick={() => tapPage('right')} />
                </>
              ) : (
                <>
                  <button type="button" className="reader-zone is-left" data-zone="left" aria-label="上一页"
                    onClick={() => tapPage('left')} />
                  <button type="button" className="reader-zone is-center" data-zone="center" aria-label="切换工具栏"
                    onClick={() => setChromeHidden((hidden) => !hidden)} />
                  <button type="button" className="reader-zone is-right" data-zone="right" aria-label="下一页"
                    onClick={() => tapPage('right')} />
                </>
              )}
            </div>
          )}
          <div ref={singleRef} className={`reader-single is-scale-${imageScale}${zoom > 1 ? ' has-zoom' : ''}`} style={{ '--reader-zoom': zoom } as CSSProperties}>
            {pagedContent()}
          </div>
        </div>
      )}

      {pages.kind === 'ready' && pageCount > 0 && stripMode && (
        <div
          className={`reader-strip${stripGap > 0 ? ' has-gap' : ''}`}
          ref={stripRef}
          onScroll={onStripScroll}
          onClick={onStripTap}
          data-reader-strip
          data-reader-gap={stripGap}
          tabIndex={0}
          role="region" aria-label="连续阅读，向下滚动翻页"
        >
          <div className="reader-spacer" style={{ height: `${windowRange.top}px` }} aria-hidden="true" />
          {renderedPageIndices.map((pageIndex) => {
            const page = pages.value.pages[pageIndex]
            const src = page ? imageFor(page) : null
            return (
              <div
                className="reader-strip-page"
                key={pageIndex}
                data-reader-page-index={pageIndex}
                style={{
                  height: `${heightOf(pageIndex)}px`,
                  width: `${stripPageWidth()}px`,
                  // 目标宽高比档位可能比默认的 920 上限更宽，交给内联宽度决定。
                  maxWidth: webtoonScale === 'fit' ? undefined : 'none',
                }}
              >
                {!src || failedPages.has(pageIndex) ? (
                  <div className="reader-page-failed" data-reader-page-failed={pageIndex}>
                    <span>{src ? `第 ${pageIndex + 1} 页图片未能载入` : `第 ${pageIndex + 1} 页没有图片地址`}</span>
                    <button type="button" className="btn-ghost" onClick={() => src ? retryPage(pageIndex) : setRetryTick((t) => t + 1)}>
                      {src ? '重试此页' : '重新读取本章'}
                    </button>
                  </div>
                ) : (
                  <img
                    key={`strip-${pageIndex}-${retryKeyFor(pageIndex)}`}
                    className="reader-page-image is-continuous"
                    src={src}
                    crossOrigin="anonymous"
                    alt={`第 ${pageIndex + 1} 页`}
                    draggable={false}
                    onLoad={(event) => sampleShade(pageIndex, event.currentTarget)}
                    onError={() => handleImageError(pageIndex)}
                  />
                )}
                {tint && src && !failedPages.has(pageIndex) && (
                  <span className="reader-tint" data-reader-tint={colorFilterMode}
                    style={{ background: tint.background, mixBlendMode: tint.blend }} />
                )}
              </div>
            )
          })}
          <div
            className="reader-spacer"
            style={{ height: `${windowRange.bottom}px` }}
            aria-hidden="true"
          />
        </div>
      )}

      {pages.kind === 'ready' && pageCount > 0 && showPageNumber && (
        <div className="reader-pagenum" data-reader-pagenum-text aria-hidden="true">
          {index + 1} / {pageCount}
        </div>
      )}

      <ReaderControls index={index} count={pageCount} resumeIndex={resumeIndex} mode={mode} direction={direction}
        pageLayout={layout} doubleOn={doubleOn} split={split}
        endReached={pair ? pair[pair.length - 1] >= pageCount - 1 : false}
        shiftDoublePage={shiftDoublePage}
        onToggleShift={() => setShiftDoublePage((value) => !value)}
        atStart={index === 0 && half === 0}
        zoom={zoom} maxZoom={zoomLimit} onZoom={changeZoom}
        saving={savedAttr} saveLabel={saveLabel} exiting={exiting}
        saveDetail={saveState.kind === 'error' ? saveState.message : saveState.kind === 'not-saved' ? '引擎未确认保存本次位置。' : undefined}
        onJump={goTo} onExit={() => void exit()} onOpenSettings={openPanel}
        onPrev={() => advance(-1)} onNext={() => advance(1)}
        previousChapter={previousChapter?.name ?? null} nextChapter={nextChapter?.name ?? null}
        onPreviousChapter={previousChapter ? () => void switchChapter(previousChapter) : undefined}
        onNextChapter={nextChapter ? () => void switchChapter(nextChapter) : undefined}
        chapterPosition={chapterIndex >= 0 && chapters.length > 0 ? `${chapterIndex + 1}/${chapters.length}` : null} />

      <ReaderSettingsPanel
        open={panelOpen}
        onClose={() => setPanelOpen(false)}
        mode={mode}
        viewerMode={modeFromViewer(viewer)}
        defaultMode={defaultMode}
        layout={layout}
        split={split}
        invert={invert}
        imageScale={imageScale}
        theme={theme}
        showPageNumber={showPageNumber}
        cropBorders={cropBorders}
        grayscale={grayscale}
        invertedColors={invertedColors}
        colorFilter={colorFilter}
        colorFilterValue={colorFilterValue}
        colorFilterMode={colorFilterMode}
        webtoonScale={webtoonScale}
        busy={panelBusy}
        error={panelError}
        onSelectMode={(key) => void chooseMode(key)}
        onSelectLayout={chooseLayout}
        onToggleSplit={toggleSplit}
        onToggleInvert={toggleInvert}
        onSelectImageScale={chooseImageScale}
        onSelectTheme={chooseTheme}
        onTogglePageNumber={togglePageNumber}
        onToggleCropBorders={toggleCropBorders}
        onToggleGrayscale={toggleGrayscale}
        onToggleInvertedColors={toggleInvertedColors}
        onToggleColorFilter={toggleColorFilter}
        onSelectColorFilterValue={chooseColorFilterValue}
        onSelectColorFilterMode={chooseColorFilterMode}
        onSelectWebtoonScale={chooseWebtoonScale}
      />
    </div>
  )
}

/**
 * 外观 / 设置的纯函数层（T58）。
 *
 * 两条边界：
 *  1. 主题与预设**只改 CSS 变量**，不改任何宽度来源，不动内容列（840 / 1440 / 180 常量仍在 global.css）。
 *  2. 引擎里的 `themePreset` 在 Compose 侧会解析成完整 Material ColorScheme；这个 React 外壳只取
 *     「强调色」这一层，并在设置页如实写明。不假装整套调色板都搬过来了。
 *
 * 动效约束（T40）：只改颜色，不使用 transform / opacity / animation；颜色变化不产生合成层。
 */

import type { WireSettings } from './engine'

export type ThemeModeKey = 'system' | 'light' | 'dark'
export type ResolvedTheme = 'light' | 'dark'

/** 引擎 `ThemePreset` 的 8 个 key（T57 §2.5）；本外壳按强调色映射，见文件头。 */
export const THEME_PRESET_OPTIONS: ReadonlyArray<{ key: string; label: string; swatch: string }> = [
  { key: 'default', label: '默认', swatch: '#d3c0ff' },
  { key: 'dynamic', label: '跟随系统', swatch: '#8ab4ff' },
  { key: 'custom', label: '自定义', swatch: '#7ad0c0' },
  { key: 'cottoncandy', label: '棉花糖', swatch: '#f5a9d0' },
  { key: 'mocha', label: '摩卡', swatch: '#d8a97f' },
  { key: 'catppuccin', label: '猫布奇诺', swatch: '#cba6f7' },
  { key: 'green_apple', label: '青苹果', swatch: '#a9d18e' },
  { key: 'lavender', label: '薰衣草', swatch: '#b3a4ff' },
]

export const THEME_MODE_OPTIONS: ReadonlyArray<{ key: ThemeModeKey; label: string }> = [
  { key: 'system', label: '跟随系统' },
  { key: 'light', label: '浅色' },
  { key: 'dark', label: '深色' },
]

/**
 * T79: the six upstream reading modes (`ReaderDisplayMode`), in upstream order. The keys are the
 * stored preference keys the engine's `/api/settings` reports, and `default` means "inherit the
 * global default" — it is only selectable per work, never as the global default itself.
 */
export type ReaderModeKey = 'default' | 'ltr' | 'rtl' | 'vertical' | 'webtoon' | 'continuous_vertical'

export const READER_MODE_OPTIONS: ReadonlyArray<{ key: ReaderModeKey; label: string }> = [
  { key: 'default', label: '跟随默认' },
  { key: 'ltr', label: '从左到右' },
  { key: 'rtl', label: '从右到左' },
  { key: 'vertical', label: '竖向' },
  { key: 'webtoon', label: '长条' },
  { key: 'continuous_vertical', label: '持续竖向' },
]

/** The five concrete modes: what the global default can be set to (upstream drops `DEFAULT`). */
export const READER_CONCRETE_MODE_OPTIONS: ReadonlyArray<{ key: ReaderModeKey; label: string }> =
  READER_MODE_OPTIONS.filter((option) => option.key !== 'default')

/** T79: 页面布局 — upstream `page_layout` (0 单页 / 1 双页 / 2 自动). */
export type ReaderPageLayoutKey = 'single' | 'double' | 'automatic'

export const READER_PAGE_LAYOUT_OPTIONS: ReadonlyArray<{ key: ReaderPageLayoutKey; label: string }> = [
  { key: 'single', label: '单页' },
  { key: 'double', label: '双页' },
  { key: 'automatic', label: '自动' },
]

/** True for the two webtoon-style modes: one scrolling strip instead of a pager. */
export function isStripMode(mode: ReaderModeKey): boolean {
  return mode === 'webtoon' || mode === 'continuous_vertical'
}

/**
 * T80：图像缩放（上游 `ReaderPreferences.imageScaleType()`，键 `pref_image_scale_type_key`，
 * 默认 `fit_screen`）。上游的第六档 `smart_fit` 是 Komikku 分支自带的、语义在源码里查不实，
 * 这里不提供——宁可少一档，也不给一个猜出来的开关。
 */
export type ReaderImageScaleKey = 'fit_screen' | 'stretch' | 'fit_width' | 'fit_height' | 'original_size'

export const READER_IMAGE_SCALE_OPTIONS: ReadonlyArray<{ key: ReaderImageScaleKey; label: string }> = [
  { key: 'fit_screen', label: '适应屏幕' },
  { key: 'stretch', label: '拉伸' },
  { key: 'fit_width', label: '适应宽度' },
  { key: 'fit_height', label: '适应高度' },
  { key: 'original_size', label: '原始尺寸' },
]

/** 图像缩放的兜底：未知值按上游默认的「适应屏幕」处理。 */
export function readerImageScaleOrDefault(raw: string | null | undefined): ReaderImageScaleKey {
  const match = READER_IMAGE_SCALE_OPTIONS.find((option) => option.key === raw)
  return match ? match.key : 'fit_screen'
}

/**
 * T81：阅读器主题（上游 `pref_reader_theme_key`，默认黑色背景）。上游的顺序是
 * 黑色 / 灰色 / 白色 / 自动，值分别是 1 / 2 / 0 / 3。
 */
export type ReaderThemeKey = 'white' | 'black' | 'gray' | 'automatic'

export const READER_THEME_OPTIONS: ReadonlyArray<{ key: ReaderThemeKey; label: string }> = [
  { key: 'black', label: '黑色背景' },
  { key: 'gray', label: '灰色背景' },
  { key: 'white', label: '白色背景' },
  { key: 'automatic', label: '自动背景' },
]

/** 阅读器主题的兜底：上游默认是黑色背景。 */
export function readerThemeOrDefault(raw: string | null | undefined): ReaderThemeKey {
  const match = READER_THEME_OPTIONS.find((option) => option.key === raw)
  return match ? match.key : 'black'
}

/**
 * T84：自定义颜色滤镜的混合模式（上游 `ReaderPreferences.ColorFilterMode`，键
 * `color_filter_mode`，值是列表下标）。上游用 Android `BlendMode`，这里用同名的 CSS
 * `mix-blend-mode`；「标准」对应「颜色直接叠在页图上」，即 `normal` + 半透明前景。
 */
export type ReaderColorFilterModeKey = 'default' | 'multiply' | 'screen' | 'overlay' | 'lighten' | 'darken'

export const READER_COLOR_FILTER_MODES: ReadonlyArray<{ key: ReaderColorFilterModeKey; label: string }> = [
  { key: 'default', label: '标准' },
  { key: 'multiply', label: '相乘' },
  { key: 'screen', label: '滤色' },
  { key: 'overlay', label: '叠加' },
  { key: 'lighten', label: '变亮' },
  { key: 'darken', label: '变暗' },
]

export function readerColorFilterModeOrDefault(raw: string | null | undefined): ReaderColorFilterModeKey {
  const match = READER_COLOR_FILTER_MODES.find((option) => option.key === raw)
  return match ? match.key : 'default'
}

/** ARGB（引擎的 Long）→ 颜色选择器要的 `#rrggbb`。 */
export function rgbHexFromArgb(argb: number): string {
  const value = (Number.isFinite(argb) ? argb : 0) >>> 0
  return `#${[(value >> 16) & 0xff, (value >> 8) & 0xff, value & 0xff]
    .map((channel) => channel.toString(16).padStart(2, '0'))
    .join('')}`
}

/** 颜色 + 透明度 → ARGB（引擎存 Long）。 */
export function argbFromRgbHex(hex: string, alpha: number): number {
  const match = /^#?([0-9a-f]{6})$/i.exec(hex.trim())
  const rgb = match ? Number.parseInt(match[1], 16) : 0xff0000
  const a = Math.max(0, Math.min(255, Math.round(alpha)))
  return (((a << 24) | rgb) >>> 0)
}

/** ARGB → `rgba(r, g, b, a)`，用于页图上的颜色叠加层。 */
export function cssRgbaFromArgb(argb: number): string {
  const value = (Number.isFinite(argb) ? argb : 0) >>> 0
  const a = (value >>> 24) & 0xff
  const r = (value >> 16) & 0xff
  const g = (value >> 8) & 0xff
  const b = value & 0xff
  return `rgba(${r}, ${g}, ${b}, ${(a / 255).toFixed(4)})`
}

/**
 * T86：长条模式的图像缩放（上游 `ReaderPreferences.WebtoonScaleType`，键
 * `pref_webtoon_scale_type_key`，默认 `fit`）。非 fit 档把页面宽度定成「视口高 × 比例」，
 * 让一屏看起来是 4:3 / 3:2 / 16:9 / 20:9。
 */
export type ReaderWebtoonScaleKey = 'fit' | '4_3' | '3_2' | '16_9' | '20_9'

export const READER_WEBTOON_SCALE_OPTIONS: ReadonlyArray<{ key: ReaderWebtoonScaleKey; label: string }> = [
  { key: 'fit', label: '适应宽度' },
  { key: '4_3', label: '4:3' },
  { key: '3_2', label: '3:2' },
  { key: '16_9', label: '16:9' },
  { key: '20_9', label: '20:9' },
]

/** 目标宽高比（页宽 / 页高）；`fit` 没有固定比例。 */
export const READER_WEBTOON_SCALE_RATIO: Record<ReaderWebtoonScaleKey, number> = {
  fit: 0,
  '4_3': 3 / 4,
  '3_2': 2 / 3,
  '16_9': 9 / 16,
  '20_9': 9 / 20,
}

export function readerWebtoonScaleOrDefault(raw: string | null | undefined): ReaderWebtoonScaleKey {
  const match = READER_WEBTOON_SCALE_OPTIONS.find((option) => option.key === raw)
  return match ? match.key : 'fit'
}

/**
 * The engine's stored default mode → a concrete `ReaderModeKey`. 引擎不会把 `default` 存在
 * 全局默认里（那是「沿用上一次」的语义，写进全局就自相矛盾了）；万一读到未知值，
 * 回落上游的默认方向（从右到左）。
 */
export function readerModeOrDefault(raw: string | null | undefined): ReaderModeKey {
  const match = READER_CONCRETE_MODE_OPTIONS.find((option) => option.key === raw)
  return match ? match.key : 'rtl'
}

/** 页面布局的兜底：未知值按单页处理。 */
export function readerLayoutOrDefault(raw: string | null | undefined): ReaderPageLayoutKey {
  const match = READER_PAGE_LAYOUT_OPTIONS.find((option) => option.key === raw)
  return match ? match.key : 'single'
}

interface AccentPalette {
  accent: string
  soft: string
  line: string
  on: string
}

const PRESET_ACCENTS: Record<string, string> = {
  default: '#d3c0ff',
  dynamic: '#8ab4ff',
  custom: '#7ad0c0',
  cottoncandy: '#f5a9d0',
  mocha: '#d8a97f',
  catppuccin: '#cba6f7',
  green_apple: '#a9d18e',
  lavender: '#b3a4ff',
}

function clampChannel(value: number): number {
  return Math.min(255, Math.max(0, Math.round(value)))
}

/** ARGB（引擎的 `customThemeSeed`，Long）→ `#rrggbb`。 */
export function hexFromArgb(seed: number): string {
  const rgb = Number.isFinite(seed) ? seed >>> 0 : 0
  const r = (rgb >> 16) & 0xff
  const g = (rgb >> 8) & 0xff
  const b = rgb & 0xff
  return `#${[r, g, b].map((v) => v.toString(16).padStart(2, '0')).join('')}`
}

/** `#rrggbb` → 引擎的 ARGB Long（0xFFrrggbb，正好落在 Number 安全整数内）。 */
export function argbFromHex(hex: string): number {
  const match = /^#?([0-9a-f]{6})$/i.exec(hex.trim())
  if (!match) return 0xff2196f3
  return (0xff000000 + Number.parseInt(match[1], 16)) >>> 0
}

function relativeLuminance(hex: string): number {
  const match = /^#?([0-9a-f]{6})$/i.exec(hex)
  if (!match) return 0
  const value = Number.parseInt(match[1], 16)
  const channels = [(value >> 16) & 0xff, (value >> 8) & 0xff, value & 0xff].map((c) => {
    const s = c / 255
    return s <= 0.03928 ? s / 12.92 : ((s + 0.055) / 1.055) ** 2.4
  })
  return 0.2126 * channels[0] + 0.7152 * channels[1] + 0.0722 * channels[2]
}

function withAlpha(hex: string, alpha: number): string {
  const match = /^#?([0-9a-f]{6})$/i.exec(hex)
  if (!match) return `rgba(211, 192, 255, ${alpha})`
  const value = Number.parseInt(match[1], 16)
  const r = clampChannel((value >> 16) & 0xff)
  const g = clampChannel((value >> 8) & 0xff)
  const b = clampChannel(value & 0xff)
  return `rgba(${r}, ${g}, ${b}, ${alpha})`
}

function darken(hex: string, factor: number): string {
  const match = /^#?([0-9a-f]{6})$/i.exec(hex)
  if (!match) return hex
  const value = Number.parseInt(match[1], 16)
  const channels = [(value >> 16) & 0xff, (value >> 8) & 0xff, value & 0xff]
    .map((c) => clampChannel(c * factor))
    .map((c) => c.toString(16).padStart(2, '0'))
  return `#${channels.join('')}`
}

/**
 * T91: 预设强调色是给深色主题挑的浅色（#d3c0ff 在 #fffdf9 上只有 1.6:1）。
 * 浅色主题下按亮度把强调色压暗到达标区间，色相不变；深色主题原样保留。
 */
function readableAccent(accent: string, theme: ResolvedTheme): string {
  if (theme !== 'light') return accent
  let value = accent
  for (let step = 0; step < 12 && relativeLuminance(value) > 0.3; step += 1) {
    value = darken(value, 0.86)
  }
  return value
}

function paletteFor(settings: WireSettings, theme: ResolvedTheme): AccentPalette {
  const preset = settings.themePreset in PRESET_ACCENTS ? settings.themePreset : 'default'
  const raw =
    preset === 'custom' ? hexFromArgb(settings.customThemeSeed) : PRESET_ACCENTS[preset]
  const accent = readableAccent(raw, theme)
  // 强调色上的文字：亮色底用深色字，暗色底用亮色字（不靠猜，按相对亮度判）。
  const on = relativeLuminance(accent) > 0.42 ? '#1b1424' : '#f7f4fb'
  return { accent, soft: withAlpha(accent, 0.16), line: withAlpha(accent, 0.46), on }
}

export function resolveTheme(mode: string): ResolvedTheme {
  if (mode === 'light') return 'light'
  if (mode === 'dark') return 'dark'
  try {
    return window.matchMedia('(prefers-color-scheme: light)').matches ? 'light' : 'dark'
  } catch {
    return 'dark'
  }
}

/**
 * 把设置里的外观字段落到 `<html>` 上：
 *  - `data-theme`     light / dark（system 已解析）
 *  - `data-preset`    8 个预设 key（CSS 与验收脚本都读它）
 *  - `data-amoled`    纯黑只在深色下生效（浅色下引擎也忽略它）
 *  - 强调色三件套用内联自定义属性下发（custom 预设的颜色来自 `customThemeSeed`）。
 */
export function applyAppearance(settings: WireSettings): void {
  const root = document.documentElement
  const theme = resolveTheme(settings.themeMode)
  const preset = settings.themePreset in PRESET_ACCENTS ? settings.themePreset : 'default'

  root.dataset.theme = theme
  root.dataset.preset = preset
  root.dataset.amoled = theme === 'dark' && settings.amoledDark ? 'true' : 'false'
  if (preset === 'default') {
    // 「默认」交给主题自己的强调色（深色 #d3c0ff / 浅色 #6b4fd8），不再用内联值盖掉浅色主题。
    root.style.removeProperty('--accent')
    root.style.removeProperty('--accent-soft')
    root.style.removeProperty('--accent-line')
    root.style.removeProperty('--on-accent')
    return
  }
  const palette = paletteFor(settings, theme)
  root.style.setProperty('--accent', palette.accent)
  root.style.setProperty('--accent-soft', palette.soft)
  root.style.setProperty('--accent-line', palette.line)
  root.style.setProperty('--on-accent', palette.on)
}

/** 浏览器预览（没有引擎）时的外观：保持改动前的深色 lavender。 */
export function applyDefaultAppearance(): void {
  const root = document.documentElement
  root.dataset.theme = 'dark'
  root.dataset.preset = 'default'
  root.dataset.amoled = 'false'
  root.style.removeProperty('--accent')
  root.style.removeProperty('--accent-soft')
  root.style.removeProperty('--accent-line')
  root.style.removeProperty('--on-accent')
}

// ---------------------------------------------------------------------------
// 书架：列数与卡片标记（设置 → 库）
// ---------------------------------------------------------------------------

export interface CardMarkers {
  unread: boolean
  local: boolean
  download: boolean
  language: boolean
  source: boolean
  categories: boolean
  panorama: boolean
}

/** 引擎设置未就绪时的默认标记：与改动前完全一致（未读 / 本地 / 语言 / 来源名，其余关）。 */
export const DEFAULT_CARD_MARKERS: CardMarkers = {
  unread: true,
  local: true,
  download: false,
  language: true,
  source: true,
  categories: false,
  panorama: false,
}

export function cardMarkersFrom(settings: WireSettings | null | undefined): CardMarkers {  if (!settings) return DEFAULT_CARD_MARKERS
  return {
    unread: settings.showUnreadBadges,
    local: settings.libraryLocalBadge,
    download: settings.libraryDownloadBadge,
    language: settings.libraryLanguageBadge,
    source: settings.librarySourceBadge,
    categories: settings.libraryCategoryLabels,
    panorama: settings.panoramaCovers,
  }
}

/** 0 = 自适应（沿用 180px 最小卡宽 + 1440px 网格上限）。 */
export function libraryColumnsFrom(settings: WireSettings | null | undefined): number {
  const columns = settings?.libraryColumns ?? 0
  return Number.isFinite(columns) && columns > 0 ? Math.min(10, Math.floor(columns)) : 0
}

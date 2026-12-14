/**
 * 书架卡片/行的视图模型 —— 数据来自引擎 HTTP API（阶段 2-B），不再有 mock 数据文件。
 *
 * 这里的字段是「UI 需要的形状」，由 lib/engine.ts 从 `GET /api/library` 的 wire DTO 映射而来。
 * 历史：阶段 2-A 的 24 条 mock 在 T45 里；阶段 2-B 已删除，组件只认这个类型。
 */

/** 与引擎 `MangaStatus.name` 的映射（未知值原样展示，不静默吞掉） */
export const STATUS_LABELS: Record<string, string> = {
  ONGOING: '连载中',
  COMPLETED: '已完结',
  LICENSED: '已授权',
  PUBLISHING_FINISHED: '连载完结',
  CANCELLED: '已腰斩',
  ON_HIATUS: '休载中',
  UNKNOWN: '状态未知',
}

export function statusLabel(status: string | null | undefined): string {
  if (!status) return STATUS_LABELS.UNKNOWN
  return STATUS_LABELS[status] ?? status
}

export interface MangaEntry {
  /** 引擎的稳定标识 `<sourceId>/<url>`（MangaSummary.key）；context menu / detail 都用它 */
  id: string
  sourceId: string
  /** 来源内部的漫画 URL（引擎主键的一部分）；不是给浏览器打开的网址 */
  url: string
  title: string
  author: string
  synopsis: string
  sourceName: string
  /** 来源语言（zh/ja/en → ZH/JA/EN）；来源没有语言时为 null */
  lang: string | null
  status: string
  totalChapters: number
  /** 源有没有给章节数：源内浏览/搜索结果常为 false（wire chapterCount=null），别把未知显示成 0 话 */
  chapterCountKnown: boolean
  unread: number
  /** epoch millis；0 = 引擎不知道 */
  updatedAt: number
  /** epoch millis（引擎 `Manga.dateAdded`）；0 = 引擎不知道。用于「最近入库」排序 */
  dateAdded: number
  /** 没有封面时用标题哈希出的渐变底色（不加载远程图片） */
  hue: number
  local: boolean
  /** 引擎 `inLibrary`（书架里的条目恒为 true；源内浏览结果按真实值显示「在书架」角标） */
  inLibrary: boolean
  /** 已下载章节数（wire `downloadCount`）；只用于「下载」角标，不做下载功能 */
  downloadCount: number
  /** 引擎给的题材（wire `genres`）；排序标签（TAG_LIST）按上游语义匹配它 */
  genres: string[]
  /** 引擎给的分类名（wire `categories`）；书架卡片的分类标签与按分类筛选用它 */
  categories: string[]
  /** 已带 token 的 `/img/cover` 完整 URL；没有封面/`data:` 封面时为 null */
  coverUrl: string | null
}

/** 引擎时间戳 → 日期文案（0/未知明确说未知，不假装今天） */
export function dateLabel(timestamp: number): string {
  if (!Number.isFinite(timestamp) || timestamp <= 0) return '时间未知'
  const date = new Date(timestamp)
  if (Number.isNaN(date.getTime())) return '时间未知'
  const year = date.getFullYear()
  const month = String(date.getMonth() + 1).padStart(2, '0')
  const day = String(date.getDate()).padStart(2, '0')
  return `${year}-${month}-${day}`
}

/** 来源 lang 常见值 → 角标（未知值截两位大写，不猜语言） */
export function langBadge(lang: string | null): string | null {
  if (!lang) return null
  const value = lang.trim().toLowerCase()
  if (!value) return null
  if (value === 'zh' || value.startsWith('zh-')) return 'ZH'
  if (value === 'ja') return 'JA'
  if (value === 'en') return 'EN'
  if (value === 'ko') return 'KO'
  return value.slice(0, 2).toUpperCase()
}

export function unreadOf(entry: MangaEntry): number {
  return Math.max(0, entry.unread)
}

export function readChaptersOf(entry: MangaEntry): number {
  return Math.max(0, entry.totalChapters - unreadOf(entry))
}

/** 引擎时间戳 → 列表行的更新文案（0/未知明确说未知，不假装今天更新） */
export function updatedLabel(updatedAt: number, now = Date.now()): string {
  if (!Number.isFinite(updatedAt) || updatedAt <= 0) return '更新时间未知'
  const diffMs = Math.max(0, now - updatedAt)
  const days = Math.floor(diffMs / 86_400_000)
  if (days <= 0) return '今天更新'
  if (days === 1) return '昨天更新'
  if (days < 30) return `${days} 天前更新`
  const months = Math.round(days / 30)
  if (months < 12) return `${months} 个月前更新`
  const years = Math.round(months / 12)
  return `${years} 年前更新`
}

/** 稳定色相：同一部漫画每次启动颜色一致（封面加载失败/透明时的占位渐变） */
export function hueForId(id: string): number {
  let hash = 0
  for (let index = 0; index < id.length; index += 1) {
    hash = (hash * 31 + id.charCodeAt(index)) >>> 0
  }
  return hash % 360
}

/**
 * 数字/时间/字节的展示格式（T58）。
 *
 * 一条原则：引擎给 0 / null 时说的是「不知道」，不要渲染成「0 B」「1970-01-01」。
 */

export function formatBytes(bytes: number | null | undefined): string {
  const value = Number(bytes)
  if (!Number.isFinite(value) || value < 0) return '未知'
  if (value < 1024) return `${value} B`
  const units = ['KB', 'MB', 'GB', 'TB']
  let size = value / 1024
  let index = 0
  while (size >= 1024 && index < units.length - 1) {
    size /= 1024
    index += 1
  }
  return `${size >= 100 ? size.toFixed(0) : size.toFixed(1)} ${units[index]}`
}

function pad(value: number): string {
  return String(value).padStart(2, '0')
}

/** epoch millis → `2026-11-27 04:12`；0 / 非法值 → 「未知」。 */
export function formatDateTime(timestamp: number | null | undefined): string {
  const value = Number(timestamp)
  if (!Number.isFinite(value) || value <= 0) return '未知'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return '未知'
  return (
    `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ` +
    `${pad(date.getHours())}:${pad(date.getMinutes())}`
  )
}

/** 毫秒时长 → 「1 小时 03 分」/「12 分 05 秒」/「38 秒」。 */
export function formatDuration(millis: number | null | undefined): string {
  const value = Number(millis)
  if (!Number.isFinite(value) || value < 0) return '未知'
  const totalSeconds = Math.round(value / 1000)
  if (totalSeconds < 60) return `${totalSeconds} 秒`
  const minutes = Math.floor(totalSeconds / 60)
  const seconds = totalSeconds % 60
  if (minutes < 60) return `${minutes} 分 ${pad(seconds)} 秒`
  const hours = Math.floor(minutes / 60)
  return `${hours} 小时 ${pad(minutes % 60)} 分`
}

/** 千分位；用于统计页的大数字。 */
export function formatCount(value: number | null | undefined): string {
  const numeric = Number(value)
  if (!Number.isFinite(numeric)) return '—'
  return numeric.toLocaleString('zh-Hans-CN')
}

/**
 * 书源 / 扩展索引里的语言代码 → 界面文案（T88）。
 *
 * `other`（本地图源的默认值）不是合法的 BCP-47 语言标签，`Intl.DisplayNames` 会抛错，
 * 之前只能退回大写的 `OTHER`，和「中文」并排显得像两套语言。这里把上游的特殊值收口，
 * 其余仍交给 `Intl.DisplayNames`，不自己维护语言表。
 */
const languageDisplay = new Intl.DisplayNames(['zh-CN'], { type: 'language', fallback: 'none' })

export function languageLabel(code: string | null | undefined): string {
  const value = (code ?? '').trim()
  if (!value) return '未标注语言'
  const lower = value.toLowerCase()
  if (lower === 'all' || lower === 'multi') return '多语言'
  if (lower === 'other') return '其他'
  if (lower === 'und') return '未标注语言'
  try {
    return languageDisplay.of(lower) || value.toUpperCase()
  } catch {
    return value.toUpperCase()
  }
}

/**
 * 相对时间（T59）：`刚刚 / 12 分钟前 / 3 小时前 / 5 天前`。
 *
 * 只用于「离现在多近」的辅助读数；超过一周直接给绝对时间（和 `formatDateTime` 一致），
 * 时钟偏差导致的未来时间也退回绝对时间，不写「-1 分钟前」。
 */
export function formatRelative(timestamp: number | null | undefined, now = Date.now()): string {
  const value = Number(timestamp)
  if (!Number.isFinite(value) || value <= 0) return '时间未知'
  const diff = now - value
  if (diff < 0) return formatDateTime(value)
  const minute = 60_000
  const hour = 3_600_000
  const day = 86_400_000
  if (diff < minute) return '刚刚'
  if (diff < hour) return `${Math.floor(diff / minute)} 分钟前`
  if (diff < day) return `${Math.floor(diff / hour)} 小时前`
  if (diff < 7 * day) return `${Math.floor(diff / day)} 天前`
  return formatDateTime(value)
}

/**
 * 历史页的按日分组标题（T59）：今天 / 昨天 / N 天前 / 具体日期。
 *
 * 用本地日历日切分，不用「距今 24 小时」——凌晨读的章节和昨晚读的应该在同一天里。
 */
export function dayLabel(timestamp: number | null | undefined, now = Date.now()): string {
  const value = Number(timestamp)
  if (!Number.isFinite(value) || value <= 0) return '时间未知'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return '时间未知'
  const today = new Date(now)
  const startOfDay = (input: Date) =>
    new Date(input.getFullYear(), input.getMonth(), input.getDate()).getTime()
  const days = Math.round((startOfDay(today) - startOfDay(date)) / 86_400_000)
  if (days === 0) return '今天'
  if (days === 1) return '昨天'
  if (days > 1 && days < 7) return `${days} 天前`
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`
}

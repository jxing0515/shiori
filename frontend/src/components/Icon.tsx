import type { ReactNode } from 'react'

/**
 * T91：统一的线性图标集。
 *
 * 之前导航以外的「图标」大量是单个汉字（更多页的「史/新/计…」、空态的「扩/史」、书源行的首字、
 * 扩展行的首字）或排版符号（‹ › ⋯ ✓ ＋ −）。用户明确要求不允许用单文字充当按钮/功能图标，
 * 这里用一套 24×24、1.8 描边、圆角的线性图标替代，颜色全部继承 currentColor，主题切换自动跟随。
 *
 * 约定：
 *  - 图标只做装饰（aria-hidden），可点击元素自己带 aria-label 或可见文字；
 *  - 不引入图标依赖，路径直接写在组件里；
 *  - 尺寸由调用方给（导航 20、卡片图标 18、空态 30、行内箭头 16）。
 */
export type IconName =
  | 'library'
  | 'updates'
  | 'history'
  | 'browse'
  | 'more'
  | 'info'
  | 'statistics'
  | 'extensions'
  | 'categories'
  | 'tag'
  | 'storage'
  | 'downloads'
  | 'settings'
  | 'about'
  | 'search'
  | 'filter'
  | 'folder'
  | 'globe'
  | 'book'
  | 'palette'
  | 'grid'
  | 'sliders'
  | 'shield'
  | 'chevron-left'
  | 'chevron-right'
  | 'chevron-down'
  | 'plus'
  | 'minus'
  | 'check'
  | 'close'
  | 'alert'
  | 'ellipsis'
  | 'inbox'

const ICONS: Record<IconName, ReactNode> = {
  library: (
    <>
      <path d="M4 5.5A1.5 1.5 0 0 1 5.5 4H9v16H5.5A1.5 1.5 0 0 1 4 18.5z" />
      <path d="M11 4h6.5A1.5 1.5 0 0 1 19 5.5v13a1.5 1.5 0 0 1-1.5 1.5H11z" />
      <path d="M3.5 20h17" />
    </>
  ),
  updates: (
    <>
      <path d="M20 12a8 8 0 1 1-2.34-5.66" />
      <path d="M20 4v4h-4" />
    </>
  ),
  history: (
    <>
      <path d="M3.5 12a8.5 8.5 0 1 0 2.6-6.1" />
      <path d="M3.5 4v4h4" />
      <path d="M12 7.5V12l3 2" />
    </>
  ),
  browse: (
    <>
      <circle cx="12" cy="12" r="8.5" />
      <path d="M3.5 12h17" />
      <path d="M12 3.5c2.6 2.5 2.6 14.5 0 17M12 3.5c-2.6 2.5-2.6 14.5 0 17" />
    </>
  ),
  more: (
    <>
      <circle cx="12" cy="5.5" r="1.35" fill="currentColor" stroke="none" />
      <circle cx="12" cy="12" r="1.35" fill="currentColor" stroke="none" />
      <circle cx="12" cy="18.5" r="1.35" fill="currentColor" stroke="none" />
    </>
  ),
  info: (
    <>
      <circle cx="12" cy="12" r="8.5" />
      <path d="M12 11v5.5" />
      <path d="M12 7.6v.1" />
    </>
  ),
  statistics: (
    <>
      <path d="M4 20h16" />
      <path d="M7 20v-7M12 20V5.5M17 20v-9.5" />
    </>
  ),
  extensions: (
    <>
      <path d="M12 3.2 20 7.6v8.8L12 20.8 4 16.4V7.6z" />
      <path d="M4 7.6 12 12l8-4.4M12 12v8.8" />
    </>
  ),
  categories: (
    <>
      <path d="M4 4h6.2l9.3 9.3a1.6 1.6 0 0 1 0 2.3l-4 4a1.6 1.6 0 0 1-2.3 0L4 10.2z" />
      <circle cx="8" cy="8" r="1.3" />
    </>
  ),
  tag: (
    <>
      <path d="M4.5 4.5h6l9 9-5 5-9-9z" />
      <circle cx="8.2" cy="8.2" r="1.3" />
      <path d="M13 20h6.5" />
    </>
  ),
  storage: (
    <>
      <ellipse cx="12" cy="6" rx="7.5" ry="3" />
      <path d="M4.5 6v6c0 1.66 3.36 3 7.5 3s7.5-1.34 7.5-3V6" />
      <path d="M4.5 12v6c0 1.66 3.36 3 7.5 3s7.5-1.34 7.5-3v-6" />
    </>
  ),
  downloads: (
    <>
      <path d="M12 3.5v10.5" />
      <path d="m7.8 9.8 4.2 4.2 4.2-4.2" />
      <path d="M4 17.5v1A2.5 2.5 0 0 0 6.5 21h11a2.5 2.5 0 0 0 2.5-2.5v-1" />
    </>
  ),
  settings: (
    <>
      <circle cx="12" cy="12" r="3.1" />
      <path d="M12 3.2v2.2M12 18.6v2.2M3.2 12h2.2M18.6 12h2.2M5.8 5.8l1.6 1.6M16.6 16.6l1.6 1.6M18.2 5.8l-1.6 1.6M7.4 16.6l-1.6 1.6" />
    </>
  ),
  about: (
    <>
      <path d="M12 6.4C10.5 5 8 4.4 4.8 4.4v14.2c3.2 0 5.7.6 7.2 2 1.5-1.4 4-2 7.2-2V4.4c-3.2 0-5.7.6-7.2 2z" />
      <path d="M12 6.4v14.2" />
    </>
  ),
  search: (
    <>
      <circle cx="10.8" cy="10.8" r="6.4" />
      <path d="m15.6 15.6 4.6 4.6" />
    </>
  ),
  filter: <path d="M4 5h16l-6.2 7.2v5.6L10.2 20v-7.8z" />,
  folder: <path d="M3.5 6.5h6l2 2.5h9v9a1.5 1.5 0 0 1-1.5 1.5h-14A1.5 1.5 0 0 1 3.5 18z" />,
  globe: (
    <>
      <circle cx="12" cy="12" r="8.5" />
      <path d="M3.5 12h17" />
      <path d="M12 3.5c2.6 2.5 2.6 14.5 0 17M12 3.5c-2.6 2.5-2.6 14.5 0 17" />
    </>
  ),
  book: (
    <>
      <path d="M12 6.4C10.4 5 7.7 4.4 4.5 4.4v13.2c3.2 0 5.9.6 7.5 2 1.6-1.4 4.3-2 7.5-2V4.4c-3.2 0-5.9.6-7.5 2z" />
      <path d="M12 6.4v13.2" />
    </>
  ),
  palette: (
    <>
      <path d="M12 3.5a8.5 8.5 0 1 0 0 17h1.4a1.9 1.9 0 0 0 0-3.8h-.8a1.9 1.9 0 0 1 0-3.8h5.1a2.8 2.8 0 0 0 2.8-2.9A6.7 6.7 0 0 0 12 3.5z" />
      <circle cx="7.6" cy="11.4" r="1" fill="currentColor" stroke="none" />
      <circle cx="9.6" cy="7.8" r="1" fill="currentColor" stroke="none" />
      <circle cx="13.8" cy="7.2" r="1" fill="currentColor" stroke="none" />
    </>
  ),
  grid: (
    <>
      <rect x="4" y="4" width="6.4" height="6.4" rx="1.2" />
      <rect x="13.6" y="4" width="6.4" height="6.4" rx="1.2" />
      <rect x="4" y="13.6" width="6.4" height="6.4" rx="1.2" />
      <rect x="13.6" y="13.6" width="6.4" height="6.4" rx="1.2" />
    </>
  ),
  sliders: (
    <>
      <path d="M4 7h8M16.5 7H20M4 17h3.5M12 17h8" />
      <circle cx="14" cy="7" r="2.1" />
      <circle cx="9.5" cy="17" r="2.1" />
    </>
  ),
  shield: <path d="M12 3.4 19 6v5.4c0 4.4-3 7.4-7 9.2-4-1.8-7-4.8-7-9.2V6z" />,
  'chevron-left': <path d="m14.5 5-7 7 7 7" />,
  'chevron-right': <path d="m9.5 5 7 7-7 7" />,
  'chevron-down': <path d="m5 9.5 7 7 7-7" />,
  plus: <path d="M12 5v14M5 12h14" />,
  minus: <path d="M5 12h14" />,
  check: <path d="m4.5 12.5 5 5 10-11" />,
  close: <path d="M6 6l12 12M18 6 6 18" />,
  alert: (
    <>
      <path d="M12 3.6 21 19.6H3z" />
      <path d="M12 9.2v4.6M12 17v.1" />
    </>
  ),
  ellipsis: (
    <>
      <circle cx="5.5" cy="12" r="1.5" fill="currentColor" stroke="none" />
      <circle cx="12" cy="12" r="1.5" fill="currentColor" stroke="none" />
      <circle cx="18.5" cy="12" r="1.5" fill="currentColor" stroke="none" />
    </>
  ),
  inbox: (
    <>
      <path d="m4 12.5 2.6-7A1.6 1.6 0 0 1 8.1 4.5h7.8a1.6 1.6 0 0 1 1.5 1l2.6 7v5a1.5 1.5 0 0 1-1.5 1.5h-13A1.5 1.5 0 0 1 4 17.5z" />
      <path d="M4 12.5h4.6l1.2 2h4.4l1.2-2H20" />
    </>
  ),
}

interface IconProps {
  name: IconName
  size?: number
  className?: string
  strokeWidth?: number
}

export function Icon({ name, size = 20, className, strokeWidth = 1.8 }: IconProps) {
  return (
    <svg
      className={className ? `icon ${className}` : 'icon'}
      width={size}
      height={size}
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth={strokeWidth}
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden="true"
      focusable="false"
    >
      {ICONS[name]}
    </svg>
  )
}

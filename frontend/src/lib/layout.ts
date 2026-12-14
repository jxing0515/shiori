import type { ViewMode } from '../types'

/**
 * 内容列的数字与 docs/design/BIGSCREEN-CONTENT-COLUMN.md §3/§4.2 一一对应。
 * 这里只是把设计值写成常量，供「外壳清单」读数面板显示与验收核对；
 * 真正生效的是 styles/library.css 里的 CSS 变量（同一个数字，两处不允许漂）。
 *
 * 设计取值：
 * - 列表列 840（= 既有断点 MEDIUM_MIN_WIDTH_DP）
 * - 网格列 1440（= 7 × 180 + 6 × 20 + 2 × 24，向上取整到 240 的整数倍）
 * - 卡片最小宽 180
 * - 档位：COMPACT < 840 ≤ MEDIUM ≤ 1200 < EXPANDED（与 ui-shiori/ResponsiveLayout 一致）
 */
export const CONTENT_COLUMN = {
  railWidth: 80,
  listsMaxWidth: 840,
  gridMaxWidth: 1440,
  cardMinWidth: 180,
  mediumMinWidth: 840,
  expandedMinWidth: 1201,
  pagePadding: { compact: 12, medium: 16, expanded: 24 },
  gridGap: { compact: 12, medium: 16, expanded: 20 },
  listRowGap: 8,
} as const

export type Breakpoint = 'COMPACT' | 'MEDIUM' | 'EXPANDED'

export function breakpointFor(viewportWidth: number): Breakpoint {
  if (viewportWidth >= CONTENT_COLUMN.expandedMinWidth) return 'EXPANDED'
  if (viewportWidth >= CONTENT_COLUMN.mediumMinWidth) return 'MEDIUM'
  return 'COMPACT'
}

export interface LayoutSnapshot {
  mode: ViewMode
  viewportWidth: number
  viewportHeight: number
  devicePixelRatio: number
  railWidth: number
  contentAreaWidth: number
  breakpoint: Breakpoint
  /** 内容列外框宽度（含列内水平 padding）：网格 1440 上限 / 列表 840 上限 */
  columnWidth: number
  columnMaxWidth: number
  /** 内容列左缘到内容区左缘的距离；窄窗为 0 */
  gutterLeft: number
  gutterRight: number
  /** 网格容器自身的水平 padding（列表列为 0，行内另有 padding） */
  columnPaddingLeft: number
  columnPaddingRight: number
  /** 网格列间距 / 列表行间距 */
  gap: number
  /** 网格模式的列数；列表模式为 0 */
  columnCount: number
  cardWidth: number
  cardHeight: number
  totalItems: number
  firstCardLeft: number | null
  /** 内容列是否已经贴住上限（宽窗不再变宽） */
  capped: boolean
}

function px(value: string | null | undefined): number {
  const n = Number.parseFloat(value ?? '')
  return Number.isFinite(n) ? Math.round(n * 100) / 100 : 0
}

function rectOf(el: Element | null): DOMRect | null {
  return el ? el.getBoundingClientRect() : null
}

/** 读真实 DOM 的布局读数（验收面板与 T45 证据都用它，不另写一套公式） */
export function measureLayout(): LayoutSnapshot {
  const mode: ViewMode = document.querySelector('[data-content-column]')?.getAttribute('data-view') === 'list'
    ? 'list'
    : 'grid'
  const rail = document.querySelector<HTMLElement>('.rail')
  const column = document.querySelector<HTMLElement>('[data-content-column]')
  const grid = document.querySelector<HTMLElement>('.library-grid')
  const firstItem = document.querySelector<HTMLElement>('.manga-card, .shelf-row')

  const railWidth = px(rail ? getComputedStyle(rail).width : null)
  const viewportWidth = window.innerWidth
  const viewportHeight = window.innerHeight
  const contentAreaWidth = Math.round((viewportWidth - railWidth) * 100) / 100
  const columnRect = rectOf(column)
  const columnStyle = column ? getComputedStyle(column) : null
  const columnMaxWidth = px(columnStyle?.maxWidth)
  const columnWidth = columnRect ? Math.round(columnRect.width * 100) / 100 : 0
  const columnLeft = columnRect ? columnRect.left : railWidth
  const gutterLeft = Math.round((columnLeft - railWidth) * 100) / 100
  const gutterRight = Math.round((contentAreaWidth - gutterLeft - columnWidth) * 100) / 100

  let columnCount = 0
  let gap = 0
  if (grid) {
    const gridStyle = getComputedStyle(grid)
    const template = gridStyle.gridTemplateColumns.trim()
    columnCount = template ? template.split(/\s+/).length : 0
    gap = px(gridStyle.columnGap)
  } else {
    gap = px(firstItem ? getComputedStyle(firstItem.parentElement ?? firstItem).rowGap : null)
  }

  const firstRect = rectOf(firstItem)
  const firstStyle = firstItem ? getComputedStyle(firstItem) : null
  const firstIsRow = firstItem?.classList.contains('shelf-row') ?? false
  const pagePaddingLeft = px(columnStyle?.paddingLeft) || (firstIsRow ? px(firstStyle?.paddingLeft) : 0)
  const pagePaddingRight = px(columnStyle?.paddingRight) || (firstIsRow ? px(firstStyle?.paddingRight) : 0)

  return {
    mode,
    viewportWidth,
    viewportHeight,
    devicePixelRatio: window.devicePixelRatio,
    railWidth,
    contentAreaWidth,
    breakpoint: breakpointFor(viewportWidth),
    columnWidth,
    columnMaxWidth,
    gutterLeft,
    gutterRight,
    columnPaddingLeft: pagePaddingLeft,
    columnPaddingRight: pagePaddingRight,
    gap,
    columnCount,
    cardWidth: firstRect ? Math.round(firstRect.width * 100) / 100 : 0,
    cardHeight: firstRect ? Math.round(firstRect.height * 100) / 100 : 0,
    totalItems: document.querySelectorAll('.manga-card, .shelf-row').length,
    firstCardLeft: firstRect ? Math.round(firstRect.left * 100) / 100 : null,
    capped: contentAreaWidth > columnMaxWidth && columnWidth >= columnMaxWidth - 0.5,
  }
}

/** 供面板展示的一行摘要 */
export function summarizeLayout(snapshot: LayoutSnapshot): string {
  if (snapshot.mode === 'list') {
    return `列表列 ${snapshot.columnWidth}px / 上限 ${snapshot.columnMaxWidth}px · 行宽 ${snapshot.cardWidth}px · 左右留白 ${snapshot.gutterLeft} / ${snapshot.gutterRight}px`
  }
  return `网格 ${snapshot.columnCount} 列 × ${snapshot.cardWidth}px · 列宽 ${snapshot.columnWidth}px（上限 ${snapshot.columnMaxWidth}px）· 间距 ${snapshot.gap}px`
}

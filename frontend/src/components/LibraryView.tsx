import type { CSSProperties, MouseEvent } from 'react'
import type { MangaEntry } from '../data/manga'
import type { ViewMode } from '../types'
import type { CardMarkers } from '../lib/settings'
import { MangaCard } from './MangaCard'
import { ShelfRow } from './ShelfRow'

interface LibraryViewProps {
  entries: readonly MangaEntry[]
  view: ViewMode
  onOpen: (manga: MangaEntry) => void
  onContext: (event: MouseEvent, id: string) => void
  /** 设置 → 库 → 书架列数：0 = 自适应（默认，沿用 180px 最小卡宽与 1440 网格上限） */
  columns: number
  /** 设置 → 库 的卡片标记 */
  markers: CardMarkers
  /** T72: shelf multi-select. */
  selectable?: boolean
  selectedIds?: ReadonlySet<string>
  onToggleSelect?: (id: string) => void
  onActions?: (manga: MangaEntry) => void
}

/**
 * 只负责「有数据时」的网格/列表。空态、加载态、错误态由 App 在它外层切换
 * （空态需要知道「引擎已连接但书架为空」还是「搜索无结果」，那是数据层的信息）。
 *
 * 自定义列数用**内联 grid-template-columns**（不新增页面宽度来源：容器仍是 840/1440 内容列；
 * 用户显式选列数时，卡片宽度随之变化是预期行为，并在设置页写明）。
 */
export function LibraryView({ entries, view, onOpen, onContext, columns, markers, selectable = false, selectedIds, onToggleSelect, onActions }: LibraryViewProps) {
  const gridStyle = view === 'grid' && columns > 0
    ? { '--shelf-requested-width': `calc((100% + var(--grid-gap)) / ${columns} - var(--grid-gap) - 0.1px)` } as CSSProperties
    : undefined

  return view === 'grid' ? (
    <section
      className="content-column library-grid"
      data-content-column
      data-view="grid"
      data-columns={columns > 0 ? columns : 'auto'}
      style={gridStyle}
      aria-label="书架网格"
    >
      {entries.map((manga) => (
        <MangaCard key={manga.id} manga={manga} onOpen={onOpen} onContext={onContext} markers={markers}
          selectable={selectable} selected={selectedIds?.has(manga.id) ?? false} onToggleSelect={onToggleSelect}
          onActions={onActions} />
      ))}
    </section>
  ) : (
    <section className="content-column library-list" data-content-column data-view="list" aria-label="书架列表">
      {entries.map((manga) => (
        <ShelfRow key={manga.id} manga={manga} onOpen={onOpen} onContext={onContext}
          selectable={selectable} selected={selectedIds?.has(manga.id) ?? false} onToggleSelect={onToggleSelect}
          onActions={onActions} />
      ))}
    </section>
  )
}

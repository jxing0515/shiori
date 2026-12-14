import type { RefObject } from 'react'
import type { SortMode } from '../lib/librarySort'
import { SORT_LABELS } from '../lib/librarySort'
import type { ViewMode } from '../types'
import { Icon } from './Icon'

/**
 * 书架顶栏的操作区（原 TopBar 里的三件套拆出来，让顶栏成为通用组件）：
 * 搜索框 / 网格·列表切换 / 排序下拉。行为与 T45/T46 一致。
 *
 * T61：排序维度由 `lib/librarySort.ts` 统一定义（新增「最近入库」，有排序标签时
 * 才出现「标签顺序」——与上游 `LibrarySettingsDialog` 的 `hasSortTags` 同一条件）。
 */
interface LibraryControlsProps {
  query: string
  onQueryChange: (query: string) => void
  view: ViewMode
  onViewChange: (view: ViewMode) => void
  sort: SortMode
  onSortChange: (sort: SortMode) => void
  /** 当前可用的排序维度；标签排序只在 `GET /api/sort-tags` 非空时提供 */
  sortOptions: readonly SortMode[]
  searchRef: RefObject<HTMLInputElement | null>
  /** T72: shelf multi-select controls. */
  selectionActive: boolean
  selectedCount: number
  onToggleSelection: () => void
  onSelectAll: () => void
}

export function LibraryControls(props: LibraryControlsProps) {
  const { query, onQueryChange, view, onViewChange, sort, onSortChange, sortOptions, searchRef,
    selectionActive, selectedCount, onToggleSelection, onSelectAll } = props

  return (
    <>
      <div className="search">
        <svg viewBox="0 0 24 24" aria-hidden="true">
          <path d="M10 4a6 6 0 1 0 3.5 10.9l4.3 4.3 1.4-1.4-4.3-4.3A6 6 0 0 0 10 4Zm0 2a4 4 0 1 1 0 8 4 4 0 0 1 0-8Z" />
        </svg>
        <input
          ref={searchRef}
          type="text"
          value={query}
          onChange={(event) => onQueryChange(event.target.value)}
          placeholder="搜索书架"
          title="按作品名、作者或来源搜索（/）"
          spellCheck={false}
          autoComplete="off"
          aria-label="搜索书架"
        />
        {query && (
          <button type="button" className="search-clear" onClick={() => onQueryChange('')} aria-label="清空搜索">
            ✕
          </button>
        )}
      </div>

      {selectionActive && (
        <button type="button" className="btn-ghost" data-action="select-all" onClick={onSelectAll}>
          {selectedCount > 0 ? `已选 ${selectedCount} 部` : '全选'}
        </button>
      )}
      <button type="button" className={selectionActive ? 'btn-primary' : 'btn-ghost'} data-action="toggle-selection"
        aria-pressed={selectionActive} onClick={onToggleSelection}>
        {selectionActive ? '完成' : '选择'}
      </button>
      <div className="view-toggle" role="group" aria-label="显示方式">
        <button
          type="button"
          className={view === 'grid' ? 'seg is-active' : 'seg'}
          aria-pressed={view === 'grid'}
          onClick={() => onViewChange('grid')}
        >
          网格
        </button>
        <button
          type="button"
          className={view === 'list' ? 'seg is-active' : 'seg'}
          aria-pressed={view === 'list'}
          onClick={() => onViewChange('list')}
        >
          列表
        </button>
      </div>

      <label className="sort">
        <span className="sort-label">排序</span>
        <span className="sort-field">
          <select
            value={sort}
            onChange={(event) => onSortChange(event.target.value as SortMode)}
            aria-label="排序方式"
            data-library-sort
          >
            {sortOptions.map((mode) => (
              <option key={mode} value={mode}>
                {SORT_LABELS[mode]}
              </option>
            ))}
          </select>
          <Icon name="chevron-down" size={13} className="sort-caret" />
        </span>
      </label>
    </>
  )
}

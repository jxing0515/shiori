import type { WireCategory, WireLibrarySort, WireSortTag } from '../lib/engine'
import type { CategoryFilter, SortMode } from '../lib/librarySort'
import { SORT_LABELS } from '../lib/librarySort'
import type { ViewMode } from '../types'

/**
 * 书架筛选栏（T61）：分类 chips + 「仅显示已下载」+ 排序/持久化的回读行。
 *
 * 宽度：**不新增宽度来源** —— 栏宽跟随书架的 `--lists-max` / `--grid-max`（grid 时 1440，
 * 其余 840），与内容列同一组 CSS 变量；本元素没有 `data-content-column`，所以验收的
 * `measureLayout()` 读到的仍是书架内容列本身。
 *
 * 数据：分类来自 `GET /api/categories`，每部作品的分类名来自 `GET /api/library` 的
 * `categories` 字段；「默认分类」= 没有任何显式分类的作品（与 T14 的 `coalesce(...,'0')`
 * 语义一致）。筛选只在已取到的真实条目上做，不额外请求、不造条目。
 */
interface LibraryToolbarProps {
  view: ViewMode
  categories: readonly WireCategory[]
  categoriesState: 'loading' | 'ready' | 'error'
  filter: CategoryFilter
  onFilterChange: (filter: CategoryFilter) => void
  /** 书架条目总数 / 未分类条目数（用于 chips 计数；来自当前 GET /api/library） */
  totalCount: number
  defaultCount: number
  downloadedOnly: boolean
  settingsReady: boolean
  downloadedBusy: boolean
  onDownloadedOnlyChange: (next: boolean) => void
  onOpenCategories: () => void
  sort: SortMode
  /** 引擎里真实存着的 librarySort（`GET /api/settings` 的回读值） */
  engineSort: WireLibrarySort | null
  tags: readonly WireSortTag[]
  /** 分类归属的来源：逐部回读的 id（ids）/ wire 名称（names）/ 正在回读（loading） */
  membershipSource: 'ids' | 'names' | 'loading'
  membershipError: string | null
  /** 最近一次写操作 → GET 回读的一行事实（没有写操作时为 null） */
  readback: string | null
}

function filterValue(filter: CategoryFilter): string {
  return filter === 'all' ? 'all' : String(filter)
}

export function LibraryToolbar(props: LibraryToolbarProps) {
  const {
    view,
    categories,
    categoriesState,
    filter,
    onFilterChange,
    totalCount,
    defaultCount,
    downloadedOnly,
    settingsReady,
    downloadedBusy,
    onDownloadedOnlyChange,
    onOpenCategories,
    sort,
    engineSort,
    tags,
    membershipSource,
    membershipError,
    readback,
  } = props

  const categoryById = new Map(categories.map((category) => [category.id, category]))
  const activeCategoryName =
    filter === 'all'
      ? '全部'
      : filter === 0
        ? '默认分类'
        : (categoryById.get(filter)?.name ?? `分类 ${filter}（已不存在）`)
  const engineSortText = engineSort
    ? `${engineSort.type},${engineSort.ascending ? 'ASC' : 'DESC'}`
    : sort === 'tag'
      ? '无 TAG_LIST（视图排序）'
      : '未读取'
  const tagOrderText = tags.length > 0 ? tags.map((tag) => tag.name).join(' › ') : '（空）'

  return (
    <div
      className="library-toolbar"
      data-view={view}
      data-library-toolbar
      data-category-filter={filterValue(filter)}
      data-category-filter-name={activeCategoryName}
      data-downloaded-only={String(downloadedOnly)}
      data-sort-mode={sort}
    >
      <div className="toolbar-row">
        <span className="toolbar-label">分类</span>
        <div className="filter-chips" role="group" aria-label="按分类筛选书架">
          <button
            type="button"
            className={filter === 'all' ? 'filter-chip is-active' : 'filter-chip'}
            data-category-filter-chip="all"
            aria-pressed={filter === 'all'}
            onClick={() => onFilterChange('all')}
          >
            全部<span className="filter-chip-count">{totalCount}</span>
          </button>
          <button
            type="button"
            className={filter === 0 ? 'filter-chip is-active' : 'filter-chip'}
            data-category-filter-chip="0"
            aria-pressed={filter === 0}
            onClick={() => onFilterChange(0)}
            title="默认分类 = 没有加入任何其它分类的作品"
          >
            默认分类<span className="filter-chip-count">{defaultCount}</span>
          </button>
          {categories
            .filter((category) => !category.isSystem)
            .map((category) => (
              <button
                key={category.id}
                type="button"
                className={filter === category.id ? 'filter-chip is-active' : 'filter-chip'}
                data-category-filter-chip={String(category.id)}
                data-category-filter-name={category.name}
                aria-pressed={filter === category.id}
                onClick={() => onFilterChange(category.id)}
              >
                {category.name}
                <span className="filter-chip-count">{category.mangaCount}</span>
              </button>
            ))}
          {categoriesState === 'loading' && <span className="toolbar-muted">正在读取分类…</span>}
          {categoriesState === 'error' && (
            <span className="toolbar-muted" data-category-filter-error>
              分类读取失败：只保留「全部 / 默认分类」
            </span>
          )}
          <button type="button" className="filter-chip filter-chip-manage" data-category-manage onClick={onOpenCategories}>
            管理分类
          </button>
        </div>

        <label className="downloaded-toggle" title={settingsReady ? '来自 GET /api/settings 的 libraryDownloadedOnly' : '设置未就绪'}>
          <input
            type="checkbox"
            checked={downloadedOnly}
            disabled={!settingsReady || downloadedBusy}
            data-downloaded-only-toggle
            onChange={(event) => onDownloadedOnlyChange(event.target.checked)}
          />
          <span>仅显示已下载{downloadedBusy ? '（写入中…）' : ''}</span>
        </label>
      </div>

      <details className="shelf-facts technical-details" hidden={!membershipError && !readback}>
        <summary>{membershipError ? '部分分类未能同步' : '查看同步详情'}</summary>
      <p className="toolbar-note">
        筛选：<strong data-toolbar-filter-name>{activeCategoryName}</strong>
        <span className="toolbar-dot">·</span>
        {membershipSource === 'ids' ? (
          <>
            按来源返回的分类归属筛选；仅在名称重合时读取作品的分类编号。
          </>
        ) : membershipSource === 'loading' ? (
          <>归属正在回读（<code>GET /api/library/&#123;key&#125;/categories</code>）…</>
        ) : (
          <>归属暂用 <code>GET /api/library</code> 的 categories 字段（可能滞后）</>
        )}
        {membershipError && (
          <>
            <span className="toolbar-dot">·</span>
            <span data-membership-error>回读失败：{membershipError}</span>
          </>
        )}
        <span className="toolbar-dot">·</span>
        排序：{SORT_LABELS[sort]}
        <span className="toolbar-dot">·</span>
        引擎 librarySort：<code data-engine-library-sort>{engineSortText}</code>
        {sort === 'tag' && (
          <>
            <span className="toolbar-dot">·</span>
            标签顺序：<code data-tag-order>{tagOrderText}</code>
          </>
        )}
      </p>
      <p className="toolbar-note" data-library-readback>
        {readback ?? '尚未更改筛选或排序设置'}
      </p>
      </details>
    </div>
  )
}

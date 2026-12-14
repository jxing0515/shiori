/**
 * 书架排序（T61）：维度定义、标签排序（上游 `LibrarySort.Type.TagList` 语义）、
 * 以及「排序选择 / 分类筛选」这两个**视图偏好**的本地持久化。
 *
 * 数据边界（不是前端伪造）：
 *  - 条目来自 `GET /api/library`，`genres` / `unread` / `lastUpdate` / `dateAdded` 都是引擎字段；
 *  - 排序标签（名字 + 顺序）来自 `GET /api/sort-tags`，顺序就是引擎偏好里的 `index`；
 *  - 标签排序按上游做法把标签名与漫画 `genres` 匹配：命中最靠前标签的作品排在前面，
 *    没有命中任何标签的作品排在已命中的作品之后（见 `compareByTags` 的说明）。
 *
 * 持久化边界：
 *  - 「当前选了哪个排序」不属于引擎的库模型（引擎 `LibrarySortType` 里没有 `TAG_LIST`，
 *    `PUT /api/settings` 会 400），所以它和「分类筛选」一样是**视图偏好**，存 localStorage；
 *    引擎支持的四种排序同时镜像写入 `librarySort`（`PUT` + `GET` 回读）。
 *  - 标签本身（名字/顺序）与分类归属是引擎数据，走接口写库，不是视图偏好。
 */

import type { MangaEntry } from '../data/manga'
import type { WireLibrarySort, WireSortTag } from './engine'

/** 书架排序维度。前四个与引擎 `librarySort.type` 一一对应；`tag` 是前端视图排序。 */
export type SortMode = 'recent' | 'title' | 'unread' | 'dateAdded' | 'tag'

export const SORT_STORAGE_KEY = 'shiori.library.sort'
export const FILTER_STORAGE_KEY = 'shiori.library.category'

export const SORT_LABELS: Record<SortMode, string> = {
  recent: '最近更新',
  title: '标题',
  unread: '未读优先',
  dateAdded: '最近入库',
  tag: '标签顺序',
}

const ALL_MODES: readonly SortMode[] = ['recent', 'title', 'unread', 'dateAdded', 'tag']

/**
 * 引擎 `LibrarySortType` 允许的四个维度（T57 §2.5 / engine-api `LibrarySortType`）。
 * `tag` 不在其中：引擎会以 `bad_parameter` 拒绝，所以它只做视图排序。
 */
export function engineSortFor(mode: SortMode): WireLibrarySort | null {
  switch (mode) {
    case 'recent':
      return { type: 'LAST_MANGA_UPDATE', ascending: false }
    case 'title':
      return { type: 'ALPHABETICAL', ascending: true }
    case 'unread':
      return { type: 'UNREAD_COUNT', ascending: false }
    case 'dateAdded':
      return { type: 'DATE_ADDED', ascending: false }
    case 'tag':
      return null
  }
}

/** 引擎回读的 `librarySort.type` → 视图排序；引擎独有维度（章节数/追踪分）返回 null。 */
export function sortModeFromEngine(sort: WireLibrarySort | null | undefined): SortMode | null {
  if (!sort) return null
  if (sort.type === 'LAST_MANGA_UPDATE') return 'recent'
  if (sort.type === 'ALPHABETICAL') return 'title'
  if (sort.type === 'UNREAD_COUNT') return 'unread'
  if (sort.type === 'DATE_ADDED') return 'dateAdded'
  return null
}

/** 只暴露引擎真支持的排序 + 有标签时的「标签顺序」。 */
export function sortOptions(tags: readonly WireSortTag[]): SortMode[] {
  return tags.length > 0 ? [...ALL_MODES] : ALL_MODES.filter((mode) => mode !== 'tag')
}

export function isSortMode(value: unknown): value is SortMode {
  return typeof value === 'string' && (ALL_MODES as readonly string[]).includes(value)
}

export function readStoredSort(): SortMode {
  try {
    const raw = window.localStorage.getItem(SORT_STORAGE_KEY)
    return isSortMode(raw) ? raw : 'recent'
  } catch {
    return 'recent'
  }
}

export function storeSort(mode: SortMode): void {
  try {
    window.localStorage.setItem(SORT_STORAGE_KEY, mode)
  } catch {
    /* file:// 下 localStorage 不可用时忽略：视图偏好不是关键数据 */
  }
}

/** 分类筛选：`'all'` 或分类 id；没有存过/坏值都当 `'all'`。 */
export type CategoryFilter = 'all' | number

export function readStoredCategoryFilter(): CategoryFilter {
  try {
    const raw = window.localStorage.getItem(FILTER_STORAGE_KEY)
    if (!raw || raw === 'all') return 'all'
    const id = Number.parseInt(raw, 10)
    return Number.isFinite(id) && id >= 0 ? id : 'all'
  } catch {
    return 'all'
  }
}

export function storeCategoryFilter(filter: CategoryFilter): void {
  try {
    window.localStorage.setItem(FILTER_STORAGE_KEY, filter === 'all' ? 'all' : String(filter))
  } catch {
    /* 同上 */
  }
}

function titleCompare(a: MangaEntry, b: MangaEntry): number {
  return a.title.localeCompare(b.title, 'zh-Hans-CN')
}

/**
 * 标签排序比较器（上游 `LibrarySort.Type.TagList`）：
 *
 *   indexOfFirst { manga.genres.contains(tag) } over the ordered tag list
 *
 * 升序时标签越靠前越先出现。**与上游的一处显式差异**：没有命中任何标签的作品
 * （上游值 `-1`）在本壳排到已命中的作品之后，而不是最前；本壳没有方向切换按钮，
 * 取「列表开头是用户排好的标签」这一可解释语义。相同标签/都未命中的作品按标题序。
 */
export function compareByTags(a: MangaEntry, b: MangaEntry, tags: readonly WireSortTag[]): number {
  const rankOf = (entry: MangaEntry): number => {
    for (let index = 0; index < tags.length; index += 1) {
      const name = tags[index].name
      if (entry.genres.includes(name)) return index
    }
    return tags.length
  }
  const rank = rankOf(a) - rankOf(b)
  return rank !== 0 ? rank : titleCompare(a, b)
}

/** 纯函数：给定条目、排序维度与标签顺序，返回新数组（不修改入参）。 */
export function sortLibraryEntries(
  entries: readonly MangaEntry[],
  mode: SortMode,
  tags: readonly WireSortTag[],
): MangaEntry[] {
  const sorted = [...entries]
  switch (mode) {
    case 'recent':
      sorted.sort((a, b) => b.updatedAt - a.updatedAt)
      break
    case 'title':
      sorted.sort(titleCompare)
      break
    case 'unread':
      sorted.sort((a, b) => b.unread - a.unread)
      break
    case 'dateAdded':
      sorted.sort((a, b) => b.dateAdded - a.dateAdded)
      break
    case 'tag':
      sorted.sort((a, b) => compareByTags(a, b, tags))
      break
  }
  return sorted
}

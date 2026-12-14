import { useCallback, useEffect, useMemo, useState } from 'react'
import type { EngineInfo } from '../types'
import type { MangaEntry } from '../data/manga'
import { createEngineClient } from '../lib/engine'
import type { WireCategory, WireSortTag } from '../lib/engine'
import { describeError } from '../lib/state'
import type { ErrorText } from '../lib/state'
import { PageEmpty, PageError, PageLoading, TechnicalDetails } from './PageStates'

interface CategoriesPageProps {
  info: EngineInfo | null
  onNotify: (text: string) => void
  /** 分类/标签/归属写入后让 App 重取书架、分类清单、归属与标签顺序（App 持有书架数据）。 */
  onDataChanged: () => void
}

type CategoriesState =
  | { kind: 'loading' }
  | { kind: 'ready'; categories: WireCategory[] }
  | { kind: 'error'; error: ErrorText }

type TagsState =
  | { kind: 'loading' }
  | { kind: 'ready'; tags: WireSortTag[] }
  | { kind: 'error'; error: ErrorText }

type ShelfState =
  | { kind: 'idle' }
  | { kind: 'loading' }
  | { kind: 'ready'; entries: MangaEntry[] }
  | { kind: 'error'; error: ErrorText }

/** 默认分类（系统行 id=0）的成员 = 没有任何显式分类的作品（上游 libraryView 语义）。 */
const SYSTEM_CATEGORY_ID = 0

/**
 * 一部作品在某个分类里的归属。
 * `null` = 这部作品的归属还没读到（不能猜成「不在分类里」，否则保存会误删别人的归属）。
 */
function inCategory(
  ids: readonly number[] | undefined,
  categoryId: number,
): boolean | null {
  if (!ids) return null
  if (categoryId === SYSTEM_CATEGORY_ID) return ids.length === 0
  return ids.includes(categoryId)
}

function categoryNameOf(category: WireCategory, index: number): string {
  // 引擎的系统分类行在数据库里 name 为空，端点把它映射成「默认分类」；这里兜底不丢行。
  return category.name && category.name.trim() ? category.name : index === 0 ? '默认分类' : `分类 ${category.id}`
}

function tagOrderText(tags: readonly WireSortTag[]): string {
  return tags.length > 0 ? tags.map((tag) => tag.name).join(' › ') : '（空）'
}

/**
 * 分类管理 + 排序标签（T61）。
 *
 * 数据全部走引擎接口（T57 §3.3 / §3.4）：
 *  - 分类：`GET/POST/PATCH/DELETE /api/categories`；
 *  - 作品归属：`GET /api/library` 拿书架条目，再逐部 `GET /api/library/{key}/categories` 回读
 *    真实分类 id（`mangas_categories` 直读）；保存时加入用 `mode:"add"`、移出用 `mode:"remove"`，
 *    不覆盖作品在别的分类里的归属；
 *  - 排序标签：`GET/POST/PATCH/DELETE /api/sort-tags`（PATCH 是上移/下移一位）。
 *
 * 规则：**每次写操作后都再 GET 一次**，界面上的数字/名单来自回读值；页面底部的
 * `data-categories-readback` 就是「请求 → GET 回读」的一行事实，不拿 200 当成功。
 *
 * 为什么归属要逐部回读：`GET /api/library` 的 `categories` 只有名字，筛选/勾选面板要的是分类 id；
 * 归属端点直接读 `mangas_categories`。三个列表端点（library/categories/history）在 T65 后读前都
 * 会 refresh，不存在「进程启动旧快照」的问题，逐部回读只为拿 id。
 */
export function CategoriesPage({ info, onNotify, onDataChanged }: CategoriesPageProps) {
  const client = useMemo(() => (info ? createEngineClient(info) : null), [info])

  const [tab, setTab] = useState<'categories' | 'tags'>('categories')
  const [state, setState] = useState<CategoriesState>({ kind: 'loading' })
  const [tags, setTags] = useState<TagsState>({ kind: 'loading' })
  const [shelf, setShelf] = useState<ShelfState>({ kind: 'idle' })

  const [newName, setNewName] = useState('')
  const [editingId, setEditingId] = useState<number | null>(null)
  const [editingName, setEditingName] = useState('')
  const [confirmingId, setConfirmingId] = useState<number | null>(null)
  const [deleteManga, setDeleteManga] = useState(false)

  const [manageId, setManageId] = useState<number | null>(null)
  /** 逐部回读到的分类 id；undefined = 这部还没读到/读失败 */
  const [membershipById, setMembershipById] = useState<Record<string, number[]> | null>(null)
  const [membershipError, setMembershipError] = useState<string | null>(null)
  /** 归属编辑的勾选集合；null = 还没拿到书架/归属（面板显示加载态）。 */
  const [checked, setChecked] = useState<Set<string> | null>(null)

  const [newTag, setNewTag] = useState('')
  const [confirmingTag, setConfirmingTag] = useState<string | null>(null)

  const [busy, setBusy] = useState(false)
  const [readback, setReadback] = useState<string | null>(null)

  const loadCategories = useCallback(async (): Promise<WireCategory[] | null> => {
    if (!client) {
      setState({ kind: 'error', error: { message: '引擎未就绪：没有 port/token 握手信息。', detail: null } })
      return null
    }
    setState({ kind: 'loading' })
    try {
      const value = await client.categories()
      const categories = value.categories ?? []
      setState({ kind: 'ready', categories })
      return categories
    } catch (error) {
      setState({ kind: 'error', error: describeError(error) })
      return null
    }
  }, [client])

  const loadTags = useCallback(async (): Promise<WireSortTag[] | null> => {
    if (!client) {
      setTags({ kind: 'error', error: { message: '引擎未就绪：没有 port/token 握手信息。', detail: null } })
      return null
    }
    setTags({ kind: 'loading' })
    try {
      const value = await client.sortTags()
      const list = value.tags ?? []
      setTags({ kind: 'ready', tags: list })
      return list
    } catch (error) {
      setTags({ kind: 'error', error: describeError(error) })
      return null
    }
  }, [client])

  const loadShelf = useCallback(async (): Promise<MangaEntry[] | null> => {
    if (!client) {
      setShelf({ kind: 'error', error: { message: '引擎未就绪：没有 port/token 握手信息。', detail: null } })
      return null
    }
    setShelf({ kind: 'loading' })
    try {
      const value = await client.library()
      setShelf({ kind: 'ready', entries: value.entries })
      return value.entries
    } catch (error) {
      setShelf({ kind: 'error', error: describeError(error) })
      return null
    }
  }, [client])

  useEffect(() => {
    void loadCategories()
    void loadTags()
  }, [loadCategories, loadTags])

  const categories = state.kind === 'ready' ? state.categories : []
  const manageCategory = categories.find((category) => category.id === manageId) ?? null
  const categoryNameById = useMemo(
    () => new Map(categories.map((category) => [category.id, categoryNameOf(category, 0)])),
    [categories],
  )

  /** 逐部 `GET /api/library/{key}/categories`（6 路并发）；失败的作品保持 undefined。 */
  const fetchMemberships = useCallback(
    async (entries: readonly MangaEntry[]): Promise<Record<string, number[]>> => {
      const map: Record<string, number[]> = {}
      if (!client) return map
      const queue = [...entries]
      let firstError: string | null = null
      const worker = async () => {
        for (;;) {
          const entry = queue.shift()
          if (!entry) return
          try {
            const read = await client.libraryCategories(entry.id)
            map[entry.id] = read.categoryIds
          } catch (error) {
            firstError = firstError ?? describeError(error).message
          }
        }
      }
      await Promise.all(Array.from({ length: Math.min(6, Math.max(1, entries.length)) }, worker))
      setMembershipError(firstError)
      return map
    },
    [client],
  )

  // ---------------------------------------------------------------------------
  // 分类 CRUD
  // ---------------------------------------------------------------------------
  const createCategory = useCallback(async () => {
    if (!client || busy) return
    const name = newName.trim()
    if (!name) {
      onNotify('分类名不能为空')
      return
    }
    setBusy(true)
    try {
      const result = await client.createCategory(name)
      setNewName('')
      const fresh = await loadCategories()
      setReadback(
        `POST /api/categories name=${result.category.name} → GET 回读 total=${fresh ? fresh.length : '?'}`,
      )
      onNotify(`已新建分类「${result.category.name}」`)
      onDataChanged()
    } catch (error) {
      const described = describeError(error)
      setReadback(`POST /api/categories 失败：${described.message}`)
      onNotify(`新建失败：${described.message}${described.detail ? `（${described.detail}）` : ''}`)
    } finally {
      setBusy(false)
    }
  }, [busy, client, loadCategories, newName, onDataChanged, onNotify])

  const renameCategory = useCallback(async () => {
    if (!client || editingId === null || busy) return
    const name = editingName.trim()
    if (!name) {
      onNotify('新分类名不能为空')
      return
    }
    setBusy(true)
    try {
      const result = await client.renameCategory(editingId, name)
      setEditingId(null)
      setEditingName('')
      const fresh = await loadCategories()
      const read = fresh?.find((category) => category.id === result.category.id)
      setReadback(
        `PATCH /api/categories/${result.category.id} name=${result.category.name} → ` +
          `GET 回读 name=${read ? categoryNameOf(read, 0) : '?'}`,
      )
      onNotify(`已改名为「${result.category.name}」`)
      onDataChanged()
    } catch (error) {
      const described = describeError(error)
      setReadback(`PATCH /api/categories/${editingId} 失败：${described.message}`)
      onNotify(`改名失败：${described.message}${described.detail ? `（${described.detail}）` : ''}`)
    } finally {
      setBusy(false)
    }
  }, [busy, client, editingId, editingName, loadCategories, onDataChanged, onNotify])

  const removeCategory = useCallback(
    async (category: WireCategory) => {
      if (!client || busy) return
      setBusy(true)
      try {
        await client.deleteCategory(category.id, deleteManga)
        const fresh = await loadCategories()
        setConfirmingId(null)
        setReadback(
          `DELETE /api/categories/${category.id}?deleteManga=${deleteManga} → ` +
            `GET 回读 total=${fresh ? fresh.length : '?'}`,
        )
        onNotify(deleteManga ? '分类已删除，同时把作品移出书架' : '分类已删除，作品保留在书架')
        if (manageId === category.id) {
          setManageId(null)
          setChecked(null)
          setMembershipById(null)
        }
        onDataChanged()
      } catch (error) {
        const described = describeError(error)
        setReadback(`DELETE /api/categories/${category.id} 失败：${described.message}`)
        onNotify(`删除失败：${described.message}${described.detail ? `（${described.detail}）` : ''}`)
      } finally {
        setBusy(false)
      }
    },
    [busy, client, deleteManga, loadCategories, manageId, onDataChanged, onNotify],
  )

  // ---------------------------------------------------------------------------
  // 作品归属（加入 add / 移出 remove；不覆盖别的分类）
  // ---------------------------------------------------------------------------
  const openMembership = useCallback(
    async (category: WireCategory) => {
      setManageId(category.id)
      setChecked(null)
      setMembershipById(null)
      setMembershipError(null)
      const entries = await loadShelf()
      if (!entries) return
      const map = await fetchMemberships(entries)
      setMembershipById(map)
      const inCategoryKeys = entries
        .filter((entry) => inCategory(map[entry.id], category.id) === true)
        .map((entry) => entry.id)
      setChecked(new Set(inCategoryKeys))
    },
    [fetchMemberships, loadShelf],
  )

  const toggleMember = useCallback((id: string) => {
    setChecked((previous) => {
      if (!previous) return previous
      const next = new Set(previous)
      if (next.has(id)) next.delete(id)
      else next.add(id)
      return next
    })
  }, [])

  const saveMembership = useCallback(async () => {
    if (!client || !manageCategory || checked === null || busy) return
    if (manageCategory.id === SYSTEM_CATEGORY_ID) {
      onNotify('默认分类自动收纳未分类作品。请在其他分类中添加或移除作品。')
      return
    }
    if (!membershipById) {
      onNotify('分类归属还没读回来，先重试')
      return
    }
    const entries = shelf.kind === 'ready' ? shelf.entries : []
    const unknown = entries.filter((entry) => membershipById[entry.id] === undefined)
    if (unknown.length > 0) {
      onNotify(`有 ${unknown.length} 部作品的归属没读到，不能安全保存（先重试）`)
      return
    }
    const toAdd = entries.filter(
      (entry) => checked.has(entry.id) && inCategory(membershipById[entry.id], manageCategory.id) === false,
    )
    const toRemove = entries.filter(
      (entry) => !checked.has(entry.id) && inCategory(membershipById[entry.id], manageCategory.id) === true,
    )
    if (toAdd.length === 0 && toRemove.length === 0) {
      setReadback('归属没有变化：未发送写请求')
      return
    }

    setBusy(true)
    const lines: string[] = []
    const updated = { ...membershipById }
    try {
      const apply = async (targets: MangaEntry[], mode: 'add' | 'remove') => {
        for (const entry of targets) {
          await client.setLibraryCategories(entry.id, [manageCategory.id], mode)
          // 写后 GET：回读每一部被改动的作品，而不是相信 POST 的 200。
          const read = await client.libraryCategories(entry.id)
          updated[entry.id] = read.categoryIds
          lines.push(
            `POST ${mode} key=${entry.id} → GET 回读 categoryIds=[${read.categoryIds.join(',')}]`,
          )
        }
      }
      await apply(toAdd, 'add')
      await apply(toRemove, 'remove')

      setMembershipById(updated)
      const inCategoryKeys = entries
        .filter((entry) => inCategory(updated[entry.id], manageCategory.id) === true)
        .map((entry) => entry.id)
      setChecked(new Set(inCategoryKeys))

      const fresh = await loadCategories()
      const mangaCount = fresh?.find((category) => category.id === manageCategory.id)?.mangaCount
      setReadback(
        `${lines.join('；')} → GET /api/categories 回读「${manageCategory.name}」mangaCount=${
          mangaCount ?? '?'
        }`,
      )
      onNotify(`归属已保存：加入 ${toAdd.length} 部，移出 ${toRemove.length} 部`)
      onDataChanged()
    } catch (error) {
      const described = describeError(error)
      setMembershipById(updated)
      setReadback(`归属写入失败：${described.message}${described.detail ? `（${described.detail}）` : ''}`)
      onNotify(`归属写入失败：${described.message}`)
    } finally {
      setBusy(false)
    }
  }, [
    busy,
    checked,
    client,
    loadCategories,
    manageCategory,
    membershipById,
    onDataChanged,
    onNotify,
    shelf,
  ])

  // ---------------------------------------------------------------------------
  // 排序标签
  // ---------------------------------------------------------------------------
  const createTag = useCallback(async () => {
    if (!client || busy) return
    const name = newTag.trim()
    if (!name) {
      onNotify('标签名不能为空')
      return
    }
    setBusy(true)
    try {
      const result = await client.createSortTag(name)
      setNewTag('')
      const fresh = await loadTags()
      setReadback(
        `POST /api/sort-tags name=${result.tag.name} → GET 回读 total=${fresh ? fresh.length : '?'} ` +
          `order=[${tagOrderText(fresh ?? [])}]`,
      )
      onNotify(`已新建排序标签「${result.tag.name}」`)
      onDataChanged()
    } catch (error) {
      const described = describeError(error)
      setReadback(`POST /api/sort-tags 失败：${described.message}`)
      onNotify(`新建标签失败：${described.message}${described.detail ? `（${described.detail}）` : ''}`)
    } finally {
      setBusy(false)
    }
  }, [busy, client, loadTags, newTag, onDataChanged, onNotify])

  const moveTag = useCallback(
    async (tag: WireSortTag, up: boolean) => {
      if (!client || busy) return
      setBusy(true)
      try {
        const result = await client.moveSortTag(tag.name, up)
        const fresh = await loadTags()
        setReadback(
          `PATCH /api/sort-tags/${tag.name} up=${up} → GET 回读 order=[${tagOrderText(fresh ?? result.tags)}]`,
        )
        onNotify(`标签「${tag.name}」已${up ? '上移' : '下移'}`)
        onDataChanged()
      } catch (error) {
        const described = describeError(error)
        setReadback(`PATCH /api/sort-tags/${tag.name} 失败：${described.message}`)
        onNotify(`移动失败：${described.message}`)
      } finally {
        setBusy(false)
      }
    },
    [busy, client, loadTags, onDataChanged, onNotify],
  )

  const removeTag = useCallback(
    async (tag: WireSortTag) => {
      if (!client || busy) return
      setBusy(true)
      try {
        await client.deleteSortTag(tag.name)
        const fresh = await loadTags()
        setConfirmingTag(null)
        setReadback(
          `DELETE /api/sort-tags/${tag.name} → GET 回读 total=${fresh ? fresh.length : '?'} ` +
            `order=[${tagOrderText(fresh ?? [])}]`,
        )
        onNotify(`已删除排序标签「${tag.name}」`)
        onDataChanged()
      } catch (error) {
        const described = describeError(error)
        setReadback(`DELETE /api/sort-tags/${tag.name} 失败：${described.message}`)
        onNotify(`删除标签失败：${described.message}`)
      } finally {
        setBusy(false)
      }
    },
    [busy, client, loadTags, onDataChanged, onNotify],
  )

  const tagList = tags.kind === 'ready' ? tags.tags : []
  const shelfEntries = shelf.kind === 'ready' ? shelf.entries : []
  const categoriesCount = categories.length

  const membershipLabel = (entry: MangaEntry): string => {
    const ids = membershipById?.[entry.id]
    if (ids === undefined) return membershipError ? '归属读取失败' : '归属读取中…'
    if (ids.length === 0) return '未分类'
    return ids.map((id) => categoryNameById.get(id) ?? `分类 ${id}`).join(' / ')
  }

  return (
    <div
      className="content-column more-column utility-page"
      data-content-column
      data-view="list"
      data-categories-page
      data-categories-state={state.kind}
      data-categories-count={categoriesCount}
      data-categories-tab={tab}
      data-tags-state={tags.kind}
      data-tags-count={tagList.length}
    >
      <header className="page-head">
        <p className="page-eyebrow">CATEGORIES · 分类与排序标签</p>
        <h2 className="page-head-title">分类与排序标签</h2>
        <p className="page-head-sub">
          用分类整理书架，或调整标签的优先顺序。
        </p>
        <div className="page-tabs" role="tablist" aria-label="分类页分区">
          <button
            type="button"
            role="tab"
            className={tab === 'categories' ? 'seg is-active' : 'seg'}
            aria-selected={tab === 'categories'}
            data-categories-tab-button="categories"
            onClick={() => setTab('categories')}
          >
            分类（{categoriesCount}）
          </button>
          <button
            type="button"
            role="tab"
            className={tab === 'tags' ? 'seg is-active' : 'seg'}
            aria-selected={tab === 'tags'}
            data-categories-tab-button="tags"
            onClick={() => setTab('tags')}
          >
            排序标签（{tagList.length}）
          </button>
        </div>
      </header>

      {readback && <TechnicalDetails label="查看操作记录"><p className="readback-strip" data-categories-readback>{readback}</p></TechnicalDetails>}

      {tab === 'categories' ? (
        <>
          <div className="page-head-actions category-create-row">
            <input
              className="text-input"
              type="text"
              placeholder="新分类名"
              aria-label="新分类名"
              data-category-new-name
              value={newName}
              maxLength={64}
              onChange={(event) => setNewName(event.target.value)}
              onKeyDown={(event) => {
                if (event.key === 'Enter') void createCategory()
              }}
            />
            <button type="button" className="btn-primary" data-category-create disabled={busy} onClick={() => void createCategory()}>
              新建分类
            </button>
          </div>

          {state.kind === 'loading' && <PageLoading label="正在读取分类" endpoint="GET /api/categories" />}

          {state.kind === 'error' && (
            <PageError title="分类读取失败" error={state.error} onRetry={() => void loadCategories()} />
          )}

          {state.kind === 'ready' && categories.length === 0 && (
            <PageEmpty icon="categories" title="没有分类">
              <p>输入一个分类名称，即可开始整理作品。</p>
            </PageEmpty>
          )}

          {categories.length > 0 && (
            <div className="data-rows category-rows">
              {categories.map((category, index) => {
                const name = categoryNameOf(category, index)
                const managing = manageId === category.id
                return (
                  <div
                    className="category-row"
                    key={category.id}
                    data-category-row
                    data-category-id={category.id}
                    data-category-system={String(category.isSystem)}
                  >
                    {editingId === category.id ? (
                      <div className="category-edit">
                        <input
                          className="text-input"
                          type="text"
                          aria-label={`分类 ${category.id} 的新名称`}
                          data-category-edit-input
                          value={editingName}
                          maxLength={64}
                          onChange={(event) => setEditingName(event.target.value)}
                          onKeyDown={(event) => {
                            if (event.key === 'Enter') void renameCategory()
                            if (event.key === 'Escape') setEditingId(null)
                          }}
                        />
                        <button type="button" className="btn-primary" disabled={busy} onClick={() => void renameCategory()}>
                          保存
                        </button>
                        <button type="button" className="btn-ghost" onClick={() => setEditingId(null)}>
                          取消
                        </button>
                      </div>
                    ) : (
                      <>
                        <span className="category-index" aria-hidden="true">
                          {String(category.order + 1).padStart(2, '0')}
                        </span>
                        <div className="category-main">
                          <p className="category-name">
                            {name}
                            {category.isSystem ? <span className="chip">系统</span> : null}
                            {category.hidden ? <span className="chip">隐藏</span> : null}
                          </p>
                          <p className="category-sub">
                            {category.mangaCount} 部作品
                            {category.isSystem ? ' · 收纳尚未加入其他分类的作品' : ''}
                          </p>
                        </div>
                        <div className="category-actions">
                          <button
                            type="button"
                            className="btn-ghost"
                            data-category-manage={category.id}
                            disabled={busy}
                            onClick={() => {
                              if (managing) {
                                setManageId(null)
                                setChecked(null)
                                setMembershipById(null)
                              } else {
                                void openMembership(category)
                              }
                            }}
                          >
                            {managing ? '收起作品' : '管理作品'}
                          </button>
                          <button
                            type="button"
                            className="btn-ghost"
                            data-category-rename={category.id}
                            disabled={category.isSystem || busy}
                            title={category.isSystem ? '默认分类不能改名' : '改名'}
                            onClick={() => {
                              setEditingId(category.id)
                              setEditingName(name)
                            }}
                          >
                            改名
                          </button>
                          <button
                            type="button"
                            className="btn-ghost"
                            data-category-delete={category.id}
                            disabled={category.isSystem || busy}
                            title={category.isSystem ? '默认分类不能删除' : '删除'}
                            onClick={() => {
                              setConfirmingId(category.id)
                              setDeleteManga(false)
                            }}
                          >
                            删除
                          </button>
                        </div>
                      </>
                    )}

                    {confirmingId === category.id ? (
                      <div className="category-confirm" data-category-confirm={category.id}>
                        <p>
                          删除「{name}」？分类里的 {category.mangaCount} 部作品
                          {deleteManga ? '会同时被移出书架（章节与进度保留）' : '仍留在书架；没有其他分类的作品会回到默认分类'}。
                        </p>
                        <label className="check-row">
                          <input
                            type="checkbox"
                            data-category-delete-manga
                            checked={deleteManga}
                            onChange={(event) => setDeleteManga(event.target.checked)}
                          />
                          <span>同时把这些作品移出书架</span>
                        </label>
                        <div className="state-actions">
                          <button
                            type="button"
                            className="btn-primary"
                            data-category-delete-confirm
                            disabled={busy}
                            onClick={() => void removeCategory(category)}
                          >
                            确认删除
                          </button>
                          <button type="button" className="btn-ghost" onClick={() => setConfirmingId(null)}>
                            取消
                          </button>
                        </div>
                      </div>
                    ) : null}

                    {managing ? (
                      <div className="category-membership" data-category-membership={category.id}>
                        <p className="membership-head">
                          把作品加入 / 移出「{name}」
                          <span className="membership-hint">
                            {category.isSystem
                              ? '默认分类自动收纳未分类作品。要调整归属，请打开其他分类的「管理作品」。'
                              : '勾选要加入这个分类的作品；取消勾选只会移出本分类。'}
                          </span>
                        </p>
                        {shelf.kind === 'loading' && <p className="toolbar-muted">正在读取书架…</p>}
                        {shelf.kind === 'error' && (
                          <p className="toolbar-muted" data-membership-error>
                            书架读取失败：{shelf.error.message}
                          </p>
                        )}
                        {shelf.kind === 'ready' && checked !== null && (
                          <>
                            {membershipError && (
                              <p className="toolbar-muted" data-membership-error>
                                归属读取失败：{membershipError}（未读到的作品不能安全保存）
                              </p>
                            )}
                            {shelfEntries.length === 0 && (
                              <p className="toolbar-muted">书架是空的：先把作品加入书架，再来分配分类。</p>
                            )}
                            {shelfEntries.length > 0 && (
                              <div className="membership-list" role="group" aria-label={`「${name}」的作品归属`}>
                                {shelfEntries.map((entry) => (
                                  <label className="membership-row" key={entry.id} data-membership-row={entry.id}>
                                    <input
                                      type="checkbox"
                                      data-membership-checkbox={entry.id}
                                      checked={checked.has(entry.id)}
                                      disabled={category.isSystem || busy || !membershipById}
                                      onChange={() => toggleMember(entry.id)}
                                    />
                                    <span className="membership-title">{entry.title}</span>
                                    <span className="membership-sub">{membershipLabel(entry)}</span>
                                  </label>
                                ))}
                              </div>
                            )}
                            <div className="state-actions">
                              <button
                                type="button"
                                className="btn-primary"
                                data-membership-save
                                disabled={category.isSystem || busy || shelfEntries.length === 0 || !membershipById}
                                onClick={() => void saveMembership()}
                              >
                                {category.isSystem ? '默认分类只读' : `保存归属（${checked.size} 部已勾选）`}
                              </button>
                              <button
                                type="button"
                                className="btn-ghost"
                                disabled={busy || !membershipById}
                                onClick={() => {
                                  const inCategoryKeys = shelfEntries
                                    .filter((entry) => inCategory(membershipById?.[entry.id], category.id) === true)
                                    .map((entry) => entry.id)
                                  setChecked(new Set(inCategoryKeys))
                                }}
                              >
                                重置勾选
                              </button>
                            </div>
                          </>
                        )}
                      </div>
                    ) : null}
                  </div>
                )
              })}
            </div>
          )}
        </>
      ) : (
        <>
          <div className="page-head-actions category-create-row">
            <input
              className="text-input"
              type="text"
              placeholder="新排序标签名"
              aria-label="新排序标签名"
              data-tag-new-name
              value={newTag}
              maxLength={64}
              onChange={(event) => setNewTag(event.target.value)}
              onKeyDown={(event) => {
                if (event.key === 'Enter') void createTag()
              }}
            />
            <button type="button" className="btn-primary" data-tag-create disabled={busy} onClick={() => void createTag()}>
              新建标签
            </button>
          </div>

          {tags.kind === 'loading' && <PageLoading label="正在读取排序标签" endpoint="GET /api/sort-tags" />}

          {tags.kind === 'error' && (
            <PageError title="排序标签读取失败" error={tags.error} onRetry={() => void loadTags()} />
          )}

          {tags.kind === 'ready' && tagList.length === 0 && (
            <PageEmpty icon="tag" title="没有排序标签">
              <p>
                新建排序标签后，即可在书架上选择「标签顺序」。标签越靠前，匹配的作品就越靠前。
              </p>
            </PageEmpty>
          )}

          {tagList.length > 0 && (
            <div className="data-rows tag-rows">
              {tagList.map((tag, index) => (
                <div className="tag-row" key={tag.name} data-tag-row={tag.name}>
                  <span className="category-index" aria-hidden="true">
                    {String(index + 1).padStart(2, '0')}
                  </span>
                  <div className="category-main">
                    <p className="category-name">{tag.name}</p>
                    <p className="category-sub">第 {tag.index + 1} 位</p>
                  </div>
                  <div className="category-actions">
                    <button
                      type="button"
                      className="btn-ghost"
                      data-tag-up={tag.name}
                      disabled={busy || index === 0}
                      onClick={() => void moveTag(tag, true)}
                    >
                      上移
                    </button>
                    <button
                      type="button"
                      className="btn-ghost"
                      data-tag-down={tag.name}
                      disabled={busy || index === tagList.length - 1}
                      onClick={() => void moveTag(tag, false)}
                    >
                      下移
                    </button>
                    <button
                      type="button"
                      className="btn-ghost"
                      data-tag-delete={tag.name}
                      disabled={busy}
                      onClick={() => setConfirmingTag(tag.name)}
                    >
                      删除
                    </button>
                  </div>
                  {confirmingTag === tag.name ? (
                    <div className="category-confirm" data-tag-confirm={tag.name}>
                      <p>删除排序标签「{tag.name}」？只删名字与顺序，不影响分类与作品。</p>
                      <div className="state-actions">
                        <button
                          type="button"
                          className="btn-primary"
                          data-tag-delete-confirm
                          disabled={busy}
                          onClick={() => void removeTag(tag)}
                        >
                          确认删除
                        </button>
                        <button type="button" className="btn-ghost" onClick={() => setConfirmingTag(null)}>
                          取消
                        </button>
                      </div>
                    </div>
                  ) : null}
                </div>
              ))}
            </div>
          )}

          <p className="toolbar-note">
            标签名需与作品的题材标签完全相同才会匹配；上移或下移可更改优先顺序。
          </p>
        </>
      )}
    </div>
  )
}


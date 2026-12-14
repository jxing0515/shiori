import { useCallback, useEffect, useState } from 'react'
import type { MangaEntry } from '../data/manga'
import type { EngineClient, WireCategory } from '../lib/engine'
import { describeError } from '../lib/state'
import { Icon } from './Icon'

interface ShelfActionMenuProps {
  entry: MangaEntry
  client: EngineClient | null
  categories: readonly WireCategory[]
  onClose: () => void
  /** Shelf data changed (read flags / categories / removed). */
  onChanged: () => void
  onNotify: (text: string) => void
  onOpenDetail: () => void
}

/**
 * T75: in-app shelf actions (upstream long-press menu).
 *
 * The native context menu can only run main-process commands, so the actions that need engine
 * data (category membership, unread chapter list) live here instead: they are reachable by
 * mouse, touch and keyboard, and their effects are read back from the engine.
 */
export function ShelfActionMenu({
  entry, client, categories, onClose, onChanged, onNotify, onOpenDetail,
}: ShelfActionMenuProps) {
  const [membership, setMembership] = useState<Set<number> | null>(null)
  const [busy, setBusy] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [confirmRemove, setConfirmRemove] = useState(false)

  useEffect(() => {
    setMembership(null)
    setError(null)
    setConfirmRemove(false)
    if (!client) return
    let alive = true
    void client.libraryCategories(entry.id)
      .then((value) => { if (alive) setMembership(new Set(value.categoryIds)) })
      .catch((cause) => { if (alive) setError(describeError(cause).message) })
    return () => { alive = false }
  }, [client, entry.id])

  useEffect(() => {
    const onKey = (event: KeyboardEvent) => { if (event.key === 'Escape') onClose() }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [onClose])

  const run = useCallback(async (key: string, work: () => Promise<string>) => {
    if (busy) return
    setBusy(key)
    setError(null)
    try {
      onNotify(await work())
      onChanged()
      onClose()
    } catch (cause) {
      setError(describeError(cause).message)
    } finally {
      setBusy(null)
    }
  }, [busy, onChanged, onClose, onNotify])

  const toggleCategory = (categoryId: number) => {
    if (!client || !membership || busy) return
    const next = new Set(membership)
    if (next.has(categoryId)) next.delete(categoryId)
    else next.add(categoryId)
    void run(`cat-${categoryId}`, async () => {
      await client.setLibraryCategories(entry.id, [...next], 'replace')
      const readBack = await client.libraryCategories(entry.id)
      setMembership(new Set(readBack.categoryIds))
      return next.has(categoryId) ? '已加入分类' : '已移出分类'
    })
  }

  const mark = (read: boolean) => void run(read ? 'read' : 'unread', async () => {
    if (!client) throw new Error('引擎未连接')
    const result = await client.libraryBatchAction([entry.id], read ? 'mark-read' : 'mark-unread')
    return read ? `已标记已读：${result.chaptersChanged} 话` : `已标记未读：${result.chaptersChanged} 话`
  })

  const downloadUnread = () => void run('download', async () => {
    if (!client) throw new Error('引擎未连接')
    const details = await client.mangaDetails(entry.sourceId, entry.url)
    const pending = details.chapters.filter((chapter) => !chapter.read && chapter.url.trim()).slice(0, 20)
    if (pending.length === 0) throw new Error('没有未读章节需要下载')
    let queued = 0
    for (const chapter of pending) {
      const result = await client.enqueueDownload(entry.sourceId, entry.url, chapter.url)
      if (result.queued) queued += 1
    }
    return queued > 0 ? `已加入下载：${queued} 话（更多 → 下载查看）` : '这些章节已在下载队列里'
  })

  const remove = () => void run('remove', async () => {
    if (!client) throw new Error('引擎未连接')
    await client.libraryBatchAction([entry.id], 'remove')
    return '已移出书架（阅读记录保留）'
  })

  return (
    <div className="overlay" onClick={onClose}>
      <div className="sheet shelf-actions" role="dialog" aria-modal="true" aria-label="作品操作"
        data-shelf-actions={entry.id} onClick={(event) => event.stopPropagation()}>
        <div className="sheet-head">
          <div>
            <span className="eyebrow">SHELF ACTIONS</span>
            <h2>{entry.title}</h2>
            <p className="sheet-sub">{entry.author} · {entry.sourceName}</p>
          </div>
          <button type="button" className="icon-btn" onClick={onClose} aria-label="关闭作品操作">✕</button>
        </div>
        <div className="set-rows">
          <button type="button" className="btn-ghost shelf-action" data-action="shelf-open-detail"
            onClick={() => { onClose(); onOpenDetail() }}>查看详情</button>
          <button type="button" className="btn-ghost shelf-action" data-action="shelf-mark-read"
            disabled={busy !== null} onClick={() => mark(true)}>标记已读</button>
          <button type="button" className="btn-ghost shelf-action" data-action="shelf-mark-unread"
            disabled={busy !== null} onClick={() => mark(false)}>标记未读</button>
          <button type="button" className="btn-ghost shelf-action" data-action="shelf-download-unread"
            disabled={busy !== null} onClick={downloadUnread}>下载未读章节</button>

          <div className="shelf-action-group" data-shelf-categories>
            <p className="set-footnote">分类</p>
            {membership === null && <p className="source-note">正在读取分类…</p>}
            {membership !== null && categories.filter((category) => !category.isSystem).length === 0 && (
              <p className="source-note">还没有自定义分类，可在「更多 → 分类」新建。</p>
            )}
            {membership !== null && categories.filter((category) => !category.isSystem).map((category) => (
              <button type="button" key={category.id}
                className={membership.has(category.id) ? 'btn-ghost shelf-action is-on' : 'btn-ghost shelf-action'}
                data-shelf-category={category.id} aria-pressed={membership.has(category.id)}
                disabled={busy !== null} onClick={() => toggleCategory(category.id)}>
                {membership.has(category.id) ? <Icon name="check" size={14} strokeWidth={2.4} /> : null}
                {category.name}
              </button>
            ))}
          </div>

          {confirmRemove ? (
            <div className="state-actions">
              <button type="button" className="btn-primary batch-danger" data-action="shelf-remove-confirm"
                disabled={busy !== null} onClick={remove}>确认移出书架</button>
              <button type="button" className="btn-ghost" onClick={() => setConfirmRemove(false)}>取消</button>
            </div>
          ) : (
            <button type="button" className="btn-ghost shelf-action batch-danger" data-action="shelf-remove"
              disabled={busy !== null} onClick={() => setConfirmRemove(true)}>移出书架</button>
          )}
          {error && <p className="source-error-detail" role="alert" data-shelf-actions-error>{error}</p>}
          {busy && <p className="source-note">正在处理…</p>}
        </div>
      </div>
    </div>
  )
}

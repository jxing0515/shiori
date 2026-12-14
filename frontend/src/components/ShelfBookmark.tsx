import { useEffect, useMemo, useState } from 'react'
import type { MangaEntry } from '../data/manga'
import type { EngineInfo } from '../types'
import { createEngineClient, type WireHistoryEntry } from '../lib/engine'
import { Icon } from './Icon'

interface Props {
  info: EngineInfo | null
  entries: readonly MangaEntry[]
  busy: boolean
  onRead: (entry: MangaEntry) => void
  onDetail: (entry: MangaEntry) => void
}

/** A bookmark, not a recommendation. No history, no matching shelf item, or a failed read => no strip. */
export function ShelfBookmark({ info, entries, busy, onRead, onDetail }: Props) {
  const client = useMemo(() => info && createEngineClient(info), [info])
  const [latest, setLatest] = useState<WireHistoryEntry | null>(null)
  useEffect(() => {
    let active = true
    setLatest(null)
    if (client && entries.length) {
      void client.history(1, 1).then(page => { if (active) setLatest(page.entries[0] ?? null) }).catch(() => {})
    }
    return () => { active = false }
  }, [client, entries])
  const book = latest && entries.find(item => item.sourceId === latest.sourceId && item.url === latest.mangaUrl)
  if (!latest || !book) return null
  return (
    <aside className="shelf-bookmark aligned" aria-label="最近阅读" data-shelf-bookmark>
      <div className="bookmark-inner">
        <svg className="bookmark-tab" viewBox="0 0 22 32" aria-hidden="true"><path d="M2 0h18v29l-9-6-9 6z" /></svg>
        <div className="bookmark-copy">
          <span className="bookmark-label">{latest.read ? '最近读过' : '上次读到'}</span>
          <strong title={book.title}>{book.title}</strong>
          <span className="bookmark-position">{latest.chapterName} · {latest.read ? '已读' : `第 ${latest.lastPageRead + 1} 页`}</span>
        </div>
        <button type="button" className="btn-ghost bookmark-action" data-action="open-bookmark" disabled={busy}
          onClick={() => latest.read ? onDetail(book) : onRead(book)}>
          {busy ? '打开中…' : latest.read ? '查看章节' : '继续阅读'} <Icon name="chevron-right" size={15} />
        </button>
      </div>
    </aside>
  )
}

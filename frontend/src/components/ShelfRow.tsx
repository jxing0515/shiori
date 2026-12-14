import { useState } from 'react'
import type { CSSProperties, KeyboardEvent, MouseEvent } from 'react'
import type { MangaEntry } from '../data/manga'
import { readChaptersOf, unreadOf, updatedLabel } from '../data/manga'
import { Icon } from './Icon'

interface ShelfRowProps {
  manga: MangaEntry
  onOpen: (manga: MangaEntry) => void
  onContext: (event: MouseEvent, id: string) => void
  /** 搜索结果行：源搜索结果常没有章节数（chapterCount=null），如实显示「章节数未知」，不冒充 0 话 */
  sourceResult?: boolean
  /** T72: shelf multi-select. */
  selectable?: boolean
  selected?: boolean
  onToggleSelect?: (id: string) => void
  /** T75: open the in-app shelf action menu. */
  onActions?: (manga: MangaEntry) => void
}

export function ShelfRow({ manga, onOpen, onContext, sourceResult = false, selectable = false, selected = false, onToggleSelect, onActions }: ShelfRowProps) {
  const [coverBroken, setCoverBroken] = useState(false)
  const unread = unreadOf(manga)
  const read = readChaptersOf(manga)
  const coverStyle = { '--hue': String(manga.hue) } as CSSProperties

  const activate = () => (selectable ? onToggleSelect?.(manga.id) : onOpen(manga))
  const onKeyDown = (event: KeyboardEvent<HTMLElement>) => {
    if (event.key === 'Enter' || event.key === ' ') {
      event.preventDefault()
      activate()
    }
  }

  return (
    <article
      className={`shelf-row${selected ? ' is-selected' : ''}`}
      data-row-selected={selectable ? String(selected) : undefined}
      aria-checked={selectable ? selected : undefined}
      data-manga-id={manga.id}
      tabIndex={0}
      role={selectable ? 'checkbox' : 'button'}
      aria-label={manga.chapterCountKnown ? `${manga.title}，${manga.author}，共 ${manga.totalChapters} 话，未读 ${unread} 话` : `${manga.title}，${manga.author}，${manga.sourceName}`}
      onClick={activate}
      onKeyDown={onKeyDown}
      onContextMenu={(event) => onContext(event, manga.id)}
    >
      {selectable && (
        <span className={`row-check${selected ? ' is-on' : ''}`} aria-hidden="true">
          {selected ? <Icon name="check" size={14} strokeWidth={2.4} /> : null}
        </span>
      )}
      <div className="row-cover" style={coverStyle}>
        <div className="cover-art" aria-hidden="true" />
        {manga.coverUrl && !coverBroken && (
          <img
            className="cover-img"
            src={manga.coverUrl}
            alt=""
            draggable={false}
            onError={() => setCoverBroken(true)}
          />
        )}
        <div className="cover-glyph" aria-hidden="true">{manga.title.slice(0, 1)}</div>
      </div>

      <div className="row-main">
        <div className="row-title">{manga.title}</div>
        <div className="row-sub">
          {manga.author} · {manga.sourceName} · {manga.status}
          {manga.lang ? ` · ${manga.lang}` : ''}
        </div>
      </div>

      {!selectable && onActions && (
        <button type="button" className="card-actions row-actions" data-action="shelf-actions" data-manga-key={manga.id}
          aria-label={`${manga.title} 的更多操作`} aria-haspopup="dialog"
          onClick={(event) => { event.stopPropagation(); onActions(manga) }}>
          <Icon name="ellipsis" size={18} />
        </button>
      )}
      <div className="row-meta">
        {sourceResult ? (
          <>
            <span className="row-chapters">
              {manga.chapterCountKnown ? `共 ${manga.totalChapters} 话` : '章节数未知'}
            </span>
            <span className={manga.inLibrary ? 'row-unread row-library' : 'row-unread'}>
              {manga.inLibrary ? '在书架' : '未加入'}
            </span>
            {manga.updatedAt > 0 && <span className="row-time">{updatedLabel(manga.updatedAt)}</span>}
          </>
        ) : (
          <>
            <span className="row-chapters">共 {manga.totalChapters} 话</span>
            <span className={unread > 0 ? 'row-unread is-unread' : 'row-unread'}>
              {unread > 0 ? `未读 ${unread}` : read > 0 ? '已读完' : '未开始'}
            </span>
            <span className="row-time">{updatedLabel(manga.updatedAt)}</span>
          </>
        )}
      </div>
    </article>
  )
}

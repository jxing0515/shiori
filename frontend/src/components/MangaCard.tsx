import { useState } from 'react'
import type { CSSProperties, KeyboardEvent, MouseEvent } from 'react'
import type { MangaEntry } from '../data/manga'
import { readChaptersOf, unreadOf } from '../data/manga'
import type { CardMarkers } from '../lib/settings'
import { Icon } from './Icon'

interface MangaCardProps {
  manga: MangaEntry
  onOpen: (manga: MangaEntry) => void
  onContext: (event: MouseEvent, id: string) => void
  /** 源内浏览/搜索结果传 true：在封面右上角显示「在书架」角标（书架页自己不用） */
  showLibraryState?: boolean
  /** 设置 → 库 的卡片标记（T58）；缺省值等于改动前的行为 */
  markers?: CardMarkers
  /** T72: shelf multi-select. */
  selectable?: boolean
  selected?: boolean
  onToggleSelect?: (id: string) => void
  /** T75: open the in-app shelf action menu. */
  onActions?: (manga: MangaEntry) => void
}

export function MangaCard({ manga, onOpen, onContext, showLibraryState = false, markers, selectable = false, selected = false, onToggleSelect, onActions }: MangaCardProps) {
  const [coverBroken, setCoverBroken] = useState(false)
  const unread = unreadOf(manga)
  const read = readChaptersOf(manga)
  const progress = manga.totalChapters > 0 ? read / manga.totalChapters : 0
  const coverStyle = { '--hue': String(manga.hue) } as CSSProperties
  const flags = markers ?? {
    unread: true,
    local: true,
    download: false,
    language: true,
    source: true,
    categories: false,
    panorama: false,
  }

  const activate = () => (selectable ? onToggleSelect?.(manga.id) : onOpen(manga))
  const onKeyDown = (event: KeyboardEvent<HTMLElement>) => {
    if (event.key === 'Enter' || event.key === ' ') {
      event.preventDefault()
      activate()
    }
  }

  return (
    <article
      className={`${flags.panorama ? 'manga-card is-panorama' : 'manga-card'}${selected ? ' is-selected' : ''}`}
      data-manga-id={manga.id}
      data-card-panorama={String(flags.panorama)}
      data-card-selected={selectable ? String(selected) : undefined}
      tabIndex={0}
      role={selectable ? 'checkbox' : 'button'}
      aria-checked={selectable ? selected : undefined}
      aria-label={
        manga.chapterCountKnown
          ? `${manga.title}，${manga.author}，未读 ${unread} 话`
          : `${manga.title}，${manga.author}`
      }
      onClick={activate}
      onKeyDown={onKeyDown}
      onContextMenu={(event) => onContext(event, manga.id)}
    >
      <div className="cover" style={coverStyle}>
        <div className="cover-art" aria-hidden="true" />
        {manga.coverUrl && !coverBroken && (
          <img
            className="cover-img"
            src={manga.coverUrl}
            alt=""
            draggable={false}
            loading="lazy"
            decoding="async"
            onError={() => setCoverBroken(true)}
          />
        )}
        <div className="cover-glyph" aria-hidden="true">{manga.title.slice(0, 1)}</div>
        {selectable && <span className="cover-check" aria-hidden="true">{selected ? <Icon name="check" size={14} strokeWidth={2.4} /> : null}</span>}
        {flags.language && manga.lang && <span className="cover-lang">{manga.lang}</span>}
        {showLibraryState && manga.inLibrary && <span className="badge badge-library">在书架</span>}
        {flags.unread && unread > 0 && <span className="badge badge-unread">{unread}</span>}
        {flags.local && manga.local && <span className="badge badge-local">本地</span>}
        {flags.download && manga.downloadCount > 0 && (
          <span className="badge badge-download" data-card-badge="download">
            <Icon name="downloads" size={12} strokeWidth={2} />{manga.downloadCount}
          </span>
        )}
        {manga.chapterCountKnown && manga.totalChapters > 0 && (
          <div
            className="cover-meter"
            role="img"
            aria-label={`已读 ${read} / ${manga.totalChapters} 话`}
          >
            <i style={{ width: `${Math.round(progress * 100)}%` }} />
          </div>
        )}
      </div>

      <div className="card-body">
        <h3 className="card-title">{manga.title}</h3>
        {!selectable && onActions && (
          <button type="button" className="card-actions" data-action="shelf-actions" data-manga-key={manga.id}
            aria-label={`${manga.title} 的更多操作`} aria-haspopup="dialog"
            onClick={(event) => { event.stopPropagation(); onActions(manga) }}>
            <Icon name="ellipsis" size={18} />
          </button>
        )}
        <p className="card-sub">
          {manga.author}
          {flags.source ? ` · ${manga.sourceName}` : ''}
        </p>
        {flags.categories && manga.categories.length > 0 && (
          <p className="card-cats" data-card-categories>
            {manga.categories.slice(0, 3).map((name) => (
              <span className="chip" key={name}>{name}</span>
            ))}
          </p>
        )}
      </div>
    </article>
  )
}

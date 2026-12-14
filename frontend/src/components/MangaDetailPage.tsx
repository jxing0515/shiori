import { useCallback, useEffect, useId, useMemo, useRef, useState } from 'react'
import type { CSSProperties } from 'react'
import type { EngineInfo } from '../types'
import type { WireChapter, WireMangaDetails } from '../lib/engine'
import { createEngineClient } from '../lib/engine'
import type { ErrorText, LoadState } from '../lib/state'
import { describeError } from '../lib/state'
import { dateLabel, hueForId, statusLabel } from '../data/manga'
import { copyText } from '../lib/shell'
import { BrowseIssue } from './BrowseIssue'
import { chooseReadingTarget } from './detailReading'
import { Icon } from './Icon'

interface MangaDetailPageProps {
  info: EngineInfo | null
  sourceId: string
  url: string
  sourceName: string | null
  onBack: () => void
  onNotify: (text: string) => void
  onLibraryChanged: () => void
  onOpenChapter: (chapter: WireChapter) => void
}

function ChapterRow({ chapter, lastUrl, open, downloaded, downloading, onDownload }: {
  chapter: WireChapter
  lastUrl: string | null
  open: (chapter: WireChapter) => void
  downloaded: boolean
  downloading: boolean
  onDownload: (chapter: WireChapter) => void
}) {
  const last = chapter.url === lastUrl
  const name = chapter.name.trim() || '未命名章节'
  const number = chapter.chapterNumber != null && Number.isFinite(chapter.chapterNumber) && chapter.chapterNumber >= 0 ? chapter.chapterNumber : null
  const extras = [chapter.scanlator, chapter.pageCount > 0 ? `${chapter.pageCount} 页` : null,
    chapter.uploadedAt > 0 ? dateLabel(chapter.uploadedAt) : null, chapter.bookmark ? '已收藏' : null].filter(Boolean)
  return <li className={`chapter-row${chapter.read ? ' is-read' : ''}${last ? ' is-last' : ''}`}
    data-chapter-url={chapter.url} data-chapter-read={String(Boolean(chapter.read))} data-chapter-pages={chapter.pageCount}
    data-chapter-downloaded={String(downloaded)}>
    <button type="button" className="chapter-hit" data-action="open-chapter" disabled={!chapter.url.trim()}
      aria-label={`阅读章节：${name}`} onClick={() => open(chapter)}>
      <span className="chapter-index" aria-hidden="true">{number ?? '—'}</span>
      <span className="chapter-main"><span className="chapter-name">{name}</span>
        {extras.length > 0 && <span className="chapter-meta">{extras.join(' · ')}</span>}</span>
      <span className={`chapter-state${chapter.read ? ' is-read' : ''}`}>{chapter.read ? '已读' : chapter.lastPageRead > 0 ? `第 ${chapter.lastPageRead + 1} 页` : '未读'}
        {last && <small>上次阅读</small>}</span>
    </button>
    <button type="button" className={downloaded ? 'chapter-dl is-done' : 'chapter-dl'}
      data-action="download-chapter" data-chapter-dl-url={chapter.url}
      disabled={downloaded || downloading || !chapter.url.trim()}
      title={downloaded ? '已下载，可离线阅读' : downloading ? '已加入下载队列' : '下载这一章'}
      aria-label={downloaded ? `已下载：${name}` : `下载章节：${name}`}
      onClick={() => onDownload(chapter)}>
      {downloaded ? '已下载' : downloading ? '下载中' : '下载'}
    </button>
  </li>
}

export function MangaDetailPage({ info, sourceId, url, sourceName, onBack, onNotify, onLibraryChanged, onOpenChapter }: MangaDetailPageProps) {
  const client = useMemo(() => info && createEngineClient(info), [info])
  const [detail, setDetail] = useState<LoadState<WireMangaDetails>>({ kind: 'loading' })
  const [inLibrary, setInLibrary] = useState(false)
  const [busy, setBusy] = useState<'add' | 'remove' | null>(null)
  const [actionError, setActionError] = useState<ErrorText | null>(null)
  const [coverBroken, setCoverBroken] = useState(false)
  const [expanded, setExpanded] = useState(false)
  const [chapterQuery, setChapterQuery] = useState('')
  const [unreadOnly, setUnreadOnly] = useState(false)
  const [downloadedUrls, setDownloadedUrls] = useState<Set<string>>(() => new Set())
  const [downloadingUrls, setDownloadingUrls] = useState<Set<string>>(() => new Set())
  const [downloadBusy, setDownloadBusy] = useState(false)
  const seq = useRef(0)
  const writing = useRef(false)
  const synopsisId = useId()

  const load = useCallback(async () => {
    const run = ++seq.current
    writing.current = false
    setDetail({ kind: 'loading' }); setBusy(null); setActionError(null); setCoverBroken(false)
    setExpanded(false); setChapterQuery(''); setUnreadOnly(false)
    try {
      if (!client) throw new Error('尚未连接到本地引擎。')
      const value = await client.mangaDetails(sourceId, url)
      if (seq.current !== run) return
      setDetail({ kind: 'ready', value }); setInLibrary(Boolean(value.manga.inLibrary))
    } catch (error) {
      if (seq.current === run) setDetail({ kind: 'error', ...describeError(error) })
    }
  }, [client, sourceId, url])
  useEffect(() => { void load(); return () => { seq.current++ } }, [load])

  /** Offline state of this manga's chapters comes from the download engine, not from a guess. */
  const refreshDownloaded = useCallback(async () => {
    if (!client) return
    try {
      const status = await client.downloadStatus(sourceId, url)
      setDownloadedUrls(new Set(status.chapterUrls))
    } catch {
      /* the reader still works online; download state is advisory */
    }
  }, [client, sourceId, url])

  useEffect(() => { void refreshDownloaded() }, [refreshDownloaded])

  const downloadChapter = useCallback(async (chapter: WireChapter): Promise<boolean> => {
    if (!client || !chapter.url.trim()) return false
    try {
      const result = await client.enqueueDownload(sourceId, url, chapter.url)
      setDownloadingUrls((previous) => new Set(previous).add(chapter.url))
      if (!result.queued) {
        setDownloadedUrls((previous) => new Set(previous).add(chapter.url))
        setDownloadingUrls((previous) => {
          const next = new Set(previous)
          next.delete(chapter.url)
          return next
        })
      }
      return result.queued
    } catch (error) {
      onNotify(`加入下载失败：${describeError(error).message}`)
      return false
    }
  }, [client, onNotify, sourceId, url])

  // Queued chapters finish asynchronously; re-read the disk state a few times instead of polling forever.
  useEffect(() => {
    if (downloadingUrls.size === 0) return
    let cancelled = false
    const timers = [1200, 3000, 7000].map((delay) => window.setTimeout(() => {
      if (!cancelled) void refreshDownloaded()
    }, delay))
    return () => { cancelled = true; timers.forEach((id) => window.clearTimeout(id)) }
  }, [downloadingUrls, refreshDownloaded])

  const downloadAllUnread = async () => {
    const chapters = (data?.chapters ?? []).filter((chapter) => !downloadedUrls.has(chapter.url)).slice(0, 20)
    if (chapters.length === 0) {
      onNotify('所有章节都已下载')
      return
    }
    setDownloadBusy(true)
    let queued = 0
    for (const chapter of chapters) {
      if (await downloadChapter(chapter)) queued += 1
    }
    setDownloadBusy(false)
    onNotify(queued > 0 ? `已加入下载：${queued} 章（可在「更多 → 下载」查看）` : '这些章节已经在队列或磁盘里')
  }

  const data = detail.kind === 'ready' ? detail.value : null
  const manga = data?.manga
  const cleanSource = sourceName?.trim() && sourceName !== `来源 ${sourceId}` ? sourceName.trim() : null
  const target = useMemo(() => data && chooseReadingTarget(data), [data])
  const saveShelf = async (add: boolean) => {
    if (!client || !manga || writing.current) return
    const run = seq.current
    writing.current = true; setBusy(add ? 'add' : 'remove'); setActionError(null)
    try {
      if (add) {
        const result = await client.addToLibrary(sourceId, url)
        if (!result.added && !result.alreadyInLibrary) throw new Error('书架尚未确认加入这部作品。')
      } else {
        const result = await client.removeFromLibrary(manga.key || `${sourceId}/${url}`)
        if (!result.removed) throw new Error('书架尚未确认移出这部作品。')
      }
      onLibraryChanged()
      if (seq.current !== run) return
      setInLibrary(add); onNotify(add ? `已加入书架：${manga.title}` : '已移出书架，阅读记录仍保留')
    } catch (error) {
      if (seq.current === run) setActionError(describeError(error))
    } finally {
      if (seq.current === run) { writing.current = false; setBusy(null) }
    }
  }
  const copyTitle = async () => {
    if (!manga) return
    const ok = await copyText(manga.title)
    onNotify(ok ? '已复制作品名' : '无法复制，请检查剪贴板权限')
  }

  const cover = manga ? client?.imageUrl(manga.coverPath) ?? (manga.thumbnailUrl?.startsWith('data:') ? manga.thumbnailUrl : null) : null
  const synopsis = manga?.description?.trim() || ''
  const lengthy = synopsis.length > 160 || synopsis.split('\n').length > 4
  const visibleChapters = useMemo(() => {
    const q = chapterQuery.trim().toLocaleLowerCase()
    return (data?.chapters ?? []).filter((ch) => (!unreadOnly || !ch.read) && (!q ||
      `${ch.name}\n${ch.chapterNumber ?? ''}\n${ch.scanlator ?? ''}`.toLocaleLowerCase().includes(q)))
  }, [data, chapterQuery, unreadOnly])
  const cleared = () => { setUnreadOnly(false); setChapterQuery('') }
  const filtering = Boolean(chapterQuery.trim() || unreadOnly)

  return <div className="content-column library-list detail-screen browse-ux" data-content-column data-view="list"
    data-detail-state={detail.kind} data-detail-source={sourceId} data-detail-url={url}
    data-detail-in-library={data ? String(inLibrary) : ''} data-detail-chapters={data?.chapters.length ?? ''}>
    <header className="detail-head"><div className="detail-head-row">
      <button type="button" className="btn-ghost" data-action="back-from-detail" onClick={onBack}>
        <Icon name="chevron-left" size={15} /> 返回
      </button>
      {cleanSource && <span className="detail-breadcrumb">来自 {cleanSource}</span>}
    </div></header>
    {detail.kind === 'loading' && <div className="detail-loading" role="status" aria-busy="true"><p className="skeleton-note">正在加载作品和章节…</p>
      <div className="detail-skeleton-hero" aria-hidden="true"><div className="skeleton-cover detail-skeleton-cover" />
        <div className="detail-skeleton-lines"><div className="skeleton-line" /><div className="skeleton-line skeleton-line-short" /></div></div></div>}
    {detail.kind === 'error' && <div className="source-error source-state-block" data-detail-error role="alert">
      <BrowseIssue title="暂时无法打开这部作品" issue={detail} hint="重试以重新获取章节，或返回上一页选择其他作品。" />
      <div className="state-actions"><button type="button" className="btn-primary" data-action="retry-detail" onClick={() => void load()}>重试</button>
        <button type="button" className="btn-ghost" onClick={onBack}>返回上一页</button></div></div>}
    {data && manga && <div className="find-detail-layout">
      <div className="find-book-summary">
        <section className="detail-hero" data-detail-hero>
          <div className="detail-cover detail-cover-lg" style={{ '--hue': String(hueForId(manga.key || `${sourceId}/${url}`)) } as CSSProperties}>
            <div className="cover-art" aria-hidden="true" />
            {cover && !coverBroken ? <img className="cover-img" src={cover} alt="" draggable={false} onError={() => setCoverBroken(true)} />
              : <span className="cover-glyph" aria-hidden="true">{Array.from(manga.title)[0]}</span>}
          </div>
          <div className="detail-hero-main">
            <div className="detail-meta"><span className="find-status">{statusLabel(manga.status)}</span><span>{data.chapters.length} 话</span></div>
            <h1 className="detail-title" data-detail-title title={manga.title}>{manga.title}</h1>
            <p className="detail-author">{manga.author?.trim() || '作者未注明'}{manga.artist?.trim() && manga.artist.trim() !== manga.author?.trim() && ` · 作画 ${manga.artist.trim()}`}</p>
            {manga.genres.length > 0 && <div className="find-genres">{[...new Set(manga.genres)].slice(0, 6).map((g) => <span className="chip" key={g}>{g}</span>)}</div>}
          </div>
          <div className="find-book-cta">
            <div className="detail-actions">
              <button type="button" className="btn-primary" data-action="start-reading" disabled={!target}
                title={target ? target.chapter.name : '暂时没有可读章节'} onClick={() => { if (target) onOpenChapter(target.chapter) }}>
                {target?.label ?? '暂无可读章节'}</button>
              {inLibrary ? <button type="button" className="btn-ghost find-shelved" data-action="library-state" disabled>
                <Icon name="check" size={14} strokeWidth={2.2} /> 已在书架
              </button>
                : <button type="button" className={target ? 'btn-ghost' : 'btn-primary'} data-action="add-library" disabled={busy !== null} onClick={() => void saveShelf(true)}>{busy === 'add' ? '正在加入…' : '加入书架'}</button>}
            </div>
            <p className="detail-progress" data-detail-progress>
              {target ? <>{target.label === '开始阅读' ? '从这里开始' : '打开章节'}：<strong>{target.chapter.name || '未命名章节'}</strong></> : '书源暂未提供可读章节'}
              {data.progress.totalChapters > 0 && <span>已读 {data.progress.readChapters}/{data.progress.totalChapters} 话</span>}
            </p>
            {actionError && <div className="source-error detail-action-error" data-detail-action-error role="alert">
              <BrowseIssue title={inLibrary ? '未能移出书架' : '未能加入书架'} issue={actionError} hint="当前书架状态没有改变，可以再试一次。" />
              <button type="button" className="btn-ghost" disabled={busy !== null} onClick={() => void saveShelf(!inLibrary)}>重试</button></div>}
          </div>
        </section>
        <section className="find-synopsis"><h3>作品简介</h3>
          <p id={synopsisId} className={`synopsis detail-synopsis${lengthy && !expanded ? ' is-preview' : ''}`} data-detail-synopsis>{synopsis || '暂无简介。'}</p>
          {lengthy && <button type="button" className="find-text-button" aria-expanded={expanded} aria-controls={synopsisId} onClick={() => setExpanded(!expanded)}>{expanded ? '收起简介' : '展开完整简介'}</button>}
        </section>
        <details className="find-book-options"><summary>作品选项</summary><div className="find-tools">
          <button type="button" className="btn-ghost" data-action="copy-title" onClick={() => void copyTitle()}>复制标题</button>
          {inLibrary && <button type="button" className="btn-ghost" data-action="remove-library" disabled={busy !== null} onClick={() => void saveShelf(false)}>{busy === 'remove' ? '正在移出…' : '移出书架'}</button>}
        </div>{inLibrary && <p>移出书架不会清除阅读记录。</p>}</details>
      </div>
      <section className="chapter-section" data-chapter-section>
        <header className="chapter-head"><h3 className="chapter-heading">章节目录</h3><span className="chapter-head-count" data-chapter-count>{data.chapters.length} 话</span>
          {data.chapters.length > 0 && <span className="chapter-head-progress">未读 {Math.max(0, data.progress.totalChapters - data.progress.readChapters)} 话</span>}
          {data.chapters.length > 0 && <button type="button" className="btn-ghost chapter-download-all"
            data-action="download-all" disabled={downloadBusy} onClick={() => void downloadAllUnread()}>
            {downloadBusy ? '正在加入…' : '下载全部未读'}
          </button>}</header>
        {data.chapters.length === 0 ? <div className="source-empty" data-chapters-empty>
          <p className="source-empty-title">暂时没有章节</p><p className="source-empty-sub">可以先加入书架，稍后再来查看。</p>
          <button type="button" className="btn-ghost" onClick={() => void load()}>刷新章节</button></div> : <>
          {data.chapters.length >= 6 && <div className="find-chapter-filters"><input type="search" value={chapterQuery} onChange={(e) => setChapterQuery(e.target.value)}
            placeholder="查找章节名或编号" aria-label="查找章节" autoComplete="off" spellCheck={false} />
            <button type="button" className="btn-ghost" aria-pressed={unreadOnly} onClick={() => setUnreadOnly(!unreadOnly)}>只看未读</button></div>}
          {filtering && <p className="find-chapter-count" aria-live="polite">显示 {visibleChapters.length} / {data.chapters.length} 话</p>}
          {visibleChapters.length ? <ul className="chapter-list">{visibleChapters.map((chapter) => <ChapterRow key={chapter.url} chapter={chapter}
            lastUrl={data.progress.lastReadChapterUrl ?? data.lastReadChapterUrl} open={onOpenChapter}
            downloaded={downloadedUrls.has(chapter.url)} downloading={downloadingUrls.has(chapter.url)}
            onDownload={(value) => void downloadChapter(value)} />)}</ul>
            : <div className="source-empty"><p className="source-empty-title">没有符合条件的章节</p>
              <button type="button" className="btn-ghost" onClick={cleared}>查看全部章节</button></div>}
        </>}
      </section>
    </div>}
  </div>
}

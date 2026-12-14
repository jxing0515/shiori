import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import type { FormEvent } from 'react'
import type { EngineInfo } from '../types'
import type { BrowseOrder, SourceDetail, SourceSummary, WireManga, WireMangaPage } from '../lib/engine'
import { createEngineClient, toMangaEntry } from '../lib/engine'
import { openAppFolder } from '../lib/shell'
import { describeError } from '../lib/state'
import type { ErrorText } from '../lib/state'
import { MangaCard } from './MangaCard'
import { ShelfRow } from './ShelfRow'
import { SourceInfoPanel } from './SourceInfoPanel'
import { SourcePreferenceEditor } from './SourcePreferenceEditor'
import { BrowseIssue } from './BrowseIssue'

export type SourceTab = 'browse' | 'search'
interface SourcePageProps {
  info: EngineInfo | null
  source: SourceSummary
  tab: SourceTab
  onTabChange: (tab: SourceTab) => void
  order: BrowseOrder
  onOrderChange: (order: BrowseOrder) => void
  view: 'grid' | 'list'
  onBack: () => void
  onOpenManga: (manga: WireManga) => void
  onNotify: (text: string) => void
  libraryKeys?: ReadonlySet<string>
}
type ReadyPage = { kind: 'ready'; items: WireManga[]; page: number; hasNext: boolean; truncated: boolean; more: 'idle' | 'loading' | 'error'; moreError: ErrorText | null }
type Result = ReadyPage | { kind: 'loading' | 'empty'; page: number } | { kind: 'error'; page: number; issue: ErrorText }
type SearchResult = { kind: 'idle' } | (Result & { query: string })
const ORDER = { popular: '热门', latest: '最新' } as const
const keyOf = (manga: WireManga) => manga.key || `${manga.sourceId}/${manga.url}`
function collect(response: WireMangaPage, previous?: ReadyPage): Result {
  const items = [...(previous?.items ?? [])]
  const seen = new Set(items.map(keyOf))
  for (const item of response.mangas ?? []) {
    const key = keyOf(item)
    if (seen.has(key)) continue
    seen.add(key); items.push(item)
  }
  if (!items.length) return { kind: 'empty', page: response.page }
  return { kind: 'ready', items, page: response.page, hasNext: response.hasNextPage && items.length > (previous?.items.length ?? 0),
    truncated: response.truncated, more: 'idle', moreError: null }
}

export function SourcePage({ info, source, tab, onTabChange, order, onOrderChange, view, onBack, onOpenManga, onNotify, libraryKeys }: SourcePageProps) {
  const client = useMemo(() => info && createEngineClient(info), [info])
  const [browse, setBrowse] = useState<Result>({ kind: 'loading', page: 1 })
  const [search, setSearch] = useState<SearchResult>({ kind: 'idle' })
  const [queryInput, setQueryInput] = useState('')
  const [pageInput, setPageInput] = useState('1')
  const [panel, setPanel] = useState<'info' | 'preferences' | null>(null)
  const [detail, setDetail] = useState<SourceDetail | null>(null)
  const [localPath, setLocalPath] = useState<string | null>(null)
  const field = useRef<HTMLInputElement>(null)

  useEffect(() => {
    if (!client || source.id !== 'local') return
    let alive = true
    void client.localSource()
      .then((value) => { if (alive) setLocalPath(value.path) })
      .catch(() => { if (alive) setLocalPath(null) })
    return () => { alive = false }
  }, [client, source.id])
  const browseSeq = useRef(0)
  const searchSeq = useRef(0)
  const currentDetail = detail?.id === source.id ? detail : null
  const supportsLatest = currentDetail?.supportsLatest ?? source.supportsLatest

  useEffect(() => {
    let active = true
    setDetail(null); setSearch({ kind: 'idle' }); setQueryInput(''); setPanel(null)
    void client?.sourceDetail(source.id).then((value) => { if (active) setDetail(value) }).catch(() => { /* list metadata still works */ })
    return () => { active = false; searchSeq.current++ }
  }, [client, source.id])

  const loadBrowse = useCallback(async (target: number, previous?: ReadyPage) => {
    if (!Number.isSafeInteger(target) || target < 1 || target > 2147483647) { onNotify('请输入有效的正整数页码'); return }
    const seq = ++browseSeq.current
    if (previous) setBrowse({ ...previous, more: 'loading', moreError: null })
    else { setBrowse({ kind: 'loading', page: target }); setPageInput(String(target)) }
    try {
      if (!client) throw new Error('尚未连接到本地引擎。')
      const response = await client.sourceBrowse(source.id, order, target)
      if (seq !== browseSeq.current) return
      setBrowse(collect(response, previous)); setPageInput(String(response.page))
    } catch (cause) {
      if (seq !== browseSeq.current) return
      const issue = describeError(cause)
      setBrowse(previous ? { ...previous, more: 'error', moreError: issue } : { kind: 'error', issue, page: target })
    }
  }, [client, source.id, order, onNotify])

  useEffect(() => {
    void loadBrowse(1)
    return () => { browseSeq.current++ }
  }, [loadBrowse])

  const runSearch = async (raw: string, previous?: ReadyPage) => {
    const query = raw.trim()
    if (!query) return
    const seq = ++searchSeq.current
    const page = previous ? previous.page + 1 : 1
    setSearch(previous ? { ...previous, query, more: 'loading', moreError: null } : { kind: 'loading', query, page })
    try {
      if (!client) throw new Error('尚未连接到本地引擎。')
      const response = await client.sourceSearch(source.id, query, page)
      if (seq !== searchSeq.current) return
      if (response.query != null && response.query !== query) throw new Error('书源返回的结果与本次关键词不一致。')
      setSearch({ ...collect(response, previous), query })
    } catch (cause) {
      if (seq !== searchSeq.current) return
      const issue = describeError(cause)
      setSearch(previous ? { ...previous, query, more: 'error', moreError: issue } : { kind: 'error', query, page, issue })
    }
  }
  const clearSearch = () => { searchSeq.current++; setQueryInput(''); setSearch({ kind: 'idle' }); field.current?.focus() }
  const showBrowse = (value: BrowseOrder) => { onOrderChange(value); onTabChange('browse') }
  const submitSearch = (e: FormEvent) => { e.preventDefault(); if (!queryInput.trim()) return; onTabChange('search'); void runSearch(queryInput) }
  const retryCurrent = () => {
    setPanel(null)
    if (tab === 'search') { if (search.kind !== 'idle') void runSearch(search.query); else field.current?.focus() }
    else void loadBrowse(browse.kind === 'error' ? browse.page : 1)
  }
  const count = (r: Result | SearchResult) => r.kind === 'ready' ? r.items.length : 0
  const entries = useMemo(() => {
    const result = tab === 'browse' ? browse : search
    if (result.kind !== 'ready') return []
    return result.items.map((wire) => {
      const entry = toMangaEntry(wire, () => source, (path) => client?.imageUrl(path) ?? null)
      if (libraryKeys) entry.inLibrary = libraryKeys.has(`${wire.sourceId}/${wire.url}`)
      return { wire, entry }
    })
  }, [tab, browse, search, source, client, libraryKeys])
  const configureButton = currentDetail?.isConfigurable && panel !== 'preferences' ? (
    <button type="button" className="btn-primary" data-action="configure-source" onClick={() => setPanel('preferences')}>配置当前实例</button>
  ) : null
  const result = tab === 'browse' ? browse : search
  const isBrowse = tab === 'browse'
  const isSearchingTerm = search.kind === 'loading' && search.query === queryInput.trim()
  const more = () => {
    if (result.kind !== 'ready' || !result.hasNext || result.more === 'loading') return
    if (isBrowse) void loadBrowse(result.page + 1, result)
    else if (search.kind === 'ready') void runSearch(search.query, search)
  }

  return <div className={`content-column source-screen browse-ux ${view === 'grid' ? 'library-grid' : 'library-list'}`}
    data-content-column data-view={view} data-source-page={source.id} data-source-tab={tab} data-source-order={order}
    data-source-tab-label={isBrowse ? ORDER[order] : '搜索'} data-browse-state={browse.kind} data-browse-count={count(browse)}
    data-search-state={search.kind} data-search-count={count(search)} data-search-query={search.kind === 'idle' ? '' : search.query}>
    <header className="source-toolbar">
      <button type="button" className="btn-ghost source-back" data-action="back-to-catalogue" onClick={onBack}>← 书源目录</button>
      <div className="find-source-headline"><p className="find-label">当前书源</p><h1>{source.name}</h1></div>
      <button type="button" className={`btn-ghost source-info-toggle${panel === 'info' ? ' is-active' : ''}`} data-action="toggle-source-info"
        aria-expanded={panel === 'info'} onClick={() => setPanel(panel === 'info' ? null : 'info')}>{panel === 'info' ? '收起书源信息' : '源信息与设置'}</button>
    </header>
    {panel === 'info' && <SourceInfoPanel client={client} source={source} onEditPreferences={() => setPanel('preferences')} />}
    {panel === 'preferences' && <section className="source-panel source-state-block" aria-label={`${source.name} 的扩展设置`}>
      <div className="source-panel-section"><h4>配置 {source.name}</h4>
        <SourcePreferenceEditor key={source.id} client={client} sourceId={source.id} onNotify={onNotify} />
        <div className="state-actions"><button type="button" className="btn-primary" data-action="retry-after-config" onClick={retryCurrent}>返回并重试</button>
          <button type="button" className="btn-ghost" onClick={() => setPanel(null)}>收起设置</button></div>
      </div></section>}

    <div className="find-source-tools">
      <form className="source-search" onSubmit={submitSearch} role="search" aria-label="在当前书源找书">
        <label htmlFor={`find-book-${source.id}`} className="find-label">在 {source.name} 找书</label>
        <div className="find-input-wrap"><input id={`find-book-${source.id}`} type="search" value={queryInput} ref={field}
          onChange={(e) => setQueryInput(e.target.value)} placeholder="输入书名或关键词" spellCheck={false} autoComplete="off" enterKeyHint="search"
          data-source-search-input aria-label="在源内搜索" />
          {(queryInput || search.kind !== 'idle') && <button type="button" className="find-clear" data-action="source-search-clear" onClick={clearSearch}>清空</button>}
        </div>
        <button type="submit" className="btn-primary" data-action="source-search-submit" disabled={!queryInput.trim() || isSearchingTerm}>{isSearchingTerm ? '搜索中…' : '搜索'}</button>
      </form>
      <nav className="source-tabs" aria-label="浏览方式">
        {(['popular', 'latest'] as const).map((value) => <button type="button" key={value}
          className={`source-tab${isBrowse && order === value ? ' is-active' : ''}`} data-source-tab-button={value}
          aria-pressed={isBrowse && order === value} disabled={value === 'latest' && !supportsLatest}
          title={value === 'latest' && !supportsLatest ? '此书源不提供最新列表' : undefined}
          onClick={() => showBrowse(value)}>{ORDER[value]}</button>)}
        <button type="button" className={`source-tab${!isBrowse ? ' is-active' : ''}`} data-source-tab-button="search" aria-pressed={!isBrowse}
          onClick={() => { onTabChange('search'); field.current?.focus() }}>搜索结果</button>
      </nav>
      {!supportsLatest && <span className="source-tab-note">此书源不提供最新列表</span>}
    </div>

    {result.kind === 'idle' && <div className="source-empty source-state-block" data-search-idle>
      <h3 className="source-empty-title">想找哪部作品？</h3><p className="source-empty-sub">输入书名搜索当前书源，也可以先看看热门作品。</p>
      <button type="button" className="btn-ghost" onClick={() => showBrowse('popular')}>浏览热门</button></div>}
    {result.kind === 'loading' && <div className="source-loading" role="status" aria-busy="true">
      <p className="sources-note">{isBrowse ? `正在加载${ORDER[order]}作品 · 第 ${result.page} 页…` : `正在搜索「${search.kind !== 'idle' ? search.query : ''}」…`}</p>
      <div className="skeleton-grid" aria-hidden="true">{[0, 1, 2, 3].map((i) => <div className="skeleton-card" key={i}><div className="skeleton-cover" /><div className="skeleton-line" /></div>)}</div>
    </div>}
    {result.kind === 'error' && <div className="source-error source-state-block" data-browse-error={isBrowse ? '' : undefined}
      data-search-error={isBrowse ? undefined : ''} role="alert">
      <BrowseIssue title={isBrowse ? `未能加载${ORDER[order]}作品` : '搜索暂时失败'} issue={result.issue} hint="检查网络或书源设置后重试；也可以返回目录选择其他书源。" />
      <div className="find-tools">{configureButton}<button type="button" className="btn-ghost" data-action={isBrowse ? 'retry-browse' : 'retry-search'} onClick={retryCurrent}>重试</button></div>
    </div>}
    {result.kind === 'empty' && <div className="source-empty source-state-block" data-browse-empty={isBrowse ? '' : undefined}
      data-browse-empty-page={isBrowse ? result.page : undefined} data-search-empty={isBrowse ? undefined : ''}>
      {source.id === 'local' && isBrowse ? <>
        <h3 className="source-empty-title">本地图源还是空的</h3>
        <p className="source-empty-sub">
          把漫画文件夹放进下面的目录：每个子文件夹是一部作品，章节放 ZIP/CBZ 或图片文件夹。放好后点「刷新列表」。
        </p>
        <p className="data-strip" data-local-directory>{localPath ?? '正在读取本地目录…'}</p>
        <div className="find-tools">
          <button type="button" className="btn-primary" data-action="open-local-folder"
            disabled={!localPath}
            onClick={() => { if (localPath) void openAppFolder('local') }}>打开文件夹</button>
          <button type="button" className="btn-ghost" onClick={() => void loadBrowse(1)}>刷新列表</button>
        </div>
      </> : <>
        <h3 className="source-empty-title">{isBrowse ? (result.page > 1 ? `第 ${result.page} 页没有作品` : '这个列表暂时没有作品') : `没找到「${search.kind !== 'idle' ? search.query : ''}」`}</h3>
        <p className="source-empty-sub">{isBrowse ? '试试搜书名，或返回目录换一个书源。' : '可以缩短书名、换个关键词，或看看这个书源的热门作品。'}</p>
        <div className="find-tools">{isBrowse ? <>
          {result.page > 1 && <button type="button" className="btn-primary" data-action="browse-first-page" onClick={() => void loadBrowse(1)}>回到第 1 页</button>}
          <button type="button" className="btn-ghost" onClick={() => void loadBrowse(1)}>刷新列表</button>
        </> : <><button type="button" className="btn-ghost" onClick={clearSearch}>换个关键词</button><button type="button" className="btn-ghost" onClick={() => showBrowse('popular')}>浏览热门</button></>}</div>
      </>}
    </div>}
    {result.kind === 'ready' && <>
      <div className="find-result-head"><h3>{isBrowse ? `${ORDER[order]}作品` : `「${search.kind !== 'idle' ? search.query : ''}」的搜索结果`}</h3><span>{result.items.length} 部</span></div>
      {isBrowse ? entries.map(({ wire, entry }) => <MangaCard key={entry.id} manga={entry} showLibraryState
        onOpen={() => onOpenManga(wire)} onContext={(e) => e.preventDefault()} />)
        : <div className="source-results" data-search-results>{entries.map(({ wire, entry }) => <ShelfRow key={entry.id} manga={entry} sourceResult
          onOpen={() => onOpenManga(wire)} onContext={(e) => e.preventDefault()} />)}</div>}
      <div className="source-pager" data-browse-page={isBrowse ? result.page : undefined} data-browse-has-next={isBrowse ? String(result.hasNext) : undefined}
        data-browse-items={isBrowse ? result.items.length : undefined} data-browse-truncated={isBrowse ? String(result.truncated) : undefined}
        data-search-page={!isBrowse ? result.page : undefined} data-search-has-next={!isBrowse ? String(result.hasNext) : undefined} data-search-items={!isBrowse ? result.items.length : undefined}>
        <span className="source-pager-info">第 {result.page} 页{result.truncated ? ' · 本页只显示部分作品' : ''}</span>
        {result.hasNext ? <button type="button" className="btn-ghost" data-action={isBrowse ? 'browse-load-more' : 'search-load-more'} disabled={result.more === 'loading'} onClick={more}>
          {result.more === 'loading' ? '正在加载…' : result.more === 'error' ? '重试下一页' : '加载更多作品'}</button> : <span className="source-pager-end">已经到底了</span>}
        {result.moreError && <details className="find-diagnostics" data-browse-more-error={isBrowse ? '' : undefined} data-search-more-error={isBrowse ? undefined : ''}><summary>下一页未能加载 · 查看原因</summary><p>{result.moreError.message}</p>{result.moreError.detail && <p>{result.moreError.detail}</p>}</details>}
        {isBrowse && <form className="source-jump" onSubmit={(e) => { e.preventDefault(); void loadBrowse(Number(pageInput)) }}>
          <label className="source-jump-label" htmlFor="source-page-input">前往第</label><input className="source-jump-input" id="source-page-input" type="number" min={1} max={2147483647} step={1}
            value={pageInput} onChange={(e) => setPageInput(e.target.value)} data-browse-page-input aria-label="跳转到指定页" required />
          <button type="submit" className="btn-ghost" data-action="browse-jump">跳转</button></form>}
      </div>
    </>}
  </div>
}

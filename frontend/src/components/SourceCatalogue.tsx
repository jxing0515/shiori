import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import type { EngineInfo } from '../types'
import type { EngineClient, SourceSummary, WireGlobalSearchResponse, WireManga } from '../lib/engine'
import { createEngineClient } from '../lib/engine'
import type { ErrorText, LoadState } from '../lib/state'
import { describeError } from '../lib/state'
import { BrowseIssue } from './BrowseIssue'
import { openExternal } from '../lib/shell'
import { languageLabel } from '../lib/format'
import { Icon } from './Icon'

/** Community extension listing. Shiori is not affiliated with it; users install at their own discretion. */
const EXTENSION_SITE = 'https://keiyoushi.github.io/extensions'

interface SourceCatalogueProps {
  info: EngineInfo | null
  onOpenSource: (source: SourceSummary) => void
  onManageExtensions: () => void
  /** T71: open a global-search result (detail page). */
  onOpenManga?: (manga: WireManga) => void
}

const normalizedLang = (value: string) => value.trim().toLowerCase() || 'und'

/** Raw extension package identifiers are useful for matching a name, not useful as a shelf heading. */
function groupTitle(extension: string, sources: SourceSummary[]) {
  if (!extension || /^base(?:\(\d+\))?(?:[-.].*)?$/i.test(extension) || /^(?:eu|com|org|app)\.[\w.]+$/i.test(extension)) {
    const first = sources[0]?.name.replace(/\s*\(\d+\)$/, '')
    return first || '其他书源'
  }
  return extension
}

/** Filters the installed *sources*. Searching for a book happens inside the selected source. */
export function SourceCatalogue({ info, onOpenSource, onManageExtensions, onOpenManga }: SourceCatalogueProps) {
  const client = useMemo<EngineClient | null>(() => (info ? createEngineClient(info) : null), [info])
  const [sources, setSources] = useState<LoadState<SourceSummary[]>>({ kind: 'loading' })
  // null = all sources. The actual extension language "all" means multilingual, not this wildcard.
  const [langFilter, setLangFilter] = useState<string | null>(null)
  const [nameFilter, setNameFilter] = useState('')
  const [globalQuery, setGlobalQuery] = useState('')
  const [globalState, setGlobalState] = useState<
    | { kind: 'idle' }
    | { kind: 'loading'; query: string; page: number }
    | { kind: 'ready'; data: WireGlobalSearchResponse }
    | { kind: 'error'; error: ErrorText }
  >({ kind: 'idle' })
  const sequence = useRef(0)
  const input = useRef<HTMLInputElement>(null)
  const loadSources = useCallback(async () => {
    const seq = ++sequence.current
    if (!client) {
      setSources({ kind: 'error', message: '尚未连接到本地引擎。', detail: null })
      return
    }
    setSources({ kind: 'loading' })
    try {
      const value = await client.sources()
      if (sequence.current === seq) setSources({ kind: 'ready', value })
    } catch (error) {
      if (sequence.current === seq) setSources({ kind: 'error', ...describeError(error) })
    }
  }, [client])
  useEffect(() => { void loadSources(); return () => { sequence.current++ } }, [loadSources])

  const languages = useMemo(() => {
    const counts = new Map<string, number>()
    if (sources.kind === 'ready') for (const source of sources.value) {
      const lang = normalizedLang(source.lang)
      counts.set(lang, (counts.get(lang) ?? 0) + 1)
    }
    return [...counts].sort((a, b) => b[1] - a[1] || languageLabel(a[0]).localeCompare(languageLabel(b[0]), 'zh-CN'))
  }, [sources])
  const groups = useMemo(() => {
    const byExtension = new Map<string, SourceSummary[]>()
    if (sources.kind === 'ready') for (const source of sources.value) {
      const bucket = byExtension.get(source.extension)
      if (bucket) bucket.push(source); else byExtension.set(source.extension, [source])
    }
    const needle = nameFilter.trim().toLocaleLowerCase()
    return [...byExtension].map(([extension, all]) => {
      const title = groupTitle(extension, all)
      const items = all.filter((source) => (langFilter === null || normalizedLang(source.lang) === langFilter) &&
        (!needle || `${source.name}\n${title}\n${extension}`.toLocaleLowerCase().includes(needle)))
        .sort((a, b) => a.name.localeCompare(b.name, 'zh-CN', { numeric: true }))
      return { extension, title, items }
    }).filter((group) => group.items.length).sort((a, b) => a.title.localeCompare(b.title, 'zh-CN'))
  }, [langFilter, nameFilter, sources])
  const runGlobalSearch = useCallback(async (rawQuery: string, page: number) => {
    if (!client) {
      setGlobalState({ kind: 'error', error: { message: '尚未连接到本地引擎。', detail: null } })
      return
    }
    const query = rawQuery.trim()
    if (!query) return
    setGlobalState({ kind: 'loading', query, page })
    try {
      const data = await client.globalSearch(query, page)
      setGlobalState({ kind: 'ready', data })
    } catch (error) {
      setGlobalState({ kind: 'error', error: describeError(error) })
    }
  }, [client])
  const totalCount = sources.kind === 'ready' ? sources.value.length : 0
  const visibleCount = groups.reduce((sum, group) => sum + group.items.length, 0)
  const filtering = langFilter !== null || Boolean(nameFilter.trim())
  const clear = () => { setLangFilter(null); setNameFilter(''); input.current?.focus() }
  const chip = ([code, count]: [string, number]) => (
    <button key={code} type="button" className={langFilter === code ? 'filter-chip is-active' : 'filter-chip'}
      data-filter-lang={code === 'all' ? 'multilingual' : code} aria-pressed={langFilter === code}
      onClick={() => setLangFilter(code)}>
      {languageLabel(code)} <span className="filter-chip-count">{count}</span>
    </button>
  )

  return (
    <div className="content-column catalogue browse-ux" data-content-column data-view="list"
      data-source-state={sources.kind} data-source-count={totalCount} data-source-visible={visibleCount}
      data-source-lang={langFilter === 'all' ? 'multilingual' : langFilter ?? 'all'} data-source-query={nameFilter}>
      <header className="catalogue-head find-intro">
        <div><h1>选择书源</h1><p className="catalogue-summary" data-source-summary>
          {sources.kind === 'ready' && totalCount > 0 ? `已安装 ${totalCount} 个书源，选一个浏览热门或搜索书名。`
            : sources.kind === 'loading' ? '正在读取已安装的书源…' : '已安装的扩展会在这里提供书源。'}
        </p></div>
        <div className="find-tools">
          {totalCount > 0 && <button type="button" className="btn-ghost" data-action="manage-source-extensions" onClick={onManageExtensions}>管理扩展</button>}
          <button type="button" className="btn-ghost" data-action="sources-refresh" onClick={() => void loadSources()} disabled={sources.kind === 'loading'}>刷新</button>
        </div>
      </header>

      {sources.kind === 'ready' && totalCount > 0 && <section className="global-search" aria-label="在所有书源中搜索">
        <form className="global-search-form" onSubmit={(event) => {
          event.preventDefault()
          void runGlobalSearch(globalQuery, 1)
        }}>
          <label className="global-search-label" htmlFor="global-search-input">在所有书源中搜索</label>
          <div className="global-search-row">
            <input id="global-search-input" type="search" value={globalQuery}
              onChange={(event) => setGlobalQuery(event.target.value)}
              placeholder="输入书名、作者或关键词" autoComplete="off" spellCheck={false}
              data-global-search-input aria-label="在所有书源中搜索" />
            <button type="submit" className="btn-primary" data-global-search-submit
              disabled={globalState.kind === 'loading' || !globalQuery.trim()}>
              {globalState.kind === 'loading' ? '正在搜索…' : '搜索全部书源'}
            </button>
          </div>
        </form>
        {globalState.kind !== 'idle' && <div className="global-search-results" data-global-search-state={globalState.kind}>
          {globalState.kind === 'loading' && <p className="source-note">正在向 {totalCount} 个书源并发搜索「{globalState.query}」…</p>}
          {globalState.kind === 'error' && <div className="source-error" role="alert">
            <p className="source-error-title">搜索失败：{globalState.error.message}</p>
            {globalState.error.detail && <p className="source-error-detail">{globalState.error.detail}</p>}
            <button type="button" className="btn-ghost" onClick={() => void runGlobalSearch(globalQuery, 1)}>重试</button>
          </div>}
          {globalState.kind === 'ready' && (() => {
            const data = globalState.data
            const found = data.groups.reduce((sum, group) => sum + group.mangas.length, 0)
            const hasNext = data.groups.some((group) => group.hasNextPage)
            return <>
              <div className="global-search-summary" data-global-search-summary
                data-global-search-found={found} data-global-search-failed={data.failed}>
                <strong>{found > 0 ? `找到 ${found} 部作品` : '没有匹配的作品'}</strong>
                <span> · {data.completed}/{data.sources} 个书源已回应</span>
                {data.failed > 0 && <span className="global-search-partial"> · {data.failed} 个书源失败</span>}
              </div>
              {data.groups.map((group) => <div className="global-search-group" key={group.sourceId}
                data-global-search-group={group.sourceId}>
                <p className="global-search-source">{group.sourceName}<span>{group.mangas.length} 部</span></p>
                <ul className="global-search-rows">
                  {group.mangas.map((manga) => <li key={`${group.sourceId}/${manga.url}`}>
                    <button type="button" className="global-search-row" data-global-result
                      data-global-result-url={manga.url}
                      onClick={() => onOpenManga?.(manga)}>
                      <span className="global-result-title">{manga.title || manga.url}</span>
                      <span className="global-result-meta">{manga.author || '作者未注明'}{manga.inLibrary ? ' · 在书架' : ''}</span>
                      <Icon name="chevron-right" size={16} className="global-result-go" />
                    </button>
                  </li>)}
                </ul>
              </div>)}
              {data.failed > 0 && <details className="technical-details" data-global-search-failures>
                <summary>{data.failed} 个书源没有返回结果</summary>
                <ul className="global-search-failure-list">
                  {data.failures.map((failure) => <li key={failure.sourceId}>
                    <strong>{failure.sourceName}</strong>：{failure.message}
                  </li>)}
                </ul>
              </details>}
              <div className="global-search-pager">
                {data.page > 1 && <button type="button" className="btn-ghost" data-global-search-prev
                  onClick={() => void runGlobalSearch(data.query, data.page - 1)}>上一页</button>}
                <span>第 {data.page} 页</span>
                {hasNext && <button type="button" className="btn-ghost" data-global-search-next
                  onClick={() => void runGlobalSearch(data.query, data.page + 1)}>下一页</button>}
              </div>
            </>
          })()}
        </div>}
      </section>}
      {sources.kind === 'loading' && <div className="catalogue-loading" role="status" aria-busy="true">
        <p className="skeleton-note">正在加载书源…</p>
        <div className="skeleton-list" aria-hidden="true">{[0, 1, 2].map((i) => <div className="skeleton-card" key={i}><div className="skeleton-line" /></div>)}</div>
      </div>}
      {sources.kind === 'error' && <div className="source-error" data-sources-error role="alert">
        <BrowseIssue title="暂时无法读取书源" issue={sources} hint="检查本地引擎连接后，可以重新加载书源列表。" />
        <button type="button" className="btn-ghost" data-action="retry-sources" onClick={() => void loadSources()}>重试</button>
      </div>}
      {sources.kind === 'ready' && !totalCount && <div className="source-empty" data-source-empty="engine">
        <h3 className="source-empty-title">还没有可选的书源</h3>
        <p className="source-empty-sub">
          Shiori 不提供漫画内容，也不附带第三方扩展。安装一个扩展后，它提供的书源会出现在这里。
        </p>
        <div className="find-tools">
          <button type="button" className="btn-primary" data-action="manage-source-extensions" onClick={onManageExtensions}>安装扩展</button>
          <button type="button" className="btn-ghost" data-action="get-extensions" onClick={() => openExternal(EXTENSION_SITE)}>去扩展网站看看</button>
          <button type="button" className="btn-ghost" onClick={() => void loadSources()}>重新加载</button>
        </div>
        <p className="source-empty-hint">
          已下载的扩展文件（.apk / .jar）可直接选择安装；扩展由第三方维护，请自行判断来源是否可信。
        </p>
      </div>}
      {sources.kind === 'ready' && totalCount > 0 && <div className="find-directory">
        <aside className="catalogue-filters" aria-label="筛选已安装的书源">
          <label className="filter-search" htmlFor="find-source-name"><span className="filter-search-label">查找书源</span></label>
          <div className="find-input-wrap">
            <input id="find-source-name" type="search" ref={input} value={nameFilter} onChange={(e) => setNameFilter(e.target.value)}
              placeholder="书源或扩展名称" autoComplete="off" spellCheck={false} data-source-name-filter aria-label="按名称筛选源" />
            {nameFilter && <button type="button" className="find-clear" onClick={() => { setNameFilter(''); input.current?.focus() }} aria-label="清空名称筛选">清除</button>}
          </div>
          <p className="find-label">内容语言</p>
          <div className="filter-chips" role="group" aria-label="内容语言" data-source-lang-chips>
            <button type="button" className={langFilter === null ? 'filter-chip is-active' : 'filter-chip'}
              data-filter-lang="all" aria-pressed={langFilter === null} onClick={() => setLangFilter(null)}>
              全部 <span className="filter-chip-count">{totalCount}</span>
            </button>
            {languages.slice(0, 4).map(chip)}
            {languages.length > 4 && <details className="find-extra-languages">
              <summary>{languages.slice(4).some(([key]) => key === langFilter) ? `更多语言 · ${languageLabel(langFilter!)}` : '更多语言'}</summary>
              <div className="filter-chips">{languages.slice(4).map(chip)}</div>
            </details>}
          </div>
        </aside>
        <div className="find-directory-results">
          <div className="find-result-head"><h3>可用书源</h3><span className="filter-count" data-source-filter-count aria-live="polite">{filtering ? `${visibleCount} / ${totalCount}` : `${totalCount} 个`}</span></div>
          {!visibleCount && <div className="source-empty" data-source-empty="filter">
            <p className="source-empty-title">没有符合条件的书源</p>
            <p className="source-empty-sub">换个书源名，或清除语言和名称筛选后查看全部书源。查作品名请先进入书源。</p>
            <button type="button" className="btn-ghost" onClick={clear}>清空筛选</button>
          </div>}
          {groups.map((group) => <section className="source-group" key={group.extension} data-source-group={group.extension || '未知扩展'}>
            <h4 className="source-group-title">{group.title}<span>{group.items.length}</span></h4>
            <div className="source-rows">{group.items.map((source) => <button type="button" key={source.id} className="source-row"
              data-source-id={source.id} data-source-name={source.name} data-source-lang={source.lang}
              onClick={() => onOpenSource(source)}>
              <span className="find-source-letter" aria-hidden="true">
                <Icon name={source.id === 'local' || source.name.includes('本地') ? 'folder' : 'globe'} size={18} />
              </span>
              <span className="find-source-copy"><span className="source-row-name">{source.name}</span>
                <span className="source-row-meta"><span className="source-row-lang">{languageLabel(normalizedLang(source.lang))}</span>
                  <span>{source.supportsLatest ? '热门 · 最新' : '热门'}</span></span></span>
              <Icon name="chevron-right" size={16} className="source-row-go" />
            </button>)}</div>
          </section>)}
        </div>
      </div>}
    </div>
  )
}

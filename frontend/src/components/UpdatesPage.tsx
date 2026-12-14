import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import type { EngineInfo } from '../types'
import { createEngineClient } from '../lib/engine'
import type {
  EngineClient,
  WireUpdateCheck,
  WireUpdateEntry,
  WireUpdateFailure,
  WireUpdatesPage,
} from '../lib/engine'
import { describeError } from '../lib/state'
import type { ErrorText } from '../lib/state'
import { formatDateTime, formatDuration, formatRelative } from '../lib/format'
import { PageEmpty, PageError, PageLoading, TechnicalDetails } from './PageStates'
import { Icon } from './Icon'

interface UpdatesPageProps {
  info: EngineInfo | null
  onNotify: (text: string) => void
  onOpenManga: (sourceId: string, url: string, title: string) => void
}

type ListState =
  | { kind: 'loading' }
  | { kind: 'ready'; page: WireUpdatesPage; entries: WireUpdateEntry[]; loadedAt: number }
  | { kind: 'error'; error: ErrorText }

/** 一次写操作之后的回读事实：DELETE 只当「发生了什么」，GET 才是「现在是什么」。 */
interface Readback {
  action: string
  endpoint: string
  returned: string
  total: number
  at: number
}

type FailureState =
  | { kind: 'loading' }
  | { kind: 'ready'; errors: WireUpdateFailure[]; total: number; readback: Readback | null }
  | { kind: 'error'; error: ErrorText }

type SourcesState =
  | { kind: 'loading' }
  | { kind: 'ready'; names: Record<string, string> }
  | { kind: 'error'; error: ErrorText }

interface HistoryFacts {
  chapterName: string
  pageIndex: number
  read: boolean
}

type HistoryState =
  | { kind: 'loading' }
  | { kind: 'ready'; byMangaId: Record<number, HistoryFacts> }
  | { kind: 'error'; error: ErrorText }

/** `GET /api/manga` 的章节名回填：更新列表的 DTO 只带章节数/时间，不带章节名。 */
interface ChapterFacts {
  latestName: string | null
  latestNumber: number | null
  latestAt: number
  currentName: string | null
  totalChapters: number
}

type EnrichState =
  | { kind: 'loading' }
  | { kind: 'ready'; facts: ChapterFacts }
  | { kind: 'error'; error: ErrorText }

interface CheckState {
  phase: 'idle' | 'running' | 'done' | 'error'
  startedAt: number | null
  elapsedMs: number
  liveFailures: number | null
  livePollError: string | null
  result: WireUpdateCheck | null
  error: ErrorText | null
  finishedAt: number | null
}

const PAGE_SIZE = 50
const FAILURE_PAGE_SIZE = 50
const HISTORY_JOIN_PAGE_SIZE = 200
const ENRICH_CONCURRENCY = 4
const CHECK_POLL_MS = 700

const NO_ENGINE: ErrorText = { message: '引擎未就绪：没有 port/token 握手信息。', detail: null }

const IDLE_CHECK: CheckState = {
  phase: 'idle',
  startedAt: null,
  elapsedMs: 0,
  liveFailures: null,
  livePollError: null,
  result: null,
  error: null,
  finishedAt: null,
}

function entryKey(entry: WireUpdateEntry): string {
  return `${entry.sourceId}/${entry.mangaUrl}`
}

function clockOf(timestamp: number | null): string {
  if (!timestamp) return '—'
  const date = new Date(timestamp)
  if (Number.isNaN(date.getTime())) return '—'
  const pad = (value: number) => String(value).padStart(2, '0')
  return `${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`
}

/**
 * 从章节列表里挑「最新一话」。
 *
 * 优先按章节序号（漫画读者说的「最新话」就是序号最大的那话），序号缺失时退回上传时间，
 * 两者都没有时退回源给的顺序里的最后一个。**不按上传时间优先**：夹具源的 dateUpload
 * 与话数相反（第 1 话的时间最新），按时间挑会把「第 1 话」标成最新，人眼一看就是错的。
 */
function pickLatestChapter(detail: {
  chapters: { name: string; chapterNumber: number | null; uploadedAt: number }[]
}): { name: string | null; number: number | null; at: number } {
  const withNumber = detail.chapters.filter((chapter) => chapter.chapterNumber !== null)
  if (withNumber.length > 0) {
    const chosen = withNumber.reduce((best, item) =>
      (item.chapterNumber ?? 0) > (best.chapterNumber ?? 0) ? item : best,
    )
    return { name: chosen.name, number: chosen.chapterNumber, at: chosen.uploadedAt }
  }
  const withDate = detail.chapters.filter((chapter) => chapter.uploadedAt > 0)
  if (withDate.length > 0) {
    const chosen = withDate.reduce((best, item) => (item.uploadedAt > best.uploadedAt ? item : best))
    return { name: chosen.name, number: null, at: chosen.uploadedAt }
  }
  const last = detail.chapters[detail.chapters.length - 1]
  return { name: last ? last.name : null, number: null, at: 0 }
}

async function readChapterFacts(
  client: EngineClient,
  entry: WireUpdateEntry,
): Promise<ChapterFacts> {
  const detail = await client.mangaDetails(entry.sourceId, entry.mangaUrl)
  const latest = pickLatestChapter(detail)
  return {
    latestName: latest.name,
    latestNumber: latest.number,
    latestAt: latest.at,
    currentName: detail.progress.lastReadChapterName,
    totalChapters: detail.progress.totalChapters || detail.chapters.length,
  }
}

/**
 * 更新页（T59）：`GET /api/updates` 的列表 + 手动检查 + 失败列表。
 *
 * 三个接口各自独立成状态：检查结果不会因为失败列表读不到而消失，失败列表读不到也不会
 * 把已取到的更新行清空。写操作（删/清空失败记录）之后一律再用 GET 回读，页面显示的是
 * 回读事实而不是 DELETE 的应答。
 *
 * 「来源」「当前章节」「最新章节」都不在 `/api/updates` 的 DTO 里（T57 §3.2），所以：
 *  - 来源名 = `GET /api/sources` 的 id→name 映射；
 *  - 当前章节 = `GET /api/history` 的最近阅读章节（数据库直读），详情回填只作补位；
 *  - 最新章节 = `GET /api/manga`（每行一次，4 并发，行内显示读取中/失败）。
 */
export function UpdatesPage({ info, onNotify, onOpenManga }: UpdatesPageProps) {
  const client = useMemo(() => (info ? createEngineClient(info) : null), [info])
  const [list, setList] = useState<ListState>({ kind: 'loading' })
  const [failures, setFailures] = useState<FailureState>({ kind: 'loading' })
  const [sources, setSources] = useState<SourcesState>({ kind: 'loading' })
  const [historyFacts, setHistoryFacts] = useState<HistoryState>({ kind: 'loading' })
  const [enrich, setEnrich] = useState<Record<string, EnrichState>>({})
  const [check, setCheck] = useState<CheckState>(IDLE_CHECK)
  const [clearing, setClearing] = useState(false)
  const [busyErrorId, setBusyErrorId] = useState<number | null>(null)
  const [refreshing, setRefreshing] = useState(false)
  /** 整表重读后 +1：章节名回填的 effect 靠它重启（键相同也要重新问一次）。 */
  const [enrichRound, setEnrichRound] = useState(0)

  const listRef = useRef<ListState>(list)
  const enrichRef = useRef<Record<string, EnrichState>>({})
  const checkingRef = useRef(false)
  /** 每次「整表重读」+1；在途的章节名请求如果跨了代，结果直接丢掉（避免旧章节名覆盖新列表）。 */
  const enrichGeneration = useRef(0)

  useEffect(() => {
    listRef.current = list
  }, [list])

  const putEnrich = useCallback((key: string, value: EnrichState) => {
    enrichRef.current = { ...enrichRef.current, [key]: value }
    setEnrich(enrichRef.current)
  }, [])

  const loadList = useCallback(
    async (page: number, append: boolean): Promise<number | null> => {
      if (!client) {
        setList({ kind: 'error', error: NO_ENGINE })
        return null
      }
      if (!append) setList({ kind: 'loading' })
      try {
        const value = await client.updates(page, PAGE_SIZE)
        const loadedAt = Date.now()
        if (!append) {
          // 整表重读：旧行的章节名可能已经过时（检查更新会新增章节），清掉让它们重新问一次。
          enrichGeneration.current += 1
          enrichRef.current = {}
          setEnrich({})
          setEnrichRound((round) => round + 1)
        }
        setList((previous) => {
          const base = append && previous.kind === 'ready' ? previous.entries : []
          return { kind: 'ready', page: value, entries: [...base, ...value.entries], loadedAt }
        })
        return loadedAt
      } catch (error) {
        setList({ kind: 'error', error: describeError(error) })
        return null
      }
    },
    // NO_ENGINE 是常量对象，不进依赖
    [client],
  )

  const loadFailures = useCallback(
    async (readback: Readback | null = null) => {
      if (!client) {
        setFailures({ kind: 'error', error: NO_ENGINE })
        return
      }
      try {
        const value = await client.updateErrors(1, FAILURE_PAGE_SIZE)
        setFailures({ kind: 'ready', errors: value.errors, total: value.total, readback })
      } catch (error) {
        setFailures({ kind: 'error', error: describeError(error) })
      }
    },
    [client],
  )

  const loadSources = useCallback(async () => {
    if (!client) {
      setSources({ kind: 'error', error: NO_ENGINE })
      return
    }
    setSources({ kind: 'loading' })
    try {
      const value = await client.sources()
      const names: Record<string, string> = {}
      for (const source of value) names[source.id] = source.name
      setSources({ kind: 'ready', names })
    } catch (error) {
      setSources({ kind: 'error', error: describeError(error) })
    }
  }, [client])

  const loadHistoryFacts = useCallback(async () => {
    if (!client) {
      setHistoryFacts({ kind: 'error', error: NO_ENGINE })
      return
    }
    setHistoryFacts({ kind: 'loading' })
    try {
      const value = await client.history(1, HISTORY_JOIN_PAGE_SIZE)
      const byMangaId: Record<number, HistoryFacts> = {}
      for (const entry of value.entries) {
        byMangaId[entry.mangaId] = {
          chapterName: entry.chapterName,
          pageIndex: entry.lastPageRead,
          read: entry.read,
        }
      }
      setHistoryFacts({ kind: 'ready', byMangaId })
    } catch (error) {
      setHistoryFacts({ kind: 'error', error: describeError(error) })
    }
  }, [client])

  useEffect(() => {
    void loadList(1, false)
    void loadFailures()
    void loadSources()
    void loadHistoryFacts()
  }, [loadFailures, loadHistoryFacts, loadList, loadSources])

  const retryAllEnrich = useCallback(async () => {
    if (!client || listRef.current.kind !== 'ready') return
    const generation = enrichGeneration.current
    const failed = listRef.current.entries.filter(
      (entry) => enrichRef.current[entryKey(entry)]?.kind === 'error',
    )
    for (const entry of failed) {
      const key = entryKey(entry)
      putEnrich(key, { kind: 'loading' })
      try {
        const facts = await readChapterFacts(client, entry)
        if (enrichGeneration.current !== generation) return
        putEnrich(key, { kind: 'ready', facts })
      } catch (error) {
        if (enrichGeneration.current !== generation) return
        putEnrich(key, { kind: 'error', error: describeError(error) })
      }
    }
  }, [client, putEnrich])

  // 章节名回填：只对「还没有结果」的行发请求，4 条并发；列表换页时重新起一批。
  const keysSignature = list.kind === 'ready' ? list.entries.map(entryKey).join('|') : ''
  useEffect(() => {
    if (!client || !keysSignature) return
    const current = listRef.current
    if (current.kind !== 'ready') return
    const pending = current.entries.filter((entry) => !enrichRef.current[entryKey(entry)])
    if (pending.length === 0) return

    let cancelled = false
    let cursor = 0
    const generation = enrichGeneration.current
    const worker = async () => {
      while (!cancelled) {
        const entry = pending[cursor]
        cursor += 1
        if (!entry) return
        const key = entryKey(entry)
        putEnrich(key, { kind: 'loading' })
        try {
          const facts = await readChapterFacts(client, entry)
          if (cancelled || enrichGeneration.current !== generation) return
          putEnrich(key, { kind: 'ready', facts })
        } catch (error) {
          if (cancelled || enrichGeneration.current !== generation) return
          putEnrich(key, { kind: 'error', error: describeError(error) })
        }
      }
    }
    const workerCount = Math.min(ENRICH_CONCURRENCY, pending.length)
    void Promise.all(Array.from({ length: workerCount }, worker))
    return () => {
      cancelled = true
    }
  }, [client, keysSignature, enrichRound, putEnrich])

  // 检查进行中：100ms 刷新一次耗时（真实 wall clock，不是估算）。
  useEffect(() => {
    if (check.phase !== 'running') return
    const timer = window.setInterval(() => {
      setCheck((previous) =>
        previous.phase === 'running' && previous.startedAt
          ? { ...previous, elapsedMs: Date.now() - previous.startedAt }
          : previous,
      )
    }, 100)
    return () => window.clearInterval(timer)
  }, [check.phase])

  // 检查进行中：轮询失败列表条数，作为「引擎正在写」的真实实时信号。
  useEffect(() => {
    if (check.phase !== 'running' || !client) return
    let cancelled = false
    const poll = async () => {
      try {
        const value = await client.updateErrors(1, 1)
        if (cancelled) return
        setCheck((previous) =>
          previous.phase === 'running' ? { ...previous, liveFailures: value.total, livePollError: null } : previous,
        )
      } catch (error) {
        if (cancelled) return
        setCheck((previous) =>
          previous.phase === 'running'
            ? { ...previous, livePollError: describeError(error).message }
            : previous,
        )
      }
    }
    void poll()
    const timer = window.setInterval(() => void poll(), CHECK_POLL_MS)
    return () => {
      cancelled = true
      window.clearInterval(timer)
    }
  }, [check.phase, client])

  const runCheck = useCallback(async () => {
    if (!client || checkingRef.current) return
    checkingRef.current = true
    const startedAt = Date.now()
    setCheck({
      phase: 'running',
      startedAt,
      elapsedMs: 0,
      liveFailures: null,
      livePollError: null,
      result: null,
      error: null,
      finishedAt: null,
    })
    try {
      const result = await client.checkUpdates()
      const finishedAt = Date.now()
      setCheck((previous) => ({
        ...previous,
        phase: 'done',
        elapsedMs: previous.startedAt ? finishedAt - previous.startedAt : previous.elapsedMs,
        result,
        finishedAt,
      }))
      onNotify(
        result.failed > 0
          ? `检查完成：${result.mangaChecked} 部，新增 ${result.newChapters} 话，${result.failed} 部失败`
          : `检查完成：${result.mangaChecked} 部，新增 ${result.newChapters} 话，无失败`,
      )
      await Promise.all([loadList(1, false), loadFailures()])
    } catch (error) {
      const described = describeError(error)
      setCheck((previous) => ({
        ...previous,
        phase: 'error',
        elapsedMs: previous.startedAt ? Date.now() - previous.startedAt : previous.elapsedMs,
        error: described,
        finishedAt: Date.now(),
      }))
      onNotify('更新检查未完成，请查看错误详情或重新检查。')
    } finally {
      checkingRef.current = false
    }
  }, [client, loadFailures, loadList, onNotify])

  const refreshList = useCallback(async () => {
    if (!client || refreshing) return
    setRefreshing(true)
    await Promise.all([loadList(1, false), loadFailures(), loadHistoryFacts()])
    setRefreshing(false)
  }, [client, loadFailures, loadHistoryFacts, loadList, refreshing])

  const dismissFailure = useCallback(
    async (failure: WireUpdateFailure) => {
      if (!client || busyErrorId !== null) return
      setBusyErrorId(failure.errorId)
      let removed
      try {
        removed = await client.deleteUpdateError(failure.errorId)
      } catch (error) {
        const described = describeError(error)
        setBusyErrorId(null)
        onNotify(`删除失败记录 #${failure.errorId} 失败：${described.message}`)
        return
      }
      try {
        const readback = await client.updateErrors(1, FAILURE_PAGE_SIZE)
        setFailures({
          kind: 'ready',
          errors: readback.errors,
          total: readback.total,
          readback: {
            action: `删除失败记录 #${failure.errorId}`,
            endpoint: 'GET /api/updates/errors',
            returned: `DELETE remaining=${removed.remaining}`,
            total: readback.total,
            at: Date.now(),
          },
        })
        onNotify(
          `已移除「${failure.mangaTitle}」的失败记录，还剩 ${readback.total} 条`,
        )
      } catch (error) {
        const described = describeError(error)
        setFailures({ kind: 'error', error: described })
        onNotify(`删除后回读失败：${described.message}`)
      } finally {
        setBusyErrorId(null)
      }
    },
    [busyErrorId, client, onNotify],
  )

  const clearFailures = useCallback(async () => {
    if (!client) return
    let cleared
    try {
      cleared = await client.clearUpdateErrors()
    } catch (error) {
      setClearing(false)
      onNotify(`清空失败列表失败：${describeError(error).message}`)
      return
    }
    try {
      const readback = await client.updateErrors(1, FAILURE_PAGE_SIZE)
      setFailures({
        kind: 'ready',
        errors: readback.errors,
        total: readback.total,
        readback: {
          action: '清空失败列表',
          endpoint: 'GET /api/updates/errors',
          returned: `DELETE removed=${cleared.removed}`,
          total: readback.total,
          at: Date.now(),
        },
      })
      onNotify(`已移除 ${cleared.removed} 条失败记录，还剩 ${readback.total} 条`)
    } catch (error) {
      const described = describeError(error)
      setFailures({ kind: 'error', error: described })
      onNotify(`清空后回读失败：${described.message}`)
    } finally {
      setClearing(false)
    }
  }, [client, onNotify])

  const sourceLabel = useCallback(
    (sourceId: string): string => {
      if (sources.kind === 'ready') return sources.names[sourceId] ?? '来源未识别'
      if (sources.kind === 'error') return '来源暂不可用'
      return '正在读取来源…'
    },
    [sources],
  )

  const items = list.kind === 'ready' ? list.entries : []
  const page = list.kind === 'ready' ? list.page : null
  const failedEnrich = items.filter((entry) => enrich[entryKey(entry)]?.kind === 'error').length
  const running = check.phase === 'running'

  const checkPhaseLabel =
    check.phase === 'running'
      ? '正在检查书架'
      : check.phase === 'done'
        ? '已完成'
        : check.phase === 'error'
          ? '失败'
          : '本次尚未检查'

  return (
    <div
      className="content-column more-column utility-page"
      data-content-column
      data-view="list"
      data-updates-page
      data-updates-state={list.kind}
      data-updates-count={items.length}
      data-updates-total={page ? page.total : ''}
      data-updates-loaded-at={list.kind === 'ready' ? new Date(list.loadedAt).toISOString() : ''}
      data-updates-sources-state={sources.kind}
      data-updates-history-state={historyFacts.kind}
      data-update-check-phase={check.phase}
      data-update-check-elapsed={running ? Math.round(check.elapsedMs) : ''}
      data-update-check-live-failures={check.liveFailures === null ? '' : check.liveFailures}
      data-update-check-finished-at={check.finishedAt ? new Date(check.finishedAt).toISOString() : ''}
      data-update-errors-state={failures.kind}
      data-update-errors-total={failures.kind === 'ready' ? failures.total : ''}
      data-update-errors-readback={
        failures.kind === 'ready' && failures.readback
          ? `${failures.readback.action} ${failures.readback.returned} → ${failures.readback.endpoint} total=${failures.readback.total}`
          : ''
      }
    >
      <header className="page-head">
        <p className="page-eyebrow">UPDATES · 书架更新</p>
        <h2 className="page-head-title">更新</h2>
        <p className="page-head-sub">
          检查书架上的作品有没有新章节。选择作品可查看章节目录。
        </p>
        <div className="page-head-actions">
          <button
            type="button"
            className="btn-primary"
            data-update-check
            disabled={running || !client}
            onClick={() => void runCheck()}
          >
            {running ? '正在检查…' : check.phase === 'error' ? '重新检查' : '检查更新'}
          </button>
          <button
            type="button"
            className="btn-ghost"
            data-update-refresh
            disabled={refreshing}
            onClick={() => void refreshList()}
          >
            {refreshing ? '刷新中…' : '刷新列表'}
          </button>
          {failedEnrich > 0 ? (
            <button type="button" className="btn-ghost" data-update-enrich-retry onClick={() => void retryAllEnrich()}>
              重试 {failedEnrich} 部作品的章节
            </button>
          ) : null}
        </div>
      </header>

      <section
        className={`check-panel check-panel-${check.phase}`}
        data-update-check-panel
        data-update-check-panel-phase={check.phase}
      >
        <div className="check-head">
          <span className="check-dot" aria-hidden="true" />
          <strong data-update-check-phase-label>{checkPhaseLabel}</strong>
        </div>
        <p className="check-meta" data-update-check-meta>
          {running ? `已用 ${formatDuration(check.elapsedMs)}` : list.kind === 'ready' ? `列表刷新于 ${clockOf(list.loadedAt)}` : '检查完成后，这里会显示结果。'}
          {running && check.liveFailures !== null ? ` · 现有 ${check.liveFailures} 条失败记录` : ''}
        </p>
        {check.livePollError && <TechnicalDetails label="失败记录暂时无法刷新"><p>{check.livePollError}</p></TechnicalDetails>}
        {check.result ? (
          <p className="check-result" data-update-check-result>
            {check.result.mangaChecked} 部 · 新增 {check.result.newChapters} 话 · 更新{' '}
            {check.result.updatedChapters} 话 ·{check.result.failed > 0 ? ` ${check.result.failed} 部失败` : ' 无失败'} ·
            跳过 {check.result.skipped} 部 · 用时 {formatDuration(check.result.durationMillis)}
          </p>
        ) : null}
        {check.error ? (
          <div className="check-error" data-update-check-error>
            <p role="alert">检查未完成，可以重新检查。</p>
            <TechnicalDetails label="查看错误详情"><p>{check.error.message}</p>{check.error.detail && <pre>{check.error.detail}</pre>}</TechnicalDetails>
          </div>
        ) : null}
      </section>

      {list.kind === 'loading' && <PageLoading label="正在读取书架更新" endpoint="GET /api/updates" />}

      {list.kind === 'error' && (
        <PageError
          title="更新列表读取失败"
          error={list.error}
          onRetry={() => void loadList(1, false)}
          hint="没能读取书架更新，请重试。"
        />
      )}

      {list.kind === 'ready' && items.length === 0 && (
        <PageEmpty icon="updates" title="没有更新">
          <p>
            书架中有作品后，点「检查更新」获取最新章节。
          </p>
        </PageEmpty>
      )}

      {items.length > 0 && (
        <>
          <p className="data-strip">
            共 <strong>{page ? page.total : items.length}</strong> 部
            {page?.hasNextPage || page?.truncated ? ` · 已显示 ${items.length} 部` : ''}
            {' · '}列表刷新于 <strong>{list.kind === 'ready' ? clockOf(list.loadedAt) : '—'}</strong>
            {sources.kind === 'error' || historyFacts.kind === 'error' ? ' · 部分信息暂不可用' : ''}
          </p>
          {(sources.kind === 'error' || historyFacts.kind === 'error') && <TechnicalDetails label="查看缺少的信息">
            {sources.kind === 'error' && <p>来源：{sources.error.message} {sources.error.detail}</p>}
            {historyFacts.kind === 'error' && <p>阅读历史：{historyFacts.error.message} {historyFacts.error.detail}</p>}
          </TechnicalDetails>}
          <div className="data-rows">
            {items.map((entry) => {
              const key = entryKey(entry)
              const facts = enrich[key]
              const history =
                historyFacts.kind === 'ready' ? historyFacts.byMangaId[entry.mangaId] : undefined

              const currentName =
                history?.chapterName ||
                (facts?.kind === 'ready' ? facts.facts.currentName : null)
              let currentText: string
              if (history) currentText = history.chapterName || '章节名未知'
              else if (facts?.kind === 'ready')
                currentText = facts.facts.currentName ? facts.facts.currentName : '尚未开始阅读'
              else if (facts?.kind === 'loading') currentText = '读取中…'
              else if (facts?.kind === 'error') currentText = '未知（详情读取失败）'
              else currentText = '读取中…'

              let latestText: string
              if (facts?.kind === 'ready') latestText = facts.facts.latestName ?? '章节名未知'
              else if (facts?.kind === 'loading') latestText = '读取中…'
              else if (facts?.kind === 'error') latestText = '读取失败'
              else latestText = '读取中…'

              const sourceName = sourceLabel(entry.sourceId)

              return (
                <button
                  type="button"
                  className="data-row update-row"
                  key={key}
                  data-update-row
                  data-source-id={entry.sourceId}
                  data-manga-url={entry.mangaUrl}
                  data-source-name={sourceName}
                  data-current-chapter={currentName ?? ''}
                  data-current-chapter-text={currentText}
                  data-latest-chapter={facts?.kind === 'ready' ? (facts.facts.latestName ?? '') : ''}
                  data-latest-chapter-text={latestText}
                  data-enrich-state={facts ? facts.kind : 'idle'}
                  data-unread={entry.unreadCount}
                  onClick={() => onOpenManga(entry.sourceId, entry.mangaUrl, entry.title)}
                >
                  <span className="data-thumb" aria-hidden="true">
                    <span className="data-thumb-glyph">{entry.title.slice(0, 1)}</span>
                    {client && entry.coverPath && (
                      <img loading="lazy" decoding="async" alt="" src={client.imageUrl(entry.coverPath) ?? undefined}
                        onLoad={(event) => { event.currentTarget.hidden = false }}
                        onError={(event) => { event.currentTarget.hidden = true }} />
                    )}
                  </span>
                  <span className="data-main">
                    <span className="data-title">{entry.title}</span>
                    <span className="data-sub">
                      {sourceName} · 共 {entry.chapterCount} 话 · 最新上传 {formatDateTime(entry.latestUpload)} ·
                      上次阅读 {formatRelative(entry.lastReadAt)}
                    </span>
                  </span>
                  <span className="update-chapters">
                    <span className="update-chapter">
                      <span className="update-chapter-label">当前</span>
                      <span
                        className={history ? 'update-chapter-value is-current' : 'update-chapter-value'}
                        title={
                          history
                            ? `第 ${history.pageIndex + 1} 页${history.read ? ' · 已读完' : ''}`
                            : undefined
                        }
                      >
                        {currentText}
                      </span>
                    </span>
                    <span className="update-chapter">
                      <span className="update-chapter-label">最新</span>
                      <span
                        className="update-chapter-value"
                        title={
                          facts?.kind === 'error'
                            ? `${facts.error.message}${facts.error.detail ? ` · ${facts.error.detail}` : ''}`
                            : undefined
                        }
                      >
                        {latestText}
                      </span>
                    </span>
                  </span>
                  <span className="data-tail">
                    <span className={entry.unreadCount > 0 ? 'count-chip is-hot' : 'count-chip'}>
                      未读 {entry.unreadCount}
                    </span>
                    <Icon name="chevron-right" size={15} className="data-go" />
                  </span>
                </button>
              )
            })}
          </div>
          {page?.hasNextPage ? (
            <div className="page-more">
              <button
                type="button"
                className="btn-ghost"
                data-update-more
                onClick={() => void loadList((page?.page ?? 1) + 1, true)}
              >
                加载更多作品
              </button>
            </div>
          ) : null}
        </>
      )}

      <section
        className="data-section"
        data-update-errors
        data-update-errors-state={failures.kind}
        data-update-errors-total={failures.kind === 'ready' ? failures.total : ''}
        data-update-errors-readback={
          failures.kind === 'ready' && failures.readback
            ? `${failures.readback.action} ${failures.readback.returned} → ${failures.readback.endpoint} total=${failures.readback.total}`
            : ''
        }
        data-update-errors-count={failures.kind === 'ready' ? failures.errors.length : ''}
      >
        <div className="data-section-head">
          <h3>更新失败</h3>
          <p>
            检查失败的作品会列在下面。删除记录不会移除书架里的作品，也不会重新检查。
          </p>
        </div>

        {failures.kind === 'loading' && <p className="data-section-note">正在读取失败列表…</p>}

        {failures.kind === 'error' && (
          <div data-update-errors-error>
            <PageError title="失败记录暂时无法读取" error={failures.error} onRetry={() => void loadFailures()} />
          </div>
        )}

        {failures.kind === 'ready' && failures.errors.length === 0 && (
          <p className="data-section-note" data-update-errors-empty>
            目前没有失败记录。
          </p>
        )}

        {failures.kind === 'ready' && failures.errors.length > 0 && (
          <>
            <p className="data-strip">
              共 <strong>{failures.total}</strong> 条失败记录{failures.total > failures.errors.length ? ` · 已显示 ${failures.errors.length} 条` : ''}
            </p>
            <div className="failure-rows">
              {failures.errors.map((failure) => (
                <div className="failure-row" key={failure.errorId} data-update-error-row data-error-id={failure.errorId}>
                  <div className="failure-main">
                    <p className="failure-title">
                      {failure.mangaTitle}
                      <span className="count-chip">{failure.sourceName}</span>
                    </p>
                    <p className="failure-sub">{formatDateTime(failure.lastUpdate)}</p>
                    <TechnicalDetails label="查看失败原因">
                      <p data-error-message>{failure.message}</p><p data-error-reason>{failure.reason}</p>
                      {failure.detail && <pre className="failure-detail">{failure.detail}</pre>}
                    </TechnicalDetails>
                  </div>
                  <button
                    type="button"
                    className="btn-ghost"
                    data-update-error-dismiss={failure.errorId}
                    aria-label={`移除「${failure.mangaTitle}」的失败记录`}
                    disabled={busyErrorId !== null}
                    onClick={() => void dismissFailure(failure)}
                  >
                    {busyErrorId === failure.errorId ? '删除中…' : '删除'}
                  </button>
                </div>
              ))}
            </div>
            <div className="page-more">
              {clearing ? (
                <span className="confirm-inline" data-update-errors-confirm>
                  清空全部 {failures.total} 条失败记录？此操作无法撤销，不影响书架作品。
                  <button type="button" className="btn-primary" onClick={() => void clearFailures()}>
                    确认清空
                  </button>
                  <button type="button" className="btn-ghost" onClick={() => setClearing(false)}>
                    取消
                  </button>
                </span>
              ) : (
                <button
                  type="button"
                  className="btn-ghost"
                  data-update-errors-clear
                  onClick={() => setClearing(true)}
                >
                  清空失败列表
                </button>
              )}
            </div>
          </>
        )}

        {failures.kind === 'ready' && failures.readback ? (
          <TechnicalDetails label="查看操作记录">
            <p className="readback-strip" data-update-errors-readback-line>
            {failures.readback.action}：{failures.readback.returned} → 回读{' '}
            <code>{failures.readback.endpoint}</code> total=<strong>{failures.readback.total}</strong>
            {' · '}
            {clockOf(failures.readback.at)}
            </p>
          </TechnicalDetails>
        ) : null}
      </section>
    </div>
  )
}

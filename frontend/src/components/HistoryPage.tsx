import { useCallback, useEffect, useMemo, useState } from 'react'
import type { EngineInfo } from '../types'
import { createEngineClient } from '../lib/engine'
import type { WireHistoryEntry, WireHistoryPage } from '../lib/engine'
import { describeError } from '../lib/state'
import type { ErrorText } from '../lib/state'
import { dayLabel, formatDateTime, formatRelative } from '../lib/format'
import { PageEmpty, PageError, PageLoading, TechnicalDetails } from './PageStates'
import { Icon } from './Icon'

interface HistoryPageProps {
  info: EngineInfo | null
  onNotify: (text: string) => void
  onOpenManga: (sourceId: string, url: string, title: string) => void
}

/** 写操作之后的回读事实（DELETE 只当「发出过」，GET 才是「现在是什么」）。 */
interface Readback {
  action: string
  endpoint: string
  returned: string
  total: number
  at: number
}

type HistoryState =
  | { kind: 'loading' }
  | { kind: 'ready'; page: WireHistoryPage; entries: WireHistoryEntry[]; loadedAt: number; readback: Readback | null }
  | { kind: 'error'; error: ErrorText }

const PAGE_SIZE = 50
/** 引擎的硬上限（T57 §2.2）；回读时按当前已载入的行数取，避免删一条就把列表打回第 1 页。 */
const MAX_PAGE_SIZE = 200

const NO_ENGINE: ErrorText = { message: '引擎未就绪：没有 port/token 握手信息。', detail: null }

function clockOf(timestamp: number | null): string {
  if (!timestamp) return '—'
  const date = new Date(timestamp)
  if (Number.isNaN(date.getTime())) return '—'
  const pad = (value: number) => String(value).padStart(2, '0')
  return `${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`
}

/** 页号：引擎的 lastPageRead 是 0 基，展示成 1 基；0 页且未读完时说「第 1 页」而不是「读了 0 页」。 */
function pageLabel(entry: WireHistoryEntry): string {
  const page = Math.max(0, entry.lastPageRead) + 1
  return `第 ${page} 页`
}

/**
 * 历史页（T59）：`GET /api/history` 列表 + 单条删除 + 清空。
 *
 * 数据口径（T57 §3.1）：每部作品一行，按最近阅读时间倒序；`chapterName` 是最后读的那一章，
 * `lastPageRead` 是章节行里的 0 基页号，`read` 是章节是否已读完。删除单条只清历史行
 * （章节进度仍保留）——这是引擎语义，页面照原样说，不写成「删除会丢进度」。
 *
 * 删除/清空之后一律再 GET 回读，页面显示的是回读事实。
 */
export function HistoryPage({ info, onNotify, onOpenManga }: HistoryPageProps) {
  const client = useMemo(() => (info ? createEngineClient(info) : null), [info])
  const [state, setState] = useState<HistoryState>({ kind: 'loading' })
  const [clearing, setClearing] = useState(false)
  const [busyId, setBusyId] = useState<number | 'all' | null>(null)

  const load = useCallback(
    async (page: number, append: boolean): Promise<number | null> => {
      if (!client) {
        setState({ kind: 'error', error: NO_ENGINE })
        return null
      }
      if (!append) setState({ kind: 'loading' })
      try {
        const value = await client.history(page, PAGE_SIZE)
        const loadedAt = Date.now()
        setState((previous) => {
          const base = append && previous.kind === 'ready' ? previous.entries : []
          return {
            kind: 'ready',
            page: value,
            entries: [...base, ...value.entries],
            loadedAt,
            readback: previous.kind === 'ready' ? previous.readback : null,
          }
        })
        return loadedAt
      } catch (error) {
        setState({ kind: 'error', error: describeError(error) })
        return null
      }
    },
    [client],
  )

  useEffect(() => {
    void load(1, false)
  }, [load])

  const readbackAfter = useCallback(
    async (action: string, returned: string, loadedCount: number) => {
      if (!client) return false
      const pageSize = Math.min(MAX_PAGE_SIZE, Math.max(PAGE_SIZE, loadedCount))
      try {
        const value = await client.history(1, pageSize)
        setState({
          kind: 'ready',
          page: value,
          entries: value.entries,
          loadedAt: Date.now(),
          readback: {
            action,
            endpoint: 'GET /api/history',
            returned,
            total: value.total,
            at: Date.now(),
          },
        })
        return true
      } catch (error) {
        const described = describeError(error)
        setState({ kind: 'error', error: described })
        onNotify('记录已更改，但列表未能刷新。请重试。')
        return false
      }
    },
    [client, onNotify],
  )

  const removeOne = useCallback(
    async (entry: WireHistoryEntry) => {
      if (!client || busyId !== null) return
      const loadedCount = state.kind === 'ready' ? state.entries.length : PAGE_SIZE
      setBusyId(entry.id)
      let removed
      try {
        removed = await client.deleteHistory(entry.id)
      } catch (error) {
        const described = describeError(error)
        setBusyId(null)
        onNotify(`删除「${entry.title}」失败：${described.message}`)
        return
      }
      const refreshed = await readbackAfter(
        `删除历史 #${entry.id}`,
        `DELETE remaining=${removed.remaining}`,
        Math.max(PAGE_SIZE, loadedCount - 1),
      )
      setBusyId(null)
      if (refreshed) onNotify(`已移除「${entry.title}」的阅读记录`)
    },
    [busyId, client, onNotify, readbackAfter, state],
  )

  const clearAll = useCallback(async () => {
    if (!client || busyId !== null) return
    setBusyId('all')
    let cleared
    try {
      cleared = await client.clearHistory()
    } catch (error) {
      setClearing(false)
      setBusyId(null)
      onNotify(`清空历史失败：${describeError(error).message}`)
      return
    }
    const refreshed = await readbackAfter('清空历史', `DELETE removed=${cleared.removed}`, PAGE_SIZE)
    setClearing(false)
    setBusyId(null)
    if (refreshed) onNotify(`已清空 ${cleared.removed} 条阅读记录`)
  }, [busyId, client, onNotify, readbackAfter])

  const items = state.kind === 'ready' ? state.entries : []
  const page = state.kind === 'ready' ? state.page : null
  const readback = state.kind === 'ready' ? state.readback : null

  // 按日分组：历史行是同一天里的连续段落（引擎已按 readAt 倒序）。
  const groups: { label: string; entries: WireHistoryEntry[] }[] = []
  for (const entry of items) {
    const label = dayLabel(entry.readAt)
    const last = groups[groups.length - 1]
    if (last && last.label === label) last.entries.push(entry)
    else groups.push({ label, entries: [entry] })
  }

  return (
    <div
      className="content-column more-column utility-page"
      data-content-column
      data-view="list"
      data-history-page
      data-history-state={state.kind}
      data-history-count={items.length}
      data-history-total={page ? page.total : ''}
      data-history-loaded-at={state.kind === 'ready' ? new Date(state.loadedAt).toISOString() : ''}
      data-history-readback={
        readback ? `${readback.action} ${readback.returned} → ${readback.endpoint} total=${readback.total}` : ''
      }
    >
      <header className="page-head">
        <p className="page-eyebrow">HISTORY · 阅读历史</p>
        <h2 className="page-head-title">历史</h2>
        <p className="page-head-sub">
          最近读过的作品排在最前。选择作品可打开详情，移除记录不会重置章节进度。
        </p>
        <div className="page-head-actions">
          {clearing ? (
            <span className="confirm-inline" data-history-confirm>
              清空全部 {page ? page.total : 0} 条阅读记录？此操作无法撤销，书架和章节进度会保留。
              <button type="button" className="btn-primary" disabled={busyId !== null} onClick={() => void clearAll()}>
                {busyId === 'all' ? '清空中…' : '确认清空'}
              </button>
              <button type="button" className="btn-ghost" disabled={busyId !== null} onClick={() => setClearing(false)}>
                取消
              </button>
            </span>
          ) : (
            <button
              type="button"
              className="btn-ghost"
              data-history-clear
              disabled={!page || page.total === 0 || busyId !== null}
              onClick={() => setClearing(true)}
            >
              清空历史
            </button>
          )}
        </div>
      </header>

      {state.kind === 'loading' && <PageLoading label="正在读取历史" endpoint="GET /api/history" />}

      {state.kind === 'error' && (
        <PageError
          title="历史读取失败"
          error={state.error}
          onRetry={() => void load(1, false)}
          hint="没能载入阅读记录，请再试一次。"
        />
      )}

      {state.kind === 'ready' && items.length === 0 && (
        <PageEmpty icon="history" title="还没有阅读记录">
          <p>
            打开作品并开始阅读后，就能在这里找到读过的章节。
          </p>
          <p className="page-state-hint">无痕模式下的阅读不会出现在这里。</p>
        </PageEmpty>
      )}

      {items.length > 0 && (
        <>
          <p className="data-strip">
            共 <strong>{page ? page.total : items.length}</strong> 部
            {page?.hasNextPage || page?.truncated ? ` · 已显示 ${items.length} 部` : ''}
            {' · '}列表刷新于 <strong>{clockOf(state.kind === 'ready' ? state.loadedAt : null)}</strong>
          </p>
          {groups.map((group) => (
            <section className="history-group" key={group.label} data-history-group={group.label}>
              <h3 className="history-group-title">{group.label}</h3>
              <div className="data-rows">
                {group.entries.map((entry) => (
                  <div
                    className="data-row is-static history-row"
                    key={entry.id}
                    data-history-row
                    data-history-id={entry.id}
                    data-history-chapter={entry.chapterName}
                    data-history-page={entry.lastPageRead}
                    data-history-read={entry.read ? 'true' : 'false'}
                    data-history-time={new Date(entry.readAt).toISOString()}
                  >
                    <button
                      type="button"
                      className="data-row-hit"
                      data-history-open={entry.id}
                      aria-label={`打开「${entry.title}」的详情`}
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
                          {entry.chapterName || '（章节名未知）'}
                          {entry.read ? ' · 已读完' : ''}
                        </span>
                      </span>
                      <span className="history-progress">
                        <span className="history-progress-label">进度</span>
                        <span className="history-progress-value" data-history-progress>
                          {pageLabel(entry)}
                        </span>
                      </span>
                      <span className="data-tail">
                        <span className="data-time" title={formatDateTime(entry.readAt)}>
                          {formatRelative(entry.readAt)}
                        </span>
                        <Icon name="chevron-right" size={15} className="data-go" />
                      </span>
                    </button>
                    <button
                      type="button"
                      className="btn-ghost data-row-action"
                      data-history-delete={entry.id}
                      aria-label={`移除「${entry.title}」的阅读记录`}
                      disabled={busyId !== null}
                      onClick={() => void removeOne(entry)}
                    >
                      {busyId === entry.id ? '删除中…' : '删除'}
                    </button>
                  </div>
                ))}
              </div>
            </section>
          ))}
          {page?.hasNextPage ? (
            <div className="page-more">
              <button
                type="button"
                className="btn-ghost"
                data-history-more
                onClick={() => void load((page?.page ?? 1) + 1, true)}
              >
                加载更多记录
              </button>
            </div>
          ) : null}
        </>
      )}

      {readback ? (
        <TechnicalDetails label="查看操作记录">
          <p className="readback-strip" data-history-readback-line>
          {readback.action}：{readback.returned} → 回读 <code>{readback.endpoint}</code> total=
          <strong>{readback.total}</strong> · {clockOf(readback.at)}
          </p>
        </TechnicalDetails>
      ) : null}
    </div>
  )
}

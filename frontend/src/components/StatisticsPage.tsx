import { useCallback, useEffect, useMemo, useState } from 'react'
import type { EngineInfo } from '../types'
import { createEngineClient } from '../lib/engine'
import type { WireHistoryEntry, WireStatistics } from '../lib/engine'
import { describeError } from '../lib/state'
import type { ErrorText } from '../lib/state'
import { formatCount, formatDateTime, formatDuration, formatRelative } from '../lib/format'
import { PageError, PageLoading, TechnicalDetails } from './PageStates'

interface StatisticsPageProps {
  info: EngineInfo | null
}

type StatisticsState =
  | { kind: 'loading' }
  | { kind: 'ready'; value: WireStatistics }
  | { kind: 'error'; error: ErrorText }

type RecentState =
  | { kind: 'loading' }
  | { kind: 'ready'; entry: WireHistoryEntry | null; total: number }
  | { kind: 'error'; error: ErrorText }

const NO_ENGINE: ErrorText = { message: '引擎未就绪：没有 port/token 握手信息。', detail: null }

/** 最近阅读一行：0 基页号 → 1 基展示（与历史页同一口径）。 */
function recentPageLabel(entry: WireHistoryEntry): string {
  return `第 ${Math.max(0, entry.lastPageRead) + 1} 页`
}

/**
 * 统计页（T62）：`GET /api/statistics` + `GET /api/history?pageSize=1`。
 *
 * 所有数字都是引擎 SQL 聚合/历史表的结果；页面不做假数据填充。
 * 空库（`isEmpty=true`）仍然显示真实 0 —— 「0」是引擎返回的事实，「没有数据」用一行空态说明，
 * 但不会把 0 换成占位符或隐藏整张表。
 */
export function StatisticsPage({ info }: StatisticsPageProps) {
  const client = useMemo(() => (info ? createEngineClient(info) : null), [info])
  const [state, setState] = useState<StatisticsState>({ kind: 'loading' })
  const [recent, setRecent] = useState<RecentState>({ kind: 'loading' })
  const [loadedAt, setLoadedAt] = useState(0)

  const load = useCallback(async () => {
    if (!client) {
      setState({ kind: 'error', error: NO_ENGINE })
      setRecent({ kind: 'error', error: NO_ENGINE })
      return
    }
    setState({ kind: 'loading' })
    setRecent({ kind: 'loading' })
    try {
      const value = await client.statistics()
      setState({ kind: 'ready', value })
      setLoadedAt(Date.now())
    } catch (error) {
      setState({ kind: 'error', error: describeError(error) })
    }
    try {
      const page = await client.history(1, 1)
      setRecent({ kind: 'ready', entry: page.entries.length > 0 ? page.entries[0] : null, total: page.total })
    } catch (error) {
      setRecent({ kind: 'error', error: describeError(error) })
    }
  }, [client])

  useEffect(() => {
    void load()
  }, [load])

  const value = state.kind === 'ready' ? state.value : null
  const readDuration = value ? value.readDurationMillis : 0
  /** 引擎的 HTTP 进度写入每条历史只记 1 ms（ReaderDataBridge.sessionReadDuration）；不足 1 秒照实给毫秒。 */
  const readDurationLabel =
    readDuration > 0 && readDuration < 1000
      ? `${formatCount(readDuration)} 毫秒`
      : formatDuration(readDuration)

  return (
    <div
      className="content-column more-column utility-page"
      data-content-column
      data-view="list"
      data-statistics-page
      data-statistics-state={state.kind}
      data-statistics-empty={value ? String(value.isEmpty) : ''}
      data-statistics-loaded-at={loadedAt ? new Date(loadedAt).toISOString() : ''}
    >
      <header className="page-head">
        <p className="page-eyebrow">STATISTICS · 统计</p>
        <h2 className="page-head-title">统计</h2>
        <p className="page-head-sub">
          查看书架藏量、已读章节，以及最近一次读到的位置。
        </p>
        <div className="page-head-actions">
          <button type="button" className="btn-ghost" onClick={() => void load()} data-statistics-refresh>
            重新统计
          </button>
        </div>
      </header>

      {state.kind === 'loading' && <PageLoading label="正在统计" endpoint="GET /api/statistics" />}

      {state.kind === 'error' && <PageError title="统计读取失败" error={state.error} onRetry={() => void load()} />}

      {value && (
        <>
          <div className="stat-grid" data-statistics-grid>
            <div className="stat-cell" data-stat="libraryMangaCount">
              <span className="stat-label">书架作品</span>
              <span className="stat-value">{formatCount(value.libraryMangaCount)}</span>
            </div>
            <div className="stat-cell" data-stat="chapterCount">
              <span className="stat-label">章节总数</span>
              <span className="stat-value">{formatCount(value.chapterCount)}</span>
            </div>
            <div className="stat-cell" data-stat="readChapterCount">
              <span className="stat-label">已读章节</span>
              <span className="stat-value">{formatCount(value.readChapterCount)}</span>
            </div>
            <div className="stat-cell" data-stat="unreadChapterCount">
              <span className="stat-label">未读章节</span>
              <span className="stat-value">{formatCount(value.unreadChapterCount)}</span>
            </div>
            <div className="stat-cell" data-stat="bookmarkedChapterCount">
              <span className="stat-label">书签章节</span>
              <span className="stat-value">{formatCount(value.bookmarkedChapterCount)}</span>
            </div>
            <div className="stat-cell" data-stat="historyEntryCount">
              <span className="stat-label">历史条目</span>
              <span className="stat-value">{formatCount(value.historyEntryCount)}</span>
            </div>
            <div className="stat-cell stat-cell-wide" data-stat="readDurationMillis">
              <span className="stat-label">累计记录的阅读时长</span>
              <span className="stat-value">
                {readDurationLabel}
                <span className="stat-sub">按已保存的阅读记录统计，不等于实际阅读用时</span>
              </span>
            </div>
          </div>

          {value.isEmpty && (
            <div className="empty-inline" data-statistics-empty-note>
              还没有书架作品或阅读记录。开始阅读后，这里会显示相应的统计。
            </div>
          )}

          <section className="data-section" data-statistics-recent>
            <div className="data-section-head">
              <h3>最近阅读</h3>
            </div>
            {recent.kind === 'loading' && <p className="data-section-note">正在读取最近阅读…</p>}
            {recent.kind === 'error' && (
              <div data-recent-error><PageError title="最近阅读暂时无法载入" error={recent.error} onRetry={() => void load()} /></div>
            )}
            {recent.kind === 'ready' && !recent.entry && (
              <p className="data-section-note" data-recent-empty>
                还没有阅读记录。
              </p>
            )}
            {recent.kind === 'ready' && recent.entry && (
              <div
                className="recent-card"
                data-recent-entry
                data-recent-title={recent.entry.title}
                data-recent-chapter={recent.entry.chapterName}
                data-recent-page={String(recent.entry.lastPageRead)}
                data-recent-read={recent.entry.read ? 'true' : 'false'}
                data-recent-time={recent.entry.readAt > 0 ? new Date(recent.entry.readAt).toISOString() : ''}
              >
                <div className="recent-main">
                  <span className="recent-title">{recent.entry.title}</span>
                  <span className="recent-chapter">{recent.entry.chapterName}</span>
                </div>
                <div className="recent-meta">
                  <span>{recentPageLabel(recent.entry)}</span>
                  <span>{recent.entry.read ? '已读完本章' : '未读完'}</span>
                  <span>{formatRelative(recent.entry.readAt)}</span>
                  {recent.entry.readAt > 0 && <span>{formatDateTime(recent.entry.readAt)}</span>}
                </div>
                <p className="data-section-note">
                  历史共 {formatCount(recent.total)} 条。
                </p>
              </div>
            )}
          </section>

          <section className="data-section" data-statistics-by-source>
            <div className="data-section-head">
              <h3>按来源</h3>
              <p>每个来源在书架上的作品数。</p>
            </div>
            {value.bySource.length === 0 ? (
              <p className="data-section-note" data-statistics-by-source-empty>
                暂无来源统计。
              </p>
            ) : (
              <table className="data-table">
                <thead>
                  <tr>
                    <th>源</th>
                    <th className="num">作品数</th>
                  </tr>
                </thead>
                <tbody>
                  {value.bySource.map((slice) => (
                    <tr key={slice.sourceId} data-statistics-source={slice.sourceId}>
                      <td>
                        {slice.sourceName ?? '源名未知'}

                      </td>
                      <td className="num">{formatCount(slice.mangaCount)}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
          </section>

          <section className="data-section" data-statistics-by-category>
            <div className="data-section-head">
              <h3>按分类</h3>
              <p>只统计已加入分类的作品。</p>
            </div>
            {value.byCategory.length === 0 ? (
              <p className="data-section-note" data-statistics-by-category-empty>
                还没有作品加入分类。
              </p>
            ) : (
              <table className="data-table">
                <thead>
                  <tr>
                    <th>分类</th>
                    <th className="num">作品数</th>
                  </tr>
                </thead>
                <tbody>
                  {value.byCategory.map((slice) => (
                    <tr key={slice.categoryId} data-statistics-category={slice.categoryId}>
                      <td>
                        {slice.categoryName}
                      </td>
                      <td className="num">{formatCount(slice.mangaCount)}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
          </section>
        </>
      )}

      {value && (
        <TechnicalDetails label="统计口径"><p className="data-section-note" data-statistics-footnote>
          口径：书架作品 = favorites；章节 = 书架作品的章节行；已读/未读按 chapters.read；历史条目 = history 行；
          阅读时长 = history.read_duration 毫秒合计。统计取自本次读取的快照。</p></TechnicalDetails>
      )}
    </div>
  )
}

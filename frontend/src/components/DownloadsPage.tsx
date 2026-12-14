import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import type { EngineInfo } from '../types'
import { createEngineClient } from '../lib/engine'
import type {
  DownloadAction,
  WireDownloadItem,
  WireDownloadedManga,
  WireDownloadsResponse,
  WireSettingsResponse,
  WireStorageUsage,
} from '../lib/engine'
import { describeError } from '../lib/state'
import type { ErrorText } from '../lib/state'
import { formatBytes } from '../lib/format'
import { PageError } from './PageStates'

interface DownloadsPageProps {
  info: EngineInfo | null
  onOpenSettings: () => void
  onOpenManga?: (mangaId: number) => void
}

type PageState =
  | { kind: 'loading' }
  | { kind: 'ready'; queue: WireDownloadsResponse; settings: WireSettingsResponse | null; storage: WireStorageUsage | null }
  | { kind: 'error'; error: ErrorText }

const STATE_LABEL: Record<WireDownloadItem['state'], string> = {
  QUEUING: '排队中',
  DOWNLOADING: '下载中',
  COMPLETED: '已完成',
  ERROR: '失败',
  CANCELED: '已取消',
}

/**
 * 下载队列（T70）：上游 DownloadService 的桌面对应物。
 *
 * 队列、进度、磁盘聚合都来自引擎里真实的下载器（`GET /api/downloads`）；页面只轮询读取与发命令，
 * 不伪造进度。仅在有活动任务时轮询，队列空闲就停下，避免空转。
 */
export function DownloadsPage({ info, onOpenSettings, onOpenManga }: DownloadsPageProps) {
  const client = useMemo(() => (info ? createEngineClient(info) : null), [info])
  const [state, setState] = useState<PageState>({ kind: 'loading' })
  const [busy, setBusy] = useState<string | null>(null)
  const [notice, setNotice] = useState<string | null>(null)
  const timer = useRef<number | null>(null)

  const load = useCallback(async (silent = false) => {
    if (!client) {
      setState({ kind: 'error', error: { message: '引擎未就绪：没有 port/token 握手信息。', detail: null } })
      return
    }
    if (!silent) setState((previous) => (previous.kind === 'ready' ? previous : { kind: 'loading' }))
    try {
      const [queue, settings, storage] = await Promise.all([
        client.downloads(),
        client.settings().catch(() => null),
        client.storageUsage().catch(() => null),
      ])
      setState((previous) => ({
        kind: 'ready',
        queue,
        settings: settings ?? (previous.kind === 'ready' ? previous.settings : null),
        storage: storage ?? (previous.kind === 'ready' ? previous.storage : null),
      }))
    } catch (error) {
      if (!silent) setState({ kind: 'error', error: describeError(error) })
    }
  }, [client])

  useEffect(() => {
    void load()
  }, [load])

  // 只在有活动任务时轮询；空闲后停表，离开页面时清掉。
  const active = state.kind === 'ready' ? state.queue.active : 0
  useEffect(() => {
    if (timer.current !== null) {
      window.clearTimeout(timer.current)
      timer.current = null
    }
    if (active <= 0) return
    timer.current = window.setTimeout(() => {
      void load(true)
    }, 900)
    return () => {
      if (timer.current !== null) window.clearTimeout(timer.current)
    }
  }, [active, load, state])

  const act = async (action: DownloadAction, chapterId?: number, label?: string) => {
    if (!client || busy) return
    setBusy(`${action}:${chapterId ?? 'all'}`)
    setNotice(null)
    try {
      const queue = await client.downloadAction(action, chapterId)
      setState((previous) => (previous.kind === 'ready' ? { ...previous, queue } : previous))
      if (label) setNotice(label)
    } catch (error) {
      setNotice(`操作失败：${describeError(error).message}`)
    } finally {
      setBusy(null)
    }
  }

  const queue = state.kind === 'ready' ? state.queue : null
  const settings = state.kind === 'ready' ? state.settings : null
  const storage = state.kind === 'ready' ? state.storage : null
  const percent = queue && queue.totalPages > 0
    ? Math.round((queue.downloadedPages / queue.totalPages) * 100)
    : queue && queue.total > 0
      ? Math.round((queue.completed / queue.total) * 100)
      : 0

  return (
    <div
      className="content-column more-column utility-page"
      data-content-column
      data-view="list"
      data-downloads-page
      data-downloads-state={state.kind}
      data-downloads-implemented="true"
      data-downloads-active={queue ? String(queue.active) : ''}
    >
      <header className="page-head">
        <p className="page-eyebrow">DOWNLOADS · 下载</p>
        <h2 className="page-head-title">下载</h2>
        <p className="page-head-sub" data-downloads-summary>
          {queue
            ? queue.total === 0
              ? '还没有下载任务。在作品详情页点「下载」即可把章节保存到本机，离线也能阅读。'
              : `进行中 ${queue.active} · 已完成 ${queue.completed}${queue.errors ? ` · 失败 ${queue.errors}` : ''}`
            : '正在读取下载队列…'}
        </p>
        <div className="page-head-actions">
          <button
            type="button"
            className="btn-primary"
            data-downloads-pause
            disabled={!queue || queue.total === 0 || busy !== null}
            onClick={() => void act(queue?.paused ? 'resume' : 'pause', undefined, queue?.paused ? '已继续下载' : '已暂停下载')}
          >
            {queue?.paused ? '继续下载' : '暂停下载'}
          </button>
          <button
            type="button"
            className="btn-ghost"
            data-downloads-cancel-all
            disabled={!queue || queue.active === 0 || busy !== null}
            onClick={() => void act('cancel-all', undefined, '已取消全部进行中的任务')}
          >
            取消进行中的任务
          </button>
          <button
            type="button"
            className="btn-ghost"
            data-downloads-clear-completed
            disabled={!queue || queue.completed === 0 || busy !== null}
            onClick={() => void act('remove-completed', undefined, '已删除完成的下载文件')}
          >
            清除已完成的下载
          </button>
          <button type="button" className="btn-ghost" onClick={onOpenSettings} data-downloads-open-settings>
            下载设置
          </button>
          <button type="button" className="btn-ghost" onClick={() => void load()} data-downloads-refresh>
            刷新
          </button>
        </div>
      </header>

      {notice && <p className="readback-line" role="status" data-downloads-notice>{notice}</p>}
      {state.kind === 'error' && <PageError title="读取下载队列失败" error={state.error} onRetry={() => void load()} />}

      {queue && queue.total > 0 && (
        <section className="data-section" data-downloads-queue>
          <div className="data-section-head"><h3>下载队列</h3></div>
          <div className="download-progress" aria-hidden="true">
            <span style={{ width: `${Math.max(2, percent)}%` }} />
          </div>
          <p className="data-section-note" data-downloads-progress-text>
            {queue.downloadedPages} / {queue.totalPages} 页 · {percent}%
          </p>
          <ul className="download-rows">
            {queue.items.map((item) => (
              <li className="download-row" key={item.chapterId} data-download-row={item.chapterId} data-download-state={item.state}>
                <div className="download-main">
                  <span className="download-title">{item.mangaTitle}</span>
                  <span className="download-sub">{item.chapterName}</span>
                  {item.state === 'ERROR' && item.errorMessage && (
                    <span className="download-error">{item.errorMessage}</span>
                  )}
                </div>
                <span className={`download-state is-${item.state.toLowerCase()}`}>
                  {STATE_LABEL[item.state]}
                  {item.state === 'DOWNLOADING' || item.state === 'QUEUING'
                    ? ` ${item.downloadedPages}/${item.totalPages}`
                    : ''}
                </span>
                <div className="download-actions">
                  {(item.state === 'QUEUING' || item.state === 'DOWNLOADING') && (
                    <button type="button" className="btn-ghost" disabled={busy !== null}
                      onClick={() => void act('cancel', item.chapterId, '已取消该章节')}>取消</button>
                  )}
                  {item.state === 'ERROR' && (
                    <button type="button" className="btn-ghost" disabled={busy !== null}
                      onClick={() => void act('retry', item.chapterId, '已重新排队')}>重试</button>
                  )}
                  {item.state !== 'DOWNLOADING' && (
                    <button type="button" className="btn-ghost" disabled={busy !== null}
                      onClick={() => void act('remove', item.chapterId, '已删除该章的文件')}>删除</button>
                  )}
                </div>
              </li>
            ))}
          </ul>
        </section>
      )}

      {queue && queue.downloaded.chapterCount > 0 && (
        <section className="data-section" data-downloaded-section>
          <div className="data-section-head">
            <h3>已下载</h3>
            <span className="table-id">
              {queue.downloaded.chapterCount} 章 · {formatBytes(queue.downloaded.totalBytes)}
            </span>
          </div>
          <ul className="download-groups">
            {queue.downloaded.groups.map((group: WireDownloadedManga) => (
              <li key={group.mangaId} className="download-group" data-downloaded-manga={group.mangaId}>
                <div className="download-group-head">
                  {onOpenManga ? (
                    <button type="button" className="link-button" onClick={() => onOpenManga(group.mangaId)}>
                      {group.title}
                    </button>
                  ) : (
                    <span className="download-title">{group.title}</span>
                  )}
                  <span className="table-id">{group.chapters.length} 章 · {formatBytes(group.totalBytes)}</span>
                </div>
                <ul className="download-rows">
                  {group.chapters.map((chapter) => (
                    <li className="download-row" key={chapter.chapterId}>
                      <div className="download-main">
                        <span className="download-sub">{chapter.chapterName}</span>
                        <span className="download-hint">{chapter.pageCount} 页 · {formatBytes(chapter.bytes)}</span>
                      </div>
                      <div className="download-actions">
                        <button type="button" className="btn-ghost" disabled={busy !== null}
                          onClick={() => void act('remove', chapter.chapterId, '已删除该章的文件')}>删除</button>
                      </div>
                    </li>
                  ))}
                </ul>
              </li>
            ))}
          </ul>
        </section>
      )}

      {settings && storage && (
        <section className="data-section">
          <div className="data-section-head"><h3>下载位置与空间</h3></div>
          <table className="data-table">
            <tbody>
              <tr data-downloads-dir>
                <th>下载目录</th>
                <td>
                  {settings.settings.downloadDirectory
                    ? <code>{settings.settings.downloadDirectory}</code>
                    : '（默认：数据目录下的 downloads）'}
                  <span className="table-id">更改目录后，下次启动生效</span>
                </td>
              </tr>
              <tr data-downloads-concurrency>
                <th>下载并发数</th>
                <td>{queue?.concurrency ?? settings.settings.downloadConcurrency} 个任务</td>
              </tr>
              <tr data-downloads-bytes>
                <th>下载目录已占用</th>
                <td>
                  {formatBytes(storage.downloadBytes)}
                  <span className="table-id">当前目录 {storage.downloadDirectory || '（引擎未报告）'}</span>
                </td>
              </tr>
            </tbody>
          </table>
        </section>
      )}

      {state.kind === 'loading' && !queue && <p className="skeleton-note">正在读取下载队列…</p>}
    </div>
  )
}

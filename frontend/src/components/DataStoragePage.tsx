import { useCallback, useEffect, useMemo, useState } from 'react'
import type {
  BackupPreview,
  BackupPreviewOk,
  CacheClearResult,
  EngineInfo,
  ShellCacheInfo,
} from '../types'
import { createEngineClient } from '../lib/engine'
import type { WireBackupExport, WireBackupImport, WireStatistics, WireStorageUsage } from '../lib/engine'
import { describeError } from '../lib/state'
import type { ErrorText } from '../lib/state'
import { formatBytes, formatCount, formatDateTime } from '../lib/format'
import {
  clearShellCaches,
  hasBackupBridge,
  inspectBackup,
  pickBackupFile,
  pickBackupSaveTarget,
  readShellCacheInfo,
} from '../lib/shell'
import { PageError, PageLoading, TechnicalDetails } from './PageStates'

interface DataStoragePageProps {
  info: EngineInfo | null
  onNotify: (text: string) => void
  /**
   * 导入成功会新增作品/分类/归属：App 用它重取书架与分类（复用既有的 load 函数）。
   * T65 之后服务端读前 refresh，前端只需要重新拉一次，不需要重连引擎。
   */
  onImported: () => void
}

type UsageState =
  | { kind: 'loading' }
  | { kind: 'ready'; value: WireStorageUsage }
  | { kind: 'error'; error: ErrorText }

type CacheInfoState =
  | { kind: 'loading' }
  | { kind: 'missing' }
  | { kind: 'ready'; info: ShellCacheInfo }
  | { kind: 'error'; message: string }

/** 预览时与当前库的比对结果（作品按 key、分类按名字；章节/历史导入后统计）。 */
interface ImportComparison {
  preview: BackupPreviewOk
  shelfTotal: number
  backupMangaCount: number
  newMangas: number
  keptMangas: number
  currentCategoryCount: number
  newCategories: number
  /** 覆盖模式下会被清空的当前行数（统计直读，导入时引擎按同一批表覆盖）。 */
  currentChapterCount: number | null
  currentHistoryCount: number | null
}

interface ImportReadback {
  before: WireStatistics | null
  after: WireStatistics | null
  /** 导入前 / 导入后各 GET 一次 /api/library 的 total（T65：读前 refresh，值就是请求时刻的书架）。 */
  shelfBefore: number | null
  shelfAfter: number | null
  categoryCount: number | null
  historyTotal: number | null
}

interface ClearReadback {
  /** 点击清理前的 GET /api/storage/usage.cacheBytes */
  apiCacheBefore: number
  /** 清理后重新 GET 的 cacheBytes */
  apiCacheAfter: number
  result: CacheClearResult
}

function backupKeyOf(manga: { source: string; url: string }): string {
  return `${manga.source}/${manga.url}`
}

function entityCount(value: number | null | undefined): string {
  return value === null || value === undefined ? '该格式不携带' : formatCount(value)
}

/**
 * 数据与存储（T62）—— 真实目录/大小、清缓存、备份导出/导入（原生对话框 + 导入前预览）。
 *
 * 数据来源：
 *  - 四个目录与大小：`GET /api/storage/usage`（引擎实时测量）；
 *  - 外壳图片缓存：主进程实测 `userData/Cache`（Electron 把 /img 响应缓存在这里）；
 *  - 备份：`POST /api/backup/export` / `POST /api/backup/import`；
 *  - 导入前预览：外壳主进程只读解析备份文件（zip 的 manifest/library，或官方 .tachibk 的
 *    protobuf 计数），再用 `GET /api/library` / `GET /api/categories` 的当前快照算出「新增/保留」。
 *
 * 事实边界（页面里也写明）：
 *  - 引擎没有 clearCache 端点（T57 §6 #3），清理由外壳主进程对引擎上报的缓存目录执行；
 *  - 引擎没有 backup/preview 端点（T57 §6 #2），所以逐条章节/历史与覆盖条数由引擎在导入时计算，
 *    预览只给「作品/分类 + 备份条目总数」，导入回执才是权威 impact；
 *  - 导入后书架不需要重连（T65）：`POST /api/backup/import` 成功后引擎自己刷新书架快照，
 *    `GET /api/library` 也改成读前 refresh；本页导入后立刻 GET 一次回读，并把值显示出来。
 *    引擎进程崩溃时的重连入口在窗口顶部的断线横幅（T46），本页不再放「重连引擎」按钮。
 */
export function DataStoragePage({ info, onNotify, onImported }: DataStoragePageProps) {
  const client = useMemo(() => (info ? createEngineClient(info) : null), [info])
  const [usage, setUsage] = useState<UsageState>({ kind: 'loading' })
  const [cacheInfo, setCacheInfo] = useState<CacheInfoState>({ kind: 'loading' })
  const [bridgeAvailable] = useState(() => hasBackupBridge())

  // 清理缓存
  const [clearing, setClearing] = useState(false)
  const [clearReadback, setClearReadback] = useState<ClearReadback | null>(null)
  const [clearError, setClearError] = useState<ErrorText | null>(null)

  // 导出
  const [exportBusy, setExportBusy] = useState(false)
  const [exportDialogNote, setExportDialogNote] = useState('')
  const [exportResult, setExportResult] = useState<WireBackupExport | null>(null)
  const [exportReadback, setExportReadback] = useState<BackupPreview | null>(null)
  const [exportError, setExportError] = useState<ErrorText | null>(null)

  // 导入
  const [importBusy, setImportBusy] = useState(false)
  const [importDialogNote, setImportDialogNote] = useState('')
  const [importFailure, setImportFailure] = useState<{ code: string; message: string } | null>(null)
  const [comparison, setComparison] = useState<ImportComparison | null>(null)
  const [importMode, setImportMode] = useState<'merge' | 'overwrite'>('merge')
  const [importConfirm, setImportConfirm] = useState(false)
  const [importResult, setImportResult] = useState<WireBackupImport | null>(null)
  const [importReadback, setImportReadback] = useState<ImportReadback | null>(null)
  const [importError, setImportError] = useState<ErrorText | null>(null)

  const loadUsage = useCallback(async () => {
    if (!client) {
      setUsage({ kind: 'error', error: { message: '引擎未就绪：没有 port/token 握手信息。', detail: null } })
      return
    }
    setUsage({ kind: 'loading' })
    try {
      setUsage({ kind: 'ready', value: await client.storageUsage() })
    } catch (error) {
      setUsage({ kind: 'error', error: describeError(error) })
    }
  }, [client])

  const loadCacheInfo = useCallback(async () => {
    setCacheInfo({ kind: 'loading' })
    try {
      const value = await readShellCacheInfo()
      if (!value) {
        setCacheInfo({ kind: 'missing' })
        return
      }
      setCacheInfo({ kind: 'ready', info: value })
    } catch (error) {
      setCacheInfo({ kind: 'error', message: error instanceof Error ? error.message : String(error) })
    }
  }, [])

  useEffect(() => {
    void loadUsage()
    void loadCacheInfo()
  }, [loadUsage, loadCacheInfo])

  const refreshAll = useCallback(() => {
    void loadUsage()
    void loadCacheInfo()
  }, [loadUsage, loadCacheInfo])

  const usageValue = usage.kind === 'ready' ? usage.value : null
  const shellCacheBytes = cacheInfo.kind === 'ready' ? cacheInfo.info.shellCacheBytes : null
  const engineCacheBytes = usageValue ? usageValue.cacheBytes : null
  const combinedBytes =
    engineCacheBytes !== null && shellCacheBytes !== null ? engineCacheBytes + shellCacheBytes : null

  // --- 清理缓存 -----------------------------------------------------------------------
  const runClearCache = useCallback(async () => {
    if (clearing) return
    setClearing(true)
    setClearError(null)
    setClearReadback(null)
    const apiCacheBefore = usageValue ? usageValue.cacheBytes : 0
    try {
      const result = await clearShellCaches()
      if (!result) {
        setClearError({
          message: '当前仅桌面版可用：清理缓存由外壳主进程执行（浏览器预览里没有这条通道）。',
          detail: null,
        })
        return
      }
      if (!result.ok) {
        setClearError({ message: result.message ?? '清理失败', detail: result.code ?? null })
        return
      }
      const reloaded = client ? await client.storageUsage() : null
      if (reloaded) setUsage({ kind: 'ready', value: reloaded })
      await loadCacheInfo()
      const apiCacheAfter = reloaded ? reloaded.cacheBytes : apiCacheBefore
      setClearReadback({ apiCacheBefore, apiCacheAfter, result })
      const freedTotal =
        (result.engine ? result.engine.freedBytes : 0) + (result.shell ? result.shell.freedBytes : 0)
      onNotify(`已清理缓存：释放 ${formatBytes(freedTotal)}`)
    } catch (error) {
      setClearError(describeError(error))
    } finally {
      setClearing(false)
    }
  }, [clearing, client, loadCacheInfo, onNotify, usageValue])

  // --- 导出 ---------------------------------------------------------------------------
  const runExport = useCallback(async () => {
    if (!client || exportBusy) return
    setExportBusy(true)
    setExportError(null)
    setExportResult(null)
    setExportReadback(null)
    setExportDialogNote('')
    try {
      const picked = await pickBackupSaveTarget()
      if (!picked) {
        setExportError({
          message: '当前仅桌面版可用：原生保存对话框不可用（浏览器预览里没有这条通道）。',
          detail: null,
        })
        return
      }
      if (picked.canceled || !picked.path) {
        setExportDialogNote('已取消导出，没有写入备份。')
        return
      }
      setExportDialogNote(`保存到：${picked.fileName}`)
      const result = await client.exportBackup(picked.path)
      setExportResult(result)
      onNotify(`已导出 ${result.fileName}（${formatBytes(result.bytes)}）`)
      // 回读文件本身：主进程解析刚写出的 zip（证明文件可读、manifest 计数一致）
      const readback = await inspectBackup(picked.path)
      setExportReadback(readback)
    } catch (error) {
      setExportError(describeError(error))
    } finally {
      setExportBusy(false)
    }
  }, [client, exportBusy, onNotify])

  // --- 导入：选文件 → 预览 → 确认 → 执行 → 回读 ---------------------------------------
  const runPickImport = useCallback(async () => {
    if (!client || importBusy) return
    setImportBusy(true)
    setImportError(null)
    setImportFailure(null)
    setComparison(null)
    setImportResult(null)
    setImportReadback(null)
    setImportConfirm(false)
    setImportDialogNote('')
    try {
      const picked = await pickBackupFile()
      if (!picked) {
        setImportError({
          message: '当前仅桌面版可用：原生打开对话框不可用（浏览器预览里没有这条通道）。',
          detail: null,
        })
        return
      }
      if (picked.canceled || !picked.path) {
        setImportDialogNote('已取消选择，没有导入备份。')
        return
      }
      setImportDialogNote(`已选择：${picked.fileName}`)
      const inspected = await inspectBackup(picked.path)
      if (!inspected) {
        setImportError({ message: '仅桌面版可用的备份检查通道，无法在导入前预览。', detail: null })
        return
      }
      if (!inspected.ok) {
        setImportFailure({ code: inspected.code, message: inspected.message })
        return
      }
      const [library, categories, statistics] = await Promise.all([
        client.library(),
        client.categories(),
        client.statistics().catch(() => null),
      ])
      const shelfKeys = new Set(library.entries.map((entry) => entry.id))
      const backupKeys = inspected.mangas.map((manga) => backupKeyOf(manga))
      const newMangas = backupKeys.filter((key) => !shelfKeys.has(key)).length
      const keptMangas = backupKeys.length - newMangas
      const currentCategoryNames = categories.categories.filter((category) => !category.isSystem)
      const currentSet = new Set(currentCategoryNames.map((category) => category.name))
      const newCategories = inspected.categoryNames.filter((name) => !currentSet.has(name)).length
      setComparison({
        preview: inspected,
        shelfTotal: library.total,
        backupMangaCount: inspected.counts.mangas,
        newMangas,
        keptMangas,
        currentCategoryCount: currentCategoryNames.length,
        newCategories,
        currentChapterCount: statistics ? statistics.chapterCount : null,
        currentHistoryCount: statistics ? statistics.historyEntryCount : null,
      })
    } catch (error) {
      setImportError(describeError(error))
    } finally {
      setImportBusy(false)
    }
  }, [client, importBusy])

  const runImport = useCallback(async () => {
    if (!client || !comparison || importBusy) return
    setImportBusy(true)
    setImportError(null)
    setImportConfirm(false)
    try {
      const before = await client.statistics().catch(() => null)
      const shelfBefore = await client.library().then((value) => value.total).catch(() => null)
      const result = await client.importBackup(comparison.preview.path, importMode)
      setImportResult(result)
      const after = await client.statistics().catch(() => null)
      // T65：导入成功后引擎刷书架快照；这里当场再 GET 一次，用回读值（不是「应该已经刷新」）说话。
      const shelfAfter = await client.library().then((value) => value.total).catch(() => null)
      const [categories, history] = await Promise.all([
        client.categories().catch(() => null),
        client.history(1, 1).catch(() => null),
      ])
      setImportReadback({
        before,
        after,
        shelfBefore,
        shelfAfter,
        categoryCount: categories ? categories.categories.filter((category) => !category.isSystem).length : null,
        historyTotal: history ? history.total : null,
      })
      await loadUsage()
      // 书架/分类页由 App 持有：导入后让它重取一次（服务端读前 refresh，不重启引擎）。
      onImported()
      onNotify(
        `已导入（${result.mode}）：新增 ${result.impact.totalAdded} · 覆盖 ${result.impact.totalOverwritten} · 保留 ${result.impact.totalKept}`,
      )
    } catch (error) {
      setImportError(describeError(error))
    } finally {
      setImportBusy(false)
    }
  }, [client, comparison, importBusy, importMode, loadUsage, onNotify, onImported])

  const preview = comparison ? comparison.preview : null

  return (
    <div
      className="content-column more-column utility-page"
      data-content-column
      data-view="list"
      data-storage-page
      data-storage-state={usage.kind}
      data-storage-available={usageValue ? String(usageValue.available) : ''}
      data-storage-bridge={String(bridgeAvailable)}
    >
      <header className="page-head">
        <p className="page-eyebrow">DATA &amp; STORAGE · 数据与存储</p>
        <h2 className="page-head-title">数据与存储</h2>
        <p className="page-head-sub">
          查看本机空间、清理临时图片，或导出和恢复书架备份。
        </p>
        <div className="page-head-actions">
          <button type="button" className="btn-ghost" onClick={refreshAll} data-storage-refresh>
            重新测量
          </button>
        </div>
      </header>

      {usage.kind === 'loading' && <PageLoading label="正在测量磁盘占用" endpoint="GET /api/storage/usage" />}

      {usage.kind === 'error' && (
        <PageError
          title="存储信息读取失败"
          error={usage.error}
          onRetry={() => void loadUsage()}
          hint="无法测量当前目录，请确认目录可用后重试。"
        />
      )}

      {usageValue && !usageValue.available && (
        <PageError
          title="当前环境没有可测量的数据目录"
          error={{ message: '引擎返回 available=false（503 storage_unavailable 的前置状态）。', detail: null }}
          hint="请检查数据目录是否仍然存在。"
          onRetry={() => void loadUsage()}
        />
      )}

      {usageValue && usageValue.available && (
        <>
          <section className="data-section" data-storage-usage>
            <div className="data-section-head">
              <h3>磁盘占用</h3>
              <p>
                数据目录合计包括其中的缓存、日志和下载。桌面图片缓存单独统计。
              </p>
            </div>
            <div className="stat-grid stat-grid-storage">
              <div className="stat-cell" data-storage-total>
                <span className="stat-label">数据目录合计</span>
                <span className="stat-value">{formatBytes(usageValue.totalBytes)}</span>
              </div>
              <div className="stat-cell" data-storage-cache>
                <span className="stat-label">缓存目录</span>
                <span className="stat-value">{formatBytes(usageValue.cacheBytes)}</span>
              </div>
              <div className="stat-cell" data-storage-downloads>
                <span className="stat-label">下载目录</span>
                <span className="stat-value">{formatBytes(usageValue.downloadBytes)}</span>
              </div>
              <div className="stat-cell" data-storage-logs>
                <span className="stat-label">日志目录</span>
                <span className="stat-value">{formatBytes(usageValue.logBytes)}</span>
              </div>
              <div
                className="stat-cell stat-cell-wide"
                data-storage-shell-cache
                data-shell-cache-bytes={shellCacheBytes === null ? '' : String(shellCacheBytes)}
              >
                <span className="stat-label">桌面图片缓存</span>
                <span className="stat-value">
                  {cacheInfo.kind === 'loading' && '测量中…'}
                  {cacheInfo.kind === 'missing' && '仅桌面版可用'}
                  {cacheInfo.kind === 'error' && '读取失败'}
                  {cacheInfo.kind === 'ready' &&
                    `${formatBytes(cacheInfo.info.shellCacheBytes)} · ${formatCount(cacheInfo.info.shellCacheFiles)} 个文件`}
                </span>
              </div>
            </div>
            <TechnicalDetails label="查看存储目录"><table className="data-table dir-table">
              <tbody>
                <tr data-storage-dir="data">
                  <th>数据目录</th>
                  <td><code>{usageValue.dataDirectory}</code></td>
                </tr>
                <tr data-storage-dir="logs">
                  <th>日志目录</th>
                  <td><code>{usageValue.logDirectory}</code></td>
                </tr>
                <tr data-storage-dir="downloads">
                  <th>下载目录</th>
                  <td><code>{usageValue.downloadDirectory}</code></td>
                </tr>
                <tr data-storage-dir="cache">
                  <th>缓存目录</th>
                  <td><code>{usageValue.cacheDirectory}</code></td>
                </tr>
                <tr data-storage-dir="shell-cache">
                  <th>外壳图片缓存</th>
                  <td>
                    <code>
                      {cacheInfo.kind === 'ready' ? cacheInfo.info.shellCacheDirectory : '（需要桌面外壳）'}
                    </code>
                  </td>
                </tr>
              </tbody>
            </table></TechnicalDetails>
            {combinedBytes !== null && (
              <p className="data-section-note" data-storage-combined={String(combinedBytes)}>
                合计（引擎数据目录 {formatBytes(usageValue.totalBytes)} + 外壳图片缓存{' '}
                {formatBytes(shellCacheBytes ?? 0)}）= <strong>{formatBytes(combinedBytes)}</strong>
                。
              </p>
            )}
            {cacheInfo.kind === 'error' && (
              <p className="data-section-note data-section-error">
                外壳缓存读数失败：{cacheInfo.message}
              </p>
            )}
          </section>

          <section className="data-section" data-cache-clear>
            <div className="data-section-head">
              <h3>清理缓存</h3>
              <p>
                清除缓存文件和临时图片，不会删除书架、阅读记录或已下载的章节。下次打开作品时，图片可能需要重新加载。
              </p>
            </div>
            <div className="form-row">
              <button
                type="button"
                className="btn-primary"
                data-cache-clear-run
                disabled={clearing || !bridgeAvailable}
                onClick={() => void runClearCache()}
              >
                {clearing ? '正在清理…' : '清理缓存'}
              </button>
              {!bridgeAvailable && (
                <span className="data-section-note">请在桌面应用中清理缓存。</span>
              )}
            </div>

            {clearError && (
              <div className="data-section-error" data-cache-clear-error>
              <p role="alert">缓存未能完全清理。请稍后重试。</p>
              <TechnicalDetails label="查看错误详情"><p>{clearError.message}</p>{clearError.detail && <pre>{clearError.detail}</pre>}</TechnicalDetails>
            </div>
            )}

            {clearReadback && (
              <div className="readback-block" data-cache-clear-result data-cache-readback>
                <p className="readback-line">
                  <strong>清理结果</strong>：
                  引擎缓存 {formatBytes(clearReadback.result.engine?.beforeBytes ?? 0)} →{' '}
                  {formatBytes(clearReadback.result.engine?.afterBytes ?? 0)}（释放{' '}
                  {formatBytes(clearReadback.result.engine?.freedBytes ?? 0)}，删除{' '}
                  {formatCount(clearReadback.result.engine?.removedFiles ?? 0)} 个文件）；
                  外壳图片缓存 {formatBytes(clearReadback.result.shell?.beforeBytes ?? 0)} →{' '}
                  {formatBytes(clearReadback.result.shell?.afterBytes ?? 0)}（释放{' '}
                  {formatBytes(clearReadback.result.shell?.freedBytes ?? 0)}）。
                  合计释放{' '}
                  <strong
                    data-cache-freed
                    data-cache-freed-bytes={String(
                      (clearReadback.result.engine?.freedBytes ?? 0) +
                        (clearReadback.result.shell?.freedBytes ?? 0),
                    )}
                  >
                    {formatBytes(
                      (clearReadback.result.engine?.freedBytes ?? 0) +
                        (clearReadback.result.shell?.freedBytes ?? 0),
                    )}
                  </strong>
                  。
                </p>
                <TechnicalDetails label="查看测量记录"><p className="readback-line" data-cache-readback-line>
                  GET /api/storage/usage 回读：cacheBytes {formatBytes(clearReadback.apiCacheBefore)} →{' '}
                  {formatBytes(clearReadback.apiCacheAfter)}（{formatDateTime(clearReadback.result.at ?? 0)}）。
                  {clearReadback.result.shell?.error
                    ? ` 外壳 clearCache 返回错误：${clearReadback.result.shell.error}`
                    : ''}
                </p></TechnicalDetails>
                {clearReadback.result.engine?.failed && clearReadback.result.engine.failed.length > 0 && (
                  <p className="data-section-note data-section-error">
                    引擎缓存里有 {clearReadback.result.engine.failed.length} 项没删掉（被占用）：{' '}
                    {clearReadback.result.engine.failed.join('；')}
                  </p>
                )}
              </div>
            )}
          </section>
        </>
      )}

      <section className="data-section" data-backup-export>
        <div className="data-section-head">
          <h3>导出备份</h3>
          <p>
            将书架、章节、分类、历史和偏好保存为 Shiori 备份（.zip）。建议在覆盖导入前先备份。
          </p>
        </div>
        <div className="form-row">
          <button
            type="button"
            className="btn-primary"
            data-backup-export-pick
            disabled={exportBusy || !client || !bridgeAvailable}
            onClick={() => void runExport()}
          >
            {exportBusy ? '正在导出…' : '导出到…'}
          </button>
          <span className="data-section-note" data-backup-export-dialog>
            {exportDialogNote || (bridgeAvailable ? '选择备份的保存位置。' : '请在桌面应用中选择文件。')}
          </span>
        </div>
        {exportError && (
          <div className="data-section-error" data-backup-export-error>
              <p role="alert">导出未完成。可重新选择保存位置后再试。</p>
              <TechnicalDetails label="查看错误详情"><p>{exportError.message}</p>{exportError.detail && <pre>{exportError.detail}</pre>}</TechnicalDetails>
            </div>
        )}
        {exportResult && (
          <div
            className="readback-block"
            data-backup-export-result
            data-export-bytes={String(exportResult.bytes)}
            data-export-counts={String(exportResult.counts.mangas)}
          >
            <p className="readback-line">
              已写入 <code>{exportResult.path}</code>（{formatBytes(exportResult.bytes)}）：作品{' '}
              {formatCount(exportResult.counts.mangas)} · 章节 {formatCount(exportResult.counts.chapters)} · 分类{' '}
              {formatCount(exportResult.counts.categories)} · 分类归属 {formatCount(exportResult.counts.categoryLinks)} · 历史{' '}
              {formatCount(exportResult.counts.history)} · 元数据编辑 {formatCount(exportResult.counts.metadataEdits)} · 偏好{' '}
              {formatCount(exportResult.counts.preferences)}
            </p>
            {exportReadback && exportReadback.ok && (
              <TechnicalDetails label="查看备份校验"><p className="readback-line" data-export-readback>
                回读文件（外壳解析刚写出的 zip）：format={exportReadback.format} · schemaVersion=
                {exportReadback.schemaVersion ?? '—'} · appVersion={exportReadback.appVersion ?? '—'} · 条目{' '}
                {exportReadback.entries.length} 个 · 作品 {formatCount(exportReadback.counts.mangas)} / 章节{' '}
                {formatCount(exportReadback.counts.chapters)}（与 manifest 一致）
              </p></TechnicalDetails>
            )}
            {exportReadback && !exportReadback.ok && (
              <p className="data-section-note data-section-error">
                导出文件回读失败：{exportReadback.code} · {exportReadback.message}
              </p>
            )}
          </div>
        )}
      </section>

      <section className="data-section" data-backup-import>
        <div className="data-section-head">
          <h3>导入备份（先预览，再确认）</h3>
          <p>
            可恢复 Shiori 的 .zip 或 Komikku 的 .tachibk 备份。选择文件后先预览，不会立即写入；实际新增或覆盖的数量在导入完成后显示。
          </p>
        </div>
        <div className="form-row">
          <button
            type="button"
            className="btn-ghost"
            data-backup-import-pick
            disabled={importBusy || !client || !bridgeAvailable}
            onClick={() => void runPickImport()}
          >
            {importBusy && !comparison ? '正在读取备份…' : '选择备份文件…'}
          </button>
          <span className="data-section-note" data-backup-import-dialog>
            {importDialogNote || (bridgeAvailable ? '支持 .zip 和 .tachibk 文件。' : '请在桌面应用中选择文件。')}
          </span>
        </div>

        {importError && (
          <div className="data-section-error" data-backup-import-error>
              <p role="alert">无法完成本次操作，请检查备份文件后重试。</p>
              <TechnicalDetails label="查看错误详情"><p>{importError.message}</p>{importError.detail && <pre>{importError.detail}</pre>}</TechnicalDetails>
            </div>
        )}

        {importFailure && (
          <div className="readback-block data-section-error" data-backup-import-failure data-failure-code={importFailure.code}>
            <p className="readback-line">
              无法读取这个备份文件。请选择 Shiori 的 .zip 或 Komikku 的 .tachibk 文件。
            </p>
            <TechnicalDetails label="查看文件错误"><p>{importFailure.message}</p><code>{importFailure.code}</code></TechnicalDetails>
          </div>
        )}

        {preview && comparison && (
          <div
            className="preview-block"
            data-backup-preview
            data-preview-kind={preview.kind}
            data-preview-format={preview.format}
            data-preview-bytes={String(preview.bytes)}
            data-preview-mangas={String(preview.counts.mangas)}
            data-preview-chapters={String(preview.counts.chapters)}
            data-preview-categories={String(preview.counts.categories)}
            data-preview-new-mangas={String(comparison.newMangas)}
            data-preview-kept-mangas={String(comparison.keptMangas)}
            data-preview-new-categories={String(comparison.newCategories)}
            data-preview-shelf-total={String(comparison.shelfTotal)}
          >
            <div className="preview-head">
              <h4>预览：{preview.fileName}</h4>
              <p>
                {preview.kind === 'shiori' ? 'Shiori JSON zip' : '官方 Komikku .tachibk'} ·{' '}
                {formatBytes(preview.bytes)} · {formatDateTime(Date.parse(preview.modifiedIso))}
                {preview.createdAtIso ? ` · 备份创建于 ${formatDateTime(Date.parse(preview.createdAtIso))}` : ''}
                {preview.appVersion ? ` · 来自 ${preview.appVersion}` : ''}
                {preview.kind === 'shiori' ? ` · schemaVersion ${preview.schemaVersion ?? '—'}` : ' · 无 manifest'}
              </p>
            </div>
            <table className="data-table">
              <thead>
                <tr>
                  <th>条目</th>
                  <th className="num">备份里</th>
                  <th className="num">与当前库比对</th>
                </tr>
              </thead>
              <tbody>
                <tr data-preview-row="mangas">
                  <td>作品</td>
                  <td className="num">{formatCount(preview.counts.mangas)}</td>
                  <td className="num">
                    新增 {formatCount(comparison.newMangas)} · 已在书架 {formatCount(comparison.keptMangas)}
                  </td>
                </tr>
                <tr data-preview-row="chapters">
                  <td>章节</td>
                  <td className="num">{formatCount(preview.counts.chapters)}</td>
                  <td className="num">
                    当前库 {comparison.currentChapterCount === null ? '未知' : formatCount(comparison.currentChapterCount)} 章；实际变化在导入后统计
                  </td>
                </tr>
                <tr data-preview-row="categories">
                  <td>分类</td>
                  <td className="num">{formatCount(preview.counts.categories)}</td>
                  <td className="num">
                    新增 {formatCount(comparison.newCategories)} · 当前库 {formatCount(comparison.currentCategoryCount)} 个
                  </td>
                </tr>
                <tr data-preview-row="links">
                  <td>分类归属</td>
                  <td className="num">{entityCount(preview.counts.categoryLinks)}</td>
                  <td className="num">导入后统计</td>
                </tr>
                <tr data-preview-row="history">
                  <td>历史</td>
                  <td className="num">{formatCount(preview.counts.history)}</td>
                  <td className="num">
                    当前库 {comparison.currentHistoryCount === null ? '未知' : formatCount(comparison.currentHistoryCount)} 条；实际变化在导入后统计
                  </td>
                </tr>
                <tr data-preview-row="edits">
                  <td>元数据编辑</td>
                  <td className="num">{entityCount(preview.counts.metadataEdits)}</td>
                  <td className="num">导入后统计</td>
                </tr>
                <tr data-preview-row="preferences">
                  <td>偏好</td>
                  <td className="num">{entityCount(preview.counts.preferences)}</td>
                  <td className="num">
                    {preview.kind === 'shiori' ? '合并时保留现有偏好；覆盖时用备份替换' : '官方格式不携带偏好'}
                  </td>
                </tr>
              </tbody>
            </table>
            {preview.warnings.length > 0 && (
              <ul className="preview-warnings" data-preview-warnings>
                {preview.warnings.map((warning) => (
                  <li key={warning}>{warning}</li>
                ))}
              </ul>
            )}
            <p className="data-section-note">
              预览按当前书架的 {formatCount(comparison.shelfTotal)} 部作品、{formatCount(comparison.currentCategoryCount)} 个自定义分类估算。未加入书架的作品可能影响实际新增数量。
            </p>
            <div className="form-row">
              <label className="form-field form-field-narrow">
                <span>模式</span>
                <select
                  className="text-input"
                  data-backup-import-mode
                  value={importMode}
                  onChange={(event) => {
                    setImportMode(event.target.value === 'overwrite' ? 'overwrite' : 'merge')
                    setImportConfirm(false)
                  }}
                >
                  <option value="merge">合并：保留现有，只补缺失</option>
                  <option value="overwrite">覆盖：清空现有记录，再写入备份</option>
                </select>
              </label>
              {importConfirm ? (
                <span className="confirm-inline" data-backup-import-confirm>
                  确定{importMode === 'overwrite' ? '覆盖' : '合并'}导入？
                  {importMode === 'overwrite'
                    ? `现有记录将先被清空，此操作无法撤销（当前书架 ${formatCount(comparison.shelfTotal)} 部 / 章节 ` +
                      `${comparison.currentChapterCount === null ? '未知' : formatCount(comparison.currentChapterCount)} / 历史 ` +
                      `${comparison.currentHistoryCount === null ? '未知' : formatCount(comparison.currentHistoryCount)} / 分类 ` +
                      `${formatCount(comparison.currentCategoryCount)}），再写入备份 ${formatCount(comparison.backupMangaCount)} 部。`
                    : `将新增 ${formatCount(comparison.newMangas)} 部作品、保留 ${formatCount(comparison.keptMangas)} 部已在书架的。`}
                  <button type="button" className="btn-primary" data-backup-import-run disabled={importBusy} onClick={() => void runImport()}>
                    {importBusy ? '导入中…' : '确认导入'}
                  </button>
                  <button type="button" className="btn-ghost" onClick={() => setImportConfirm(false)}>
                    取消
                  </button>
                </span>
              ) : (
                <button
                  type="button"
                  className="btn-primary"
                  data-backup-import-arm
                  disabled={importBusy}
                  onClick={() => setImportConfirm(true)}
                >
                  导入…
                </button>
              )}
            </div>
          </div>
        )}

        {importResult && (
          <div
            className="readback-block"
            data-backup-import-result
            data-import-mode={importResult.mode}
            data-import-added={String(importResult.impact.totalAdded)}
            data-import-overwritten={String(importResult.impact.totalOverwritten)}
            data-import-kept={String(importResult.impact.totalKept)}
            data-import-duration={String(importResult.durationMillis)}
          >
            <p className="readback-line">
              {importResult.mode === 'overwrite' ? '覆盖' : '合并'}导入完成：新增{' '}
              <strong data-import-added-text>{formatCount(importResult.impact.totalAdded)}</strong> · 覆盖{' '}
              {formatCount(importResult.impact.totalOverwritten)} · 保留 {formatCount(importResult.impact.totalKept)}
            </p>
            <TechnicalDetails label="查看导入明细"><p className="readback-line">
              各项明细（新增 / 覆盖 / 保留）：作品{' '}
              {formatCount(importResult.impact.mangas.added)} /{' '}
              {formatCount(importResult.impact.mangas.overwritten)} /{' '}
              {formatCount(importResult.impact.mangas.kept)} · 章节{' '}
              {formatCount(importResult.impact.chapters.added)} /{' '}
              {formatCount(importResult.impact.chapters.overwritten)} /{' '}
              {formatCount(importResult.impact.chapters.kept)} · 分类{' '}
              {formatCount(importResult.impact.categories.added)} /{' '}
              {formatCount(importResult.impact.categories.overwritten)} /{' '}
              {formatCount(importResult.impact.categories.kept)} · 分类归属{' '}
              {formatCount(importResult.impact.categoryLinks.added)} /{' '}
              {formatCount(importResult.impact.categoryLinks.overwritten)} /{' '}
              {formatCount(importResult.impact.categoryLinks.kept)} · 历史{' '}
              {formatCount(importResult.impact.history.added)} /{' '}
              {formatCount(importResult.impact.history.overwritten)} /{' '}
              {formatCount(importResult.impact.history.kept)}
            </p>
            {importReadback && (
              <div data-backup-import-readback>
                <p className="readback-line" data-import-shelf-readback>
                  GET /api/statistics 回读：书架作品{' '}
                  {importReadback.before ? formatCount(importReadback.before.libraryMangaCount) : '读取失败'} →{' '}
                  <strong>{importReadback.after ? formatCount(importReadback.after.libraryMangaCount) : '读取失败'}</strong>{' '}
                  · 章节 {importReadback.before ? formatCount(importReadback.before.chapterCount) : '—'} →{' '}
                  {importReadback.after ? formatCount(importReadback.after.chapterCount) : '—'} · 历史{' '}
                  {importReadback.before ? formatCount(importReadback.before.historyEntryCount) : '—'} →{' '}
                  {importReadback.after ? formatCount(importReadback.after.historyEntryCount) : '—'} · 阅读时长{' '}
                  {importReadback.after ? formatCount(importReadback.after.readDurationMillis) : '—'} ms
                </p>
                <p className="readback-line" data-import-taxonomy-readback>
                  GET /api/categories 回读：{importReadback.categoryCount === null ? '读取失败' : `${formatCount(importReadback.categoryCount)} 个用户分类`} ·{' '}
                  GET /api/history 回读：{importReadback.historyTotal === null ? '读取失败' : `${formatCount(importReadback.historyTotal)} 条`}
                </p>
                <p
                  className="readback-line"
                  data-import-library-readback
                  data-import-library-before={importReadback.shelfBefore === null ? '' : String(importReadback.shelfBefore)}
                  data-import-library-after={importReadback.shelfAfter === null ? '' : String(importReadback.shelfAfter)}
                >
                  导入成功后当场 GET /api/library 回读：书架{' '}
                  {importReadback.shelfBefore === null ? '读取失败' : `${formatCount(importReadback.shelfBefore)} 部`} →{' '}
                  <strong>
                    {importReadback.shelfAfter === null ? '读取失败' : `${formatCount(importReadback.shelfAfter)} 部`}
                  </strong>
                  。
                </p>
                {importReadback.before && importReadback.after && (
                  <p className="readback-line" data-import-shelf-delta={
                    String(importReadback.after.libraryMangaCount - importReadback.before.libraryMangaCount)
                  }>
                    书架作品变化：{formatCount(importReadback.after.libraryMangaCount - importReadback.before.libraryMangaCount)} 部（
                    {formatCount(importReadback.before.libraryMangaCount)} →{' '}
                    {formatCount(importReadback.after.libraryMangaCount)}）；章节变化{' '}
                    {formatCount(importReadback.after.chapterCount - importReadback.before.chapterCount)}（
                    {formatCount(importReadback.before.chapterCount)} → {formatCount(importReadback.after.chapterCount)}）。
                  </p>
                )}
                <p className="data-section-note" data-import-shelf-note>
                  导入成功后书架会自动刷新。
                </p>
              </div>
            )}</TechnicalDetails>
          </div>
        )}
      </section>

      <section className="data-section" data-storage-notes>
        <div className="data-section-head">
          <h3>备份范围</h3>
          <p>备份保存阅读数据，不包含封面缓存和下载的图片文件。</p>
        </div>
      </section>
    </div>
  )
}

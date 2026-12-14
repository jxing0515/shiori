import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import type { WireRepositoryExtension } from '../lib/engine'
import type { EngineInfo } from '../types'
import { createEngineClient } from '../lib/engine'
import type {
  EngineClient,
  SourceSummary,
  WireExtension,
  WireExtensionInstallResponse,
  WireExtensionUninstallResponse,
  WireExtensionsResponse,
} from '../lib/engine'
import { describeError } from '../lib/state'
import type { ErrorText } from '../lib/state'
import { pickExtensionPackage } from '../lib/shell'
import { PageEmpty, PageError, PageLoading, TechnicalDetails } from './PageStates'
import { RepositorySection } from './RepositorySection'
import { SourcePreferenceEditor } from './SourcePreferenceEditor'
import { languageLabel } from '../lib/format'
import { Icon } from './Icon'

interface ExtensionsPageProps {
  info: EngineInfo | null
  onNotify: (text: string) => void
}

interface Inventory {
  extensions: WireExtensionsResponse
  sources: SourceSummary[]
}

type ListState =
  | { kind: 'loading' }
  | { kind: 'ready'; inventory: Inventory; loadedAt: number }
  | { kind: 'error'; error: ErrorText }

/** 每个可配置扩展只读第一个源的设置界面，用来做「扩展设置读取诊断」——不做 22 次全量读。 */
interface PreferenceDiagnostic {
  packageName: string
  sourceId: string
  sourceName: string
  supported: boolean
  readOnlyReason: string | null
  diagnostics: string[]
}

type PreferenceDiagnosticState =
  | { kind: 'idle' }
  | { kind: 'running' }
  | { kind: 'ready'; rows: PreferenceDiagnostic[] }

interface PreferencePanel {
  packageName: string
  sourceId: string | null
}

function pad(value: number): string {
  return String(value).padStart(2, '0')
}

/** 回读条上的时刻（本地时间，秒级）：证明「回读发生在写入之后」。 */
function stamp(): string {
  const now = new Date()
  return `${pad(now.getHours())}:${pad(now.getMinutes())}:${pad(now.getSeconds())}`
}

/** 扩展行优先显示扩展名，其次是第一个来源的名称；都缺失时才使用包名。 */
function extensionTitle(extension: WireExtension): string {
  return extension.displayName?.trim() || extension.sourceNames.find((name) => name.trim()) || extension.packageName
}

function extensionNameNote(extension: WireExtension): string | null {
  if (extension.displayName?.trim()) return null
  return extension.sourceNames.some((name) => name.trim()) ? '未提供扩展名称，列表使用第一个来源的名称' : '未提供扩展名称'
}

/** 版本徽标：宿主的 versionName 有的带 v（v1.6.76）、有的不带（1.4.54），不要长得像 vv1.6.76。 */
function versionLabel(versionName: string): string {
  return versionName.startsWith('v') || versionName.startsWith('V') ? versionName : `v${versionName}`
}

/** 源名可能有重复（同扩展的多个源同名），计数用 sourceIds，显示用去重后的名字。 */
function sourceLabel(extension: WireExtension): string {
  const unique = [...new Set(extension.sourceNames)]
  if (unique.length === 0) return '（宿主没有报告源名）'
  const more = extension.sourceIds.length > unique.length ? ` 等 ${extension.sourceIds.length} 个源` : ''
  return `${unique.join('、')}${more}`
}

async function readInventory(client: EngineClient): Promise<Inventory> {
  const [extensions, sources] = await Promise.all([client.extensions(), client.sources()])
  return { extensions, sources }
}

/**
 * 扩展设置读取诊断：对每个「声明可配置」的扩展读一次第一个源的设置界面。
 * 宿主报告 `supported=false` 时 `readOnlyReason` 就是原因（例如 Komga 的 VerifyError），
 * `diagnostics` 是宿主自己给的行。请求失败的扩展也如实记一行。
 */
async function readPreferenceDiagnostics(
  client: EngineClient,
  extensions: WireExtension[],
): Promise<PreferenceDiagnostic[]> {
  const targets = extensions
    .filter((extension) => extension.isConfigurable && extension.sourceIds.length > 0)
    .map((extension) => ({ extension, sourceId: extension.sourceIds[0] }))
  return Promise.all(
    targets.map(async ({ extension, sourceId }) => {
      try {
        const screen = await client.extensionPreferences(sourceId)
        return {
          packageName: extension.packageName,
          sourceId,
          sourceName: screen.sourceName || extension.sourceNames[0] || `源 ${sourceId}`,
          supported: screen.supported,
          readOnlyReason: screen.readOnlyReason,
          diagnostics: screen.diagnostics,
        }
      } catch (error) {
        const described = describeError(error)
        return {
          packageName: extension.packageName,
          sourceId,
          sourceName: extension.sourceNames[0] || `源 ${sourceId}`,
          supported: false,
          readOnlyReason: `${described.message}${described.detail ? `（${described.detail}）` : ''}`,
          diagnostics: [],
        }
      }
    }),
  )
}

/**
 * 扩展管理页（T60）：清单 / 安装 / 卸载 / 扩展设置 / 诊断。
 *
 * 数据来源全部是真实端点：
 *  - `GET /api/extensions`（宿主实时清单：包名/版本/语言/源/loaded/loadError）；
 *  - `GET /api/sources`（引擎实际列出的源，用来交叉核对源数）；
 *  - `POST /api/extensions/install`（路径来自**原生文件对话框**的返回值）；
 *  - `DELETE /api/extensions/{packageName}`；
 *  - `GET|PUT /api/extensions/preferences`（扩展自己的设置界面，PUT 后重新 GET 回读）。
 *
 * 诊断区不调用不存在的端点：引擎还没有 `/api/diagnostics`（T57 §6 #7），所以
 * 「加载失败」读的是 `/api/extensions` 每行的 `loaded`/`loadError`（宿主真实错误原文），
 * 「扩展设置读取失败」读的是 `/api/extensions/preferences` 的 `readOnlyReason`/`diagnostics`。
 * 每次写操作之后都重新 GET `/api/extensions` 与 `/api/sources`，页面底部回读条写的是回读事实。
 */
export function ExtensionsPage({ info, onNotify }: ExtensionsPageProps) {
  const client = useMemo(() => (info ? createEngineClient(info) : null), [info])
  const [state, setState] = useState<ListState>({ kind: 'loading' })
  const [readback, setReadback] = useState<string | null>(null)
  const [preferenceDiagnostics, setPreferenceDiagnostics] = useState<PreferenceDiagnosticState>({
    kind: 'idle',
  })
  const [dialogNote, setDialogNote] = useState<string | null>(null)
  const [installBusy, setInstallBusy] = useState(false)
  const [installResult, setInstallResult] = useState<WireExtensionInstallResponse | null>(null)
  const [installError, setInstallError] = useState<ErrorText | null>(null)
  const [manualPath, setManualPath] = useState('')
  const [uninstallTarget, setUninstallTarget] = useState<string | null>(null)
  const [uninstallBusy, setUninstallBusy] = useState<string | null>(null)
  const [uninstallResult, setUninstallResult] = useState<WireExtensionUninstallResponse | null>(null)
  const [preferencePanel, setPreferencePanel] = useState<PreferencePanel | null>(null)
  const [repoUrl, setRepoUrl] = useState('')
  const [repoState, setRepoState] = useState<
    | { kind: 'idle' }
    | { kind: 'loading' }
    | { kind: 'ready'; url: string; extensions: WireRepositoryExtension[] }
    | { kind: 'error'; error: ErrorText }
  >({ kind: 'idle' })
  const [repoInstalling, setRepoInstalling] = useState<string | null>(null)

  const listSeq = useRef(0)

  const loadList = useCallback(
    async (showLoading: boolean) => {
      if (!client) {
        setState({
          kind: 'error',
          error: { message: '引擎未就绪：没有 port/token 握手信息。', detail: null },
        })
        return null
      }
      const seq = ++listSeq.current
      if (showLoading) setState({ kind: 'loading' })
      try {
        const inventory = await readInventory(client)
        if (seq !== listSeq.current) return null
        setState({ kind: 'ready', inventory, loadedAt: Date.now() })
        setPreferenceDiagnostics({ kind: 'running' })
        const rows = await readPreferenceDiagnostics(client, inventory.extensions.extensions)
        if (seq === listSeq.current) setPreferenceDiagnostics({ kind: 'ready', rows })
        return inventory
      } catch (error) {
        if (seq !== listSeq.current) return null
        setState({ kind: 'error', error: describeError(error) })
        return null
      }
    },
    [client],
  )

  useEffect(() => {
    void loadList(true)
  }, [loadList])

  const loadRepository = useCallback(async () => {
    if (!client) {
      setRepoState({ kind: 'error', error: { message: '引擎未就绪。', detail: null } })
      return
    }
    setRepoState({ kind: 'loading' })
    try {
      const response = await client.extensionRepository(repoUrl.trim() || undefined)
      setRepoState({ kind: 'ready', url: response.url, extensions: response.extensions })
    } catch (error) {
      setRepoState({ kind: 'error', error: describeError(error) })
    }
  }, [client, repoUrl])

  /** 写操作后的统一回读：重新 GET `/api/extensions` 与 `/api/sources`，返回一行事实。 */
  const refreshAfterWrite = useCallback(async (): Promise<string> => {
    if (!client) return '回读失败：引擎未就绪'
    try {
      const inventory = await readInventory(client)
      setState({ kind: 'ready', inventory, loadedAt: Date.now() })
      setPreferenceDiagnostics({ kind: 'running' })
      const rows = await readPreferenceDiagnostics(client, inventory.extensions.extensions)
      setPreferenceDiagnostics({ kind: 'ready', rows })
      return `回读 GET /api/extensions ${inventory.extensions.total} 个扩展 · GET /api/sources ${inventory.sources.length} 个源`
    } catch (error) {
      const described = describeError(error)
      return `回读失败：${described.message}${described.detail ? `（${described.detail}）` : ''}`
    }
  }, [client])

  const installFromRepo = useCallback(async (entry: WireRepositoryExtension) => {
    if (!client || repoInstalling) return
    setRepoInstalling(entry.packageName)
    setInstallResult(null)
    setInstallError(null)
    try {
      const result = await client.installFromRepository(entry.apkUrl)
      setInstallResult(result)
      onNotify(result.ok
        ? `已从仓库安装 ${result.packageName ?? entry.packageName}${result.versionName ? ` ${result.versionName}` : ''}`
        : `仓库安装未完成：${result.message}`)
      if (result.ok) {
        const readbackLine = await refreshAfterWrite()
        setReadback(readbackLine)
        await loadRepository()
      }
    } catch (error) {
      setInstallError(describeError(error))
      onNotify('仓库安装失败，请查看安装错误。')
    } finally {
      setRepoInstalling(null)
    }
  }, [client, loadRepository, onNotify, refreshAfterWrite, repoInstalling])

  const runInstall = useCallback(
    async (path: string, origin: '原生对话框' | '手动路径') => {
      const target = path.trim()
      if (!client || installBusy) return
      if (!target) {
        onNotify('还没有选择扩展文件：请先点「安装扩展…」用原生对话框选 .apk/.jar')
        return
      }
      setInstallBusy(true)
      setInstallResult(null)
      setInstallError(null)
      try {
        const result = await client.installExtension(target)
        setInstallResult(result)
        const counts = await refreshAfterWrite()
        const outcome = result.ok
          ? `新增源 ${result.addedSources.length > 0 ? result.addedSources.join('、') : '（宿主未报告源名）'}` +
            `${result.previousVersionName ? ` · 升级自 ${result.previousVersionName}` : ''}`
          : `宿主拒绝：${result.code} · ${result.message}`
        setReadback(
          `${origin}安装 ${target}：POST /api/extensions/install ok=${result.ok} code=${result.code} · ` +
            `${outcome} → ${counts} · ${stamp()}`,
        )
        onNotify(
          result.ok
            ? `已安装 ${result.packageName ?? ''}${result.versionName ? ` ${result.versionName}` : ''}`
            : '未完成安装，请查看安装详情。',
        )
      } catch (error) {
        const described = describeError(error)
        setInstallError(described)
        const counts = await refreshAfterWrite()
        setReadback(
          `${origin}安装 ${target}：请求失败 ${described.message}` +
            `${described.detail ? `（${described.detail}）` : ''} → ${counts} · ${stamp()}`,
        )
        onNotify('安装失败，请查看安装错误。')
      } finally {
        setInstallBusy(false)
      }
    },
    [client, installBusy, onNotify, refreshAfterWrite],
  )

  const choosePackage = useCallback(async () => {
    if (installBusy) return
    setInstallResult(null)
    setInstallError(null)
    setDialogNote('正在选择扩展文件…')
    try {
      const picked = await pickExtensionPackage()
      if (picked === null) {
        setDialogNote(
          '无法打开文件选择窗口，请使用下方的「通过文件路径安装」。',
        )
        return
      }
      if (picked.canceled || !picked.path) {
        setDialogNote('已取消选择，未安装任何扩展。')
        setReadback(null)
        return
      }
      setDialogNote(`已选择：${picked.fileName ?? picked.path}`)
      await runInstall(picked.path, '原生对话框')
    } catch (error) {
      const described = describeError(error)
      setDialogNote(`原生文件对话框不可用：${described.message}`)
      onNotify(`原生文件对话框不可用：${described.message}`)
    }
  }, [installBusy, onNotify, runInstall])

  const runUninstall = useCallback(
    async (extension: WireExtension) => {
      if (!client || uninstallBusy) return
      setUninstallBusy(extension.packageName)
      setUninstallResult(null)
      try {
        const result = await client.uninstallExtension(extension.packageName)
        setUninstallResult(result)
        const counts = await refreshAfterWrite()
        const outcome = result.ok
          ? `移除源 ${result.removedSources.length > 0 ? result.removedSources.join('、') : '（宿主未报告源名）'}`
          : `宿主拒绝：${result.code} · ${result.message}`
        setReadback(
          `卸载 ${extensionTitle(extension)}（${extension.packageName}）：` +
            `DELETE /api/extensions/${extension.packageName} ok=${result.ok} code=${result.code} · ` +
            `${outcome} → ${counts} · ${stamp()}`,
        )
        setUninstallTarget(null)
        onNotify(
          result.ok
            ? `已卸载 ${extensionTitle(extension)}`
            : '未完成卸载，请查看操作记录。',
        )
      } catch (error) {
        const described = describeError(error)
        const counts = await refreshAfterWrite()
        setReadback(
          `卸载 ${extensionTitle(extension)}（${extension.packageName}）：请求失败 ${described.message}` +
            `${described.detail ? `（${described.detail}）` : ''} → ${counts} · ${stamp()}`,
        )
        onNotify('卸载失败，详情见操作记录。')
      } finally {
        setUninstallBusy(null)
      }
    },
    [client, onNotify, refreshAfterWrite, uninstallBusy],
  )

  const inventory = state.kind === 'ready' ? state.inventory : null
  const extensions = inventory?.extensions.extensions ?? []
  const sources = inventory?.sources ?? []
  const declaredSources = extensions.reduce((sum, extension) => sum + extension.sourceIds.length, 0)
  const uniqueDeclared = new Set(extensions.flatMap((extension) => extension.sourceIds)).size
  const duplicates = useMemo(() => {
    const byId = new Map<string, string[]>()
    for (const extension of extensions) {
      for (const id of extension.sourceIds) {
        const owners = byId.get(id) ?? []
        owners.push(extension.packageName)
        byId.set(id, owners)
      }
    }
    return [...byId.entries()]
      .filter(([, owners]) => owners.length > 1)
      .map(([id, owners]) => ({ id, owners }))
  }, [extensions])
  const failedExtensions = extensions.filter((extension) => !extension.loaded || extension.loadError)
  const emptySourceExtensions = extensions.filter(
    (extension) => extension.loaded && extension.sourceIds.length === 0 && !extension.loadError,
  )
  const preferenceFailures =
    preferenceDiagnostics.kind === 'ready'
      ? preferenceDiagnostics.rows.filter(
          (row) => !row.supported || row.readOnlyReason || row.diagnostics.length > 0,
        )
      : []

  return (
    <div
      className="content-column more-column utility-page"
      data-content-column
      data-view="list"
      data-extensions-page
      data-extensions-state={state.kind}
      data-extensions-count={inventory ? inventory.extensions.total : ''}
      data-extensions-sources={inventory ? sources.length : ''}
      data-extensions-declared-sources={inventory ? declaredSources : ''}
      data-extensions-readback={readback ?? ''}
    >
      <header className="page-head">
        <p className="page-eyebrow">EXTENSIONS · 扩展</p>
        <h2 className="page-head-title">扩展</h2>
        <p className="page-head-sub">
          从本地安装扩展，然后在列表中配置它提供的来源。只安装你信任的 .apk 或 .jar 文件。
        </p>
        <div className="page-head-actions">
          <button type="button" className="btn-ghost" onClick={() => void loadList(true)} data-extensions-refresh>
            刷新列表
          </button>
          <button
            type="button"
            className="btn-primary"
            disabled={installBusy}
            onClick={() => void choosePackage()}
            data-extensions-install-pick
          >
            {installBusy ? '正在安装…' : '安装扩展…'}
          </button>
          {inventory ? (
            <span className="check-result">
              {inventory.extensions.total} 个扩展 · {sources.length} 个源
            </span>
          ) : null}
        </div>
      </header>

      {/* T87: 多仓库管理（添加 / 停用 / 删除 / 合并目录）；单地址读取是页尾的一次性工具。 */}
      <RepositorySection client={client} onNotify={onNotify} onInstalled={refreshAfterWrite} />

      {state.kind === 'loading' && (
        <PageLoading label="正在读取扩展清单" endpoint="GET /api/extensions + GET /api/sources" />
      )}

      {state.kind === 'error' && (
        <PageError
          title="扩展清单读取失败"
          error={state.error}
          onRetry={() => void loadList(true)}
          hint="没能读取已安装的扩展，请重试。"
        />
      )}

      {readback ? (
        <TechnicalDetails label="查看操作记录"><p className="data-strip ext-readback" data-extensions-readback-line>
          {readback}
        </p></TechnicalDetails>
      ) : null}

      {dialogNote ? (
        <p className="data-strip" data-extensions-dialog-note>
          {dialogNote}
        </p>
      ) : null}

      {installError ? (
        <div className="data-section-error" data-install-error>
          <p role="alert">安装失败。请检查文件后重新选择。</p>
          <TechnicalDetails label="查看安装错误"><p>{installError.message}</p>{installError.detail && <pre>{installError.detail}</pre>}</TechnicalDetails>
        </div>
      ) : null}

      {installResult ? (
        <div className={installResult.ok ? 'data-strip' : 'data-strip is-warn'} data-install-result data-install-code={installResult.code}>
          <span role="status">{installResult.ok ? `已安装，新增 ${installResult.addedSources.length} 个来源。`
            : installResult.code === 'ALREADY_INSTALLED' ? '已安装相同版本，无需重复安装。'
            : installResult.code === 'DOWNGRADE_REJECTED' ? '所选版本较旧，已保留当前版本。' : '未能安装该文件。请核对格式与版本。'}</span>
          <TechnicalDetails label="查看安装详情"><p>{installResult.message}</p><code>{installResult.code}</code></TechnicalDetails>
        </div>
      ) : null}

      {inventory && inventory.extensions.extensions.length === 0 && (
        <PageEmpty icon="extensions" title="还没有安装扩展">
          <p>
            {info?.host === 'fixture' ? '演示模式不支持安装扩展。' : '选择「安装扩展…」，打开本地的 .apk 或 .jar 文件。'}
          </p>
          {inventory.extensions.directory ? (
            <p className="page-state-hint">
              扩展目录：<code>{inventory.extensions.directory}</code>
            </p>
          ) : null}
        </PageEmpty>
      )}

      {inventory && inventory.extensions.extensions.length > 0 && (
        <>
          <TechnicalDetails label="查看安装位置"><p className="data-strip" data-extensions-directory>
            扩展目录 <code>{inventory.extensions.directory || '（宿主未报告）'}</code> · 读取于{' '}
            {new Date(state.kind === 'ready' ? state.loadedAt : Date.now()).toLocaleTimeString('zh-CN', {
              hour12: false,
            })}
            {declaredSources !== uniqueDeclared
              ? ` · 扩展声明 ${declaredSources} 条 → 唯一 ${uniqueDeclared} 个（跨 jar 重复 ${declaredSources - uniqueDeclared}）`
              : ''}
          </p></TechnicalDetails>
          <div className="data-rows">
            {extensions.map((extension) => {
              const settingsOpen = preferencePanel?.packageName === extension.packageName
              const confirming = uninstallTarget === extension.packageName
              return (
                <div
                  className={extension.loadError ? 'ext-row is-broken' : 'ext-row'}
                  key={extension.packageName}
                  data-extension-row
                  data-extension-package={extension.packageName}
                  data-extension-version={extension.versionName}
                  data-extension-lang={extension.lang ?? ''}
                  data-extension-loaded={String(extension.loaded)}
                  data-extension-sources={extension.sourceIds.length}
                >
                  <span className="ext-mark" aria-hidden="true">
                    <Icon name="extensions" size={18} />
                  </span>
                  <div className="ext-main">
                    <p className="ext-title">
                      {extensionTitle(extension)}
                      <span className="chip">{versionLabel(extension.versionName)}</span>
                      <span className="chip">{languageLabel(extension.lang)}</span>
                      <span className="chip">{extension.sourceIds.length} 个源</span>
                      {extension.isConfigurable ? <span className="chip">可配置</span> : null}
                      <span className={extension.loaded ? 'chip chip-ok' : 'chip chip-warn'}>
                        {extension.loaded ? '已加载' : '加载失败'}
                      </span>
                    </p>
                    <TechnicalDetails label="扩展文件信息"><p className="ext-sub">
                      <code>{extension.packageName}</code> · {extension.fileName}
                      {extensionNameNote(extension) ? ` · ${extensionNameNote(extension)}` : ''}
                    </p></TechnicalDetails>
                    <p className="ext-sources">提供的源：{sourceLabel(extension)}</p>
                    {extension.loadError ? (
                      <TechnicalDetails label="查看加载错误"><pre className="ext-error" data-extension-error>{extension.loadError}</pre></TechnicalDetails>
                    ) : null}

                    <div className="ext-actions">
                      {extension.isConfigurable && extension.sourceIds.length > 0 ? (
                        <button
                          type="button"
                          className="btn-ghost"
                          data-extension-settings={extension.packageName}
                          aria-expanded={settingsOpen}
                          onClick={() => setPreferencePanel(settingsOpen ? null : { packageName: extension.packageName, sourceId: extension.sourceIds[0] ?? null })}
                        >
                          {settingsOpen ? '收起设置' : '扩展设置…'}
                        </button>
                      ) : (
                        <span className="ext-action-note">无需配置</span>
                      )}
                      {confirming ? (
                        <span className="confirm-inline" data-extension-uninstall-confirm>
                          确认卸载 {extensionTitle(extension)}？会删除 {extension.fileName}
                          {extension.sourceIds.length > 0
                            ? `，并让 ${extension.sourceIds.length} 个源从清单消失`
                            : ''}
                          。
                          <button
                            type="button"
                            className="btn-primary"
                            disabled={uninstallBusy !== null}
                            data-extension-uninstall-run={extension.packageName}
                            onClick={() => void runUninstall(extension)}
                          >
                            {uninstallBusy === extension.packageName ? '卸载中…' : '确认卸载'}
                          </button>
                          <button
                            type="button"
                            className="btn-ghost"
                            disabled={uninstallBusy !== null}
                            onClick={() => setUninstallTarget(null)}
                          >
                            取消
                          </button>
                        </span>
                      ) : (
                        <button
                          type="button"
                          className="btn-ghost"
                          data-extension-uninstall={extension.packageName}
                          onClick={() => {
                            setUninstallTarget(extension.packageName)
                            setUninstallResult(null)
                          }}
                        >
                          卸载…
                        </button>
                      )}
                    </div>

                    {uninstallResult && uninstallResult.packageName === extension.packageName ? (
                      <p
                        className={uninstallResult.ok ? 'ext-action-note' : 'ext-error'}
                        data-extension-uninstall-result
                      >
                        {uninstallResult.ok
                          ? `已卸载：${uninstallResult.message}`
                          : `未卸载：${uninstallResult.code} · ${uninstallResult.message}`}
                      </p>
                    ) : null}

                    {settingsOpen ? (
                      <div className="ext-settings" data-ext-settings={extension.packageName}>
                        <p className="ext-settings-note">
                          每个来源的设置独立保存。请先选择要配置的来源。
                        </p>
                        {extension.sourceIds.length > 1 ? (
                          <div className="ext-settings-sources" data-ext-settings-sources>
                            {extension.sourceIds.map((sourceId, index) => (
                              <button
                                type="button"
                                key={sourceId}
                                className={
                                  preferencePanel?.sourceId === sourceId
                                    ? 'btn-ghost is-active'
                                    : 'btn-ghost'
                                }
                                data-ext-pref-source={sourceId}
                                aria-pressed={preferencePanel?.sourceId === sourceId}
                                onClick={() => setPreferencePanel({ packageName: extension.packageName, sourceId })}
                              >
                                {extension.sourceNames[index] ?? `源 ${index + 1}`}
                                {extension.sourceNames.filter((name) => name === extension.sourceNames[index]).length > 1
                                  ? ` #${index + 1}`
                                  : ''}
                              </button>
                            ))}
                          </div>
                        ) : null}

                        {preferencePanel?.sourceId === null ? (
                          <p className="ext-action-note">这个扩展目前没有可以配置的来源。</p>
                        ) : null}

                        {preferencePanel?.sourceId && (
                          <SourcePreferenceEditor key={preferencePanel.sourceId} client={client}
                            sourceId={preferencePanel.sourceId} onNotify={onNotify} />
                        )}
                      </div>
                    ) : null}
                  </div>
                </div>
              )
            })}
          </div>
        </>
      )}

      {inventory ? (
        <section className="data-section" data-extensions-diagnostics>
          <TechnicalDetails label={`扩展诊断${failedExtensions.length ? ` · ${failedExtensions.length} 个加载失败` : ''}`}>

          <p
            className={failedExtensions.length === 0 ? 'ext-diag-summary is-ok' : 'ext-diag-summary is-bad'}
            data-ext-diag-summary
            data-ext-diag-failures={failedExtensions.length}
          >
            {failedExtensions.length === 0
              ? '无加载失败'
              : `${failedExtensions.length} 个扩展加载失败`}
          </p>

          {failedExtensions.length > 0 ? (
            <ul className="ext-diag-list" data-ext-diag-failure-list>
              {failedExtensions.map((extension) => (
                <li key={`failure-${extension.packageName}`} data-ext-diag-failure={extension.packageName}>
                  <strong>{extensionTitle(extension)}</strong>（<code>{extension.packageName}</code> ·{' '}
                  {extension.fileName}）
                  <pre className="ext-diag-detail">{extension.loadError ?? '宿主没有给出错误原文（loaded=false）'}</pre>
                </li>
              ))}
            </ul>
          ) : null}

          {emptySourceExtensions.length > 0 ? (
            <ul className="ext-diag-list" data-ext-diag-empty-list>
              {emptySourceExtensions.map((extension) => (
                <li key={`empty-${extension.packageName}`} data-ext-diag-empty={extension.packageName}>
                  <strong>{extensionTitle(extension)}</strong> 已加载但没有提供任何源（
                  <code>{extension.fileName}</code>）
                </li>
              ))}
            </ul>
          ) : null}

          <dl className="ext-diag-facts">
            <dt>源数核对</dt>
            <dd>
              <code>GET /api/sources</code> 返回 {sources.length} 个已列出的源；扩展声明{' '}
              {declaredSources} 条 → 唯一 {uniqueDeclared} 个
              {declaredSources > uniqueDeclared
                ? `（${declaredSources - uniqueDeclared} 条跨 jar 重复，引擎按 source id 去重）`
                : ''}
            </dd>
            <dt>跨 jar 重复</dt>
            <dd data-ext-diag-duplicates={duplicates.length}>
              {duplicates.length === 0
                ? '无'
                : duplicates
                    .map((entry) => `source ${entry.id} 同时被 ${entry.owners.join(' 与 ')} 声明`)
                    .join('；')}
            </dd>
            <dt>扩展设置读取</dt>
            <dd data-ext-diag-pref-state={preferenceDiagnostics.kind}>
              {preferenceDiagnostics.kind === 'running'
                ? '正在读取每个可配置扩展的设置界面…'
                : preferenceDiagnostics.kind === 'ready'
                  ? preferenceFailures.length === 0
                    ? `${preferenceDiagnostics.rows.length} 个可配置扩展的首个实例未报告设置读取错误`
                    : `${preferenceFailures.length} 个扩展的首个实例报告设置诊断（原因见下）`
                  : '尚未读取'}
            </dd>
          </dl>

          {preferenceFailures.length > 0 ? (
            <ul className="ext-diag-list" data-ext-diag-pref-list>
              {preferenceFailures.map((row) => (
                <li key={`pref-diag-${row.packageName}-${row.sourceId}`} data-ext-diag-pref={row.sourceId}>
                  <strong>{row.sourceName || row.packageName}</strong>（<code>{row.packageName}</code> · source{' '}
                  {row.sourceId}）：设置界面不可用
                  {row.readOnlyReason ? (
                    <details className="ext-diag-details">
                      <summary>宿主给的原因</summary>
                      <pre className="ext-diag-detail">{row.readOnlyReason}</pre>
                    </details>
                  ) : null}
                  {row.diagnostics.length > 0 ? (
                    <ul className="ext-diag-list">
                      {row.diagnostics.map((line, index) => (
                        <li key={`diagnostic-${index}`}>{line}</li>
                      ))}
                    </ul>
                  ) : null}
                </li>
              ))}
            </ul>
          ) : null}
          </TechnicalDetails>
        </section>
      ) : null}

      <section className="data-section" data-extensions-manual>
        <div className="data-section-head">
          <h3>通过文件路径安装</h3>
          <p>无法打开文件选择窗口时，可在这里输入本机扩展文件的完整路径。</p>
        </div>
        <div className="form-row">
          <label className="form-field">
            <span>扩展文件路径</span>
            <input
              className="text-input"
              type="text"
              value={manualPath}
              spellCheck={false}
              placeholder="绝对路径，例如 C:\extensions\tachiyomi-zh.example-v1.0.0.jar"
              data-extensions-manual-path
              onChange={(event) => setManualPath(event.target.value)}
            />
          </label>
          <button
            type="button"
            className="btn-ghost"
            disabled={installBusy || manualPath.trim().length === 0}
            data-extensions-manual-run
            onClick={() => void runInstall(manualPath, '手动路径')}
          >
            {installBusy ? '正在安装…' : '安装这个文件'}
          </button>
        </div>
        <p className="data-section-note">
          仅接受 .apk 或 .jar 文件。新版本会替换已安装的旧版本。
        </p>
      </section>

      {/* T76 的一次性读取：保留端点与 data-*，视觉上收成页尾的一行，不再和仓库管理抢注意力。 */}
      <section className="ext-repository is-compact" data-extensions-repository data-repository-state={repoState.kind}>
        <div className="ext-repository-compact-head">
          <h3 className="ext-repository-title">直接读取索引地址</h3>
          <p className="ext-sub">
            不保存到仓库列表。支持 <code>index.min.json</code>、<code>repo.json</code>、<code>index.pb</code>，
            留空读取 Keiyoushi。
          </p>
        </div>
        <div className="ext-repository-compact-form">
          <input className="text-input" type="url" data-repository-url
            value={repoUrl} onChange={(event) => setRepoUrl(event.target.value)}
            placeholder="https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.min.json"
            aria-label="扩展仓库索引地址" spellCheck={false} />
          <button type="button" className="btn-ghost" data-action="repository-load"
            disabled={repoState.kind === 'loading'} onClick={() => void loadRepository()}>
            {repoState.kind === 'loading' ? '正在读取…' : '读取仓库'}
          </button>
        </div>
        {repoState.kind === 'error' && (
          <p className="source-error-detail" role="alert" data-repository-error>{repoState.error.message}</p>
        )}
        {repoState.kind === 'ready' && (
          <div className="ext-repository-list" data-repository-count={repoState.extensions.length}>
            <p className="data-strip">
              {repoState.extensions.length} 个扩展 · 来源 {repoState.url}
            </p>
            {repoState.extensions.map((extension) => (
              <div className="ext-repository-row" key={extension.packageName}
                data-repository-entry={extension.packageName}>
                <div className="ext-main">
                  <p className="ext-title">{extension.name} <span className="ext-version">{extension.versionName}</span></p>
                  <p className="ext-sub">{extension.packageName} · {languageLabel(extension.lang)}
                    {extension.installedVersion ? ` · 已安装 ${extension.installedVersion}` : ''}</p>
                </div>
                <button type="button" className="btn-primary"
                  data-action="repository-install" data-package={extension.packageName}
                  disabled={repoInstalling !== null}
                  onClick={() => void installFromRepo(extension)}>
                  {repoInstalling === extension.packageName ? '正在安装…' : extension.installedVersion ? '重新安装' : '安装'}
                </button>
              </div>
            ))}
          </div>
        )}
      </section>

      <p className="page-footnote">
        扩展由第三方维护：应用内只负责下载与安装，不评测来源是否可用；安装前请自行确认信任。
      </p>
    </div>
  )
}

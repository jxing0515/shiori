import { useCallback, useEffect, useMemo, useState } from 'react'
import type {
  EngineClient,
  WireRepositoriesExtensionsResponse,
  WireRepositoryExtension,
  WireRepositoryStore,
  WireRepositoryStoreExtensions,
} from '../lib/engine'
import { describeError } from '../lib/state'
import type { ErrorText } from '../lib/state'
import { TechnicalDetails } from './PageStates'
import { languageLabel } from '../lib/format'

interface RepositorySectionProps {
  client: EngineClient | null
  onNotify: (text: string) => void
  /** Re-reads the installed extensions + sources after a successful install. */
  onInstalled: () => Promise<string>
}

/** The index the upstream project documents for Keiyoushi; same default as T76. */
const DEFAULT_REPOSITORY_URL =
  'https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.min.json'

/**
 * Only the first N matching rows are rendered: Keiyoushi's catalogue is 17xx entries and React
 * would otherwise mount every row. The filter is client-side over the full store response.
 */
const MAX_VISIBLE_ENTRIES = 200

function busyKey(storeUrl: string, packageName: string): string {
  return `${storeUrl}#${packageName}`
}

function matches(entry: WireRepositoryExtension, filter: string): boolean {
  if (!filter) return true
  const needle = filter.toLowerCase()
  return (
    entry.name.toLowerCase().includes(needle) ||
    entry.packageName.toLowerCase().includes(needle) ||
    entry.lang.toLowerCase().includes(needle)
  )
}

function storeLabel(store: WireRepositoryStore): string {
  return store.name.trim() || store.indexUrl
}

function storeVisibleError(store: WireRepositoryStoreExtensions): string | null {
  if (store.skipped) return null
  if (store.error) return `${store.errorCode ?? 'repository_error'}：${store.error}`
  return null
}

/**
 * T87: 扩展仓库管理（对齐上游「设置 → 浏览 → 扩展仓库」的行为）。
 *
 * Upstream keeps a list of repositories (add / enable-disable / delete) and browses the union of
 * the enabled ones; this section does the same and shows every store's own failure instead of
 * hiding it behind an empty list. The engine owns validation, persistence and the index formats
 * (`index.pb`, `index.min.json` → `repo.json` → `index_v2`, modern JSON).
 *
 * A first-time profile has no repository: the empty state offers the documented Keiyoushi index
 * instead of silently adding a third-party source.
 */
export function RepositorySection({ client, onNotify, onInstalled }: RepositorySectionProps) {
  const [stores, setStores] = useState<WireRepositoryStore[] | null>(null)
  const [storesError, setStoresError] = useState<ErrorText | null>(null)
  const [catalog, setCatalog] = useState<WireRepositoriesExtensionsResponse | null>(null)
  const [catalogError, setCatalogError] = useState<ErrorText | null>(null)
  const [catalogLoading, setCatalogLoading] = useState(false)
  const [busy, setBusy] = useState<string | null>(null)
  const [addUrl, setAddUrl] = useState('')
  const [addError, setAddError] = useState<string | null>(null)
  const [note, setNote] = useState<string | null>(null)
  const [installError, setInstallError] = useState<ErrorText | null>(null)
  const [confirmRemove, setConfirmRemove] = useState<string | null>(null)
  const [filter, setFilter] = useState('')

  const loadStores = useCallback(async (): Promise<WireRepositoryStore[] | null> => {
    if (!client) {
      setStoresError({ message: '引擎未就绪：没有 port/token 握手信息。', detail: null })
      return null
    }
    try {
      const response = await client.extensionRepositories()
      setStores(response.repositories)
      setStoresError(null)
      return response.repositories
    } catch (error) {
      setStoresError(describeError(error))
      return null
    }
  }, [client])

  const loadCatalog = useCallback(
    async (showLoading: boolean) => {
      if (!client) return
      if (showLoading) setCatalogLoading(true)
      try {
        const response = await client.extensionRepositoryCatalog()
        setCatalog(response)
        setCatalogError(null)
      } catch (error) {
        setCatalogError(describeError(error))
      } finally {
        if (showLoading) setCatalogLoading(false)
      }
    },
    [client],
  )

  useEffect(() => {
    void loadStores().then(() => loadCatalog(true))
  }, [loadCatalog, loadStores])

  const refreshAll = useCallback(async () => {
    if (!client || busy) return
    setBusy('catalog')
    setNote(null)
    await loadStores()
    await loadCatalog(true)
    setBusy(null)
  }, [busy, client, loadCatalog, loadStores])

  const addRepository = useCallback(
    async (url: string) => {
      if (!client || busy) return
      const target = url.trim()
      if (!target) {
        setAddError('请输入仓库索引地址（index.min.json / repo.json / index.pb）。')
        return
      }
      setBusy('add')
      setAddError(null)
      setNote(null)
      try {
        const result = await client.addExtensionRepository(target)
        setNote(result.message)
        setAddUrl('')
        onNotify(result.message)
        await loadStores()
        await loadCatalog(false)
      } catch (error) {
        setAddError(describeError(error).message)
      } finally {
        setBusy(null)
      }
    },
    [busy, client, loadCatalog, loadStores, onNotify],
  )

  const toggleRepository = useCallback(
    async (store: WireRepositoryStore) => {
      if (!client || busy) return
      const key = store.indexUrl
      setBusy(`toggle:${key}`)
      setNote(null)
      try {
        const result = await client.setExtensionRepositoryEnabled(key, !store.enabled)
        setNote(result.message)
        await loadStores()
        await loadCatalog(false)
      } catch (error) {
        setNote(`${store.enabled ? '停用' : '启用'}失败：${describeError(error).message}`)
      } finally {
        setBusy(null)
      }
    },
    [busy, client, loadCatalog, loadStores],
  )

  const removeRepository = useCallback(
    async (store: WireRepositoryStore) => {
      if (!client || busy) return
      setBusy(`remove:${store.indexUrl}`)
      setNote(null)
      try {
        const result = await client.removeExtensionRepository(store.indexUrl)
        setNote(result.message)
        setConfirmRemove(null)
        onNotify(result.message)
        await loadStores()
        await loadCatalog(false)
      } catch (error) {
        setNote(`删除失败：${describeError(error).message}`)
      } finally {
        setBusy(null)
      }
    },
    [busy, client, loadCatalog, loadStores, onNotify],
  )

  const installEntry = useCallback(
    async (store: WireRepositoryStoreExtensions, entry: WireRepositoryExtension) => {
      if (!client || busy) return
      const key = busyKey(store.indexUrl, entry.packageName)
      setBusy(key)
      setInstallError(null)
      setNote(null)
      try {
        const result = await client.installFromRepository(entry.apkUrl)
        if (!result.ok) {
          setNote(`未安装 ${entry.name}：${result.code} · ${result.message}`)
          onNotify(`未完成安装：${result.message}`)
          return
        }
        const readback = await onInstalled()
        setNote(`已安装 ${entry.name} ${entry.versionName} → ${readback}`)
        onNotify(`已从仓库安装 ${entry.name} ${entry.versionName}`)
        await loadCatalog(false)
      } catch (error) {
        const described = describeError(error)
        setInstallError(described)
        setNote(`安装 ${entry.name} 失败：${described.message}`)
      } finally {
        setBusy(null)
      }
    },
    [busy, client, loadCatalog, onInstalled, onNotify],
  )

  const enabledCount = useMemo(
    () => (stores ? stores.filter((store) => store.enabled).length : 0),
    [stores],
  )
  const filteredStores = useMemo(() => {
    if (!catalog) return []
    const needle = filter.trim()
    return catalog.stores.map((store) => ({
      store,
      entries: needle ? store.extensions.filter((entry) => matches(entry, needle)) : store.extensions,
    }))
  }, [catalog, filter])

  const state = storesError ? 'error' : stores ? 'ready' : 'loading'

  return (
    <section
      className="ext-repositories"
      data-repositories-section
      data-repositories-state={state}
      data-repositories-count={stores ? stores.length : ''}
      data-repositories-enabled={stores ? enabledCount : ''}
      data-repositories-extensions={catalog ? catalog.total : ''}
      data-repositories-failures={catalog ? catalog.failures : ''}
    >
      <div className="ext-repository-head">
        <div>
          <h3 className="ext-repository-title">扩展仓库</h3>
          <p className="ext-sub">
            可添加多个仓库；停用的仓库不参与扩展列表。支持 <code>index.pb</code>、
            <code>index.min.json</code> 与 <code>repo.json</code>。扩展仍由第三方维护。
          </p>
        </div>
        <button
          type="button"
          className="btn-ghost"
          data-action="repository-refresh"
          disabled={!client || busy !== null}
          onClick={() => void refreshAll()}
        >
          {catalogLoading ? '正在读取…' : '刷新全部'}
        </button>
      </div>

      <div className="repo-add-row">
        <input
          className="text-input"
          type="url"
          data-repository-add-url
          value={addUrl}
          spellCheck={false}
          placeholder={DEFAULT_REPOSITORY_URL}
          aria-label="要添加的仓库索引地址"
          onChange={(event) => setAddUrl(event.target.value)}
          onKeyDown={(event) => {
            if (event.key === 'Enter') void addRepository(addUrl)
          }}
        />
        <button
          type="button"
          className="btn-primary"
          data-action="repository-add"
          disabled={!client || busy !== null}
          onClick={() => void addRepository(addUrl)}
        >
          {busy === 'add' ? '正在添加…' : '添加仓库'}
        </button>
        <button
          type="button"
          className="btn-ghost"
          data-action="repository-add-default"
          disabled={!client || busy !== null || Boolean(stores?.some((store) => store.sourceUrl === DEFAULT_REPOSITORY_URL))}
          onClick={() => void addRepository(DEFAULT_REPOSITORY_URL)}
        >
          添加 Keiyoushi
        </button>
      </div>

      {addError ? (
        <p className="source-error-detail" role="alert" data-repository-add-error>
          {addError}
        </p>
      ) : null}

      {note ? (
        <p className="data-strip" role="status" data-repositories-note>
          {note}
        </p>
      ) : null}

      {storesError ? (
        <div className="data-section-error" data-repositories-error>
          <p role="alert">仓库列表读取失败：{storesError.message}</p>
          <button type="button" className="btn-ghost" onClick={() => void refreshAll()}>
            重试
          </button>
        </div>
      ) : null}

      {state === 'loading' ? <p className="data-strip">正在读取仓库列表…</p> : null}

      {stores && stores.length === 0 ? (
        <p className="ext-sub" data-repositories-empty>
          还没有添加仓库。填入仓库的索引地址，或点「添加 Keiyoushi」使用上游文档里的默认仓库。
        </p>
      ) : null}

      {stores && stores.length > 0 ? (
        <div className="repo-store-list" data-repository-stores>
          {stores.map((store) => {
            const confirming = confirmRemove === store.indexUrl
            return (
              <div
                className={store.enabled ? 'repo-store-row' : 'repo-store-row is-disabled'}
                key={store.indexUrl}
                data-repository-store
                data-index-url={store.indexUrl}
                data-source-url={store.sourceUrl}
                data-store-enabled={String(store.enabled)}
              >
                <div className="ext-main">
                  <p className="ext-title">
                    {storeLabel(store)}
                    {store.badgeLabel ? <span className="chip">{store.badgeLabel}</span> : null}
                    <span className={store.enabled ? 'chip chip-ok' : 'chip chip-warn'}>
                      {store.enabled ? '已启用' : '已停用'}
                    </span>
                    {store.isLegacy ? <span className="chip">旧版索引</span> : null}
                  </p>
                  <TechnicalDetails label="仓库地址与签名">
                    <p className="ext-sub">
                      <code>{store.sourceUrl || store.indexUrl}</code>
                      {store.indexUrl && store.indexUrl !== store.sourceUrl ? (
                        <>
                          {' '}→ <code>{store.indexUrl}</code>
                        </>
                      ) : null}
                    </p>
                    <p className="ext-sub">
                      签名 {store.signingKey ? `${store.signingKey.slice(0, 16)}…` : '（索引未提供）'} ·{' '}
                      {store.extensionCount > 0 ? `上次读取 ${store.extensionCount} 个扩展` : '尚未读取到扩展'}
                    </p>
                  </TechnicalDetails>
                  <p className="ext-sources">
                    扩展数：{store.extensionCount > 0 ? store.extensionCount : '—'}
                    {store.contactWebsite ? ` · ${store.contactWebsite}` : ''}
                  </p>
                </div>
                <div className="ext-actions">
                  <button
                    type="button"
                    className="btn-ghost"
                    data-action="repository-toggle"
                    data-store-url={store.indexUrl}
                    disabled={busy !== null}
                    onClick={() => void toggleRepository(store)}
                  >
                    {busy === `toggle:${store.indexUrl}` ? '处理中…' : store.enabled ? '停用' : '启用'}
                  </button>
                  {confirming ? (
                    <span className="confirm-inline" data-repository-delete-confirm>
                      确认删除 {storeLabel(store)}？只删除仓库记录，已安装的扩展保留。
                      <button
                        type="button"
                        className="btn-primary"
                        data-action="repository-delete-run"
                        disabled={busy !== null}
                        onClick={() => void removeRepository(store)}
                      >
                        {busy === `remove:${store.indexUrl}` ? '删除中…' : '确认删除'}
                      </button>
                      <button type="button" className="btn-ghost" onClick={() => setConfirmRemove(null)}>
                        取消
                      </button>
                    </span>
                  ) : (
                    <button
                      type="button"
                      className="btn-ghost"
                      data-action="repository-delete"
                      data-store-url={store.indexUrl}
                      onClick={() => setConfirmRemove(store.indexUrl)}
                    >
                      删除…
                    </button>
                  )}
                </div>
              </div>
            )
          })}
        </div>
      ) : null}

      {catalogError ? (
        <div className="data-section-error" data-repository-catalog-error>
          <p role="alert">读取扩展目录失败：{catalogError.message}</p>
          <button type="button" className="btn-ghost" onClick={() => void loadCatalog(true)}>
            重试
          </button>
        </div>
      ) : null}

      {catalog ? (
        <div className="repo-catalog" data-repository-catalog data-catalog-total={catalog.total}>
          <div className="repo-catalog-head">
            <input
              className="text-input"
              type="search"
              data-repository-filter
              value={filter}
              placeholder="筛选扩展（名称 / 包名 / 语言）"
              aria-label="筛选仓库扩展"
              onChange={(event) => setFilter(event.target.value)}
            />
            <p className="data-strip" data-catalog-summary>
              {catalog.total} 个扩展 · {catalog.storeCount} 个启用仓库
              {catalog.failures > 0 ? ` · ${catalog.failures} 个仓库读取失败` : ''}
            </p>
          </div>

          {installError ? (
            <p className="source-error-detail" role="alert" data-repository-install-error>
              安装请求失败：{installError.message}
            </p>
          ) : null}

          {filteredStores.map(({ store, entries }) => {
            const visible = entries.slice(0, MAX_VISIBLE_ENTRIES)
            const error = storeVisibleError(store)
            return (
              <div
                className="repo-catalog-store"
                key={store.indexUrl}
                data-repository-store-block
                data-store-url={store.indexUrl}
                data-store-ok={String(store.ok)}
                data-store-skipped={String(store.skipped)}
                data-store-count={store.extensions.length}
              >
                <p className="repo-catalog-store-head">
                  {store.name.trim() || store.indexUrl}
                  {store.badgeLabel ? ` · ${store.badgeLabel}` : ''}
                  <span className="chip">
                    {store.skipped ? '已停用' : store.ok ? `${entries.length} 个扩展` : '读取失败'}
                  </span>
                </p>
                {error ? (
                  <p className="source-error-detail" role="alert" data-repository-store-error>
                    {error}
                  </p>
                ) : null}
                {!store.skipped && store.ok && store.extensions.length === 0 ? (
                  <p className="ext-sub">这个仓库没有扩展条目。</p>
                ) : null}
                {entries.length > MAX_VISIBLE_ENTRIES ? (
                  <p className="ext-sub">
                    匹配 {entries.length} 个，只显示前 {MAX_VISIBLE_ENTRIES} 个；用筛选缩小范围。
                  </p>
                ) : null}
                {visible.map((entry) => {
                  const key = busyKey(store.indexUrl, entry.packageName)
                  return (
                    <div
                      className="ext-repository-row"
                      key={entry.packageName}
                      data-repository-available
                      data-package={entry.packageName}
                      data-store-url={store.indexUrl}
                      data-installed-version={entry.installedVersion ?? ''}
                    >
                      <div className="ext-main">
                        <p className="ext-title">
                          {entry.name} <span className="ext-version">{entry.versionName}</span>
                        </p>
                        <p className="ext-sub">
                          {entry.packageName} · {languageLabel(entry.lang)}
                          {entry.installedVersion ? ` · 已安装 ${entry.installedVersion}` : ''}
                        </p>
                      </div>
                      <button
                        type="button"
                        className="btn-primary"
                        data-action="repository-store-install"
                        data-package={entry.packageName}
                        disabled={busy !== null}
                        onClick={() => void installEntry(store, entry)}
                      >
                        {busy === key ? '正在安装…' : entry.installedVersion ? '重新安装' : '安装'}
                      </button>
                    </div>
                  )
                })}
              </div>
            )
          })}
        </div>
      ) : null}
    </section>
  )
}

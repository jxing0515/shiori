import { useEffect, useState } from 'react'
import type {
  EngineClient,
  SourceDetail,
  SourceFilter,
  SourceFilters,
  SourcePreference,
  SourcePreferences,
  SourceSummary,
} from '../lib/engine'
import type { LoadState } from '../lib/state'
import { describeError } from '../lib/state'
import { isSensitivePreference, preferenceText } from '../lib/sourcePreferences'

/**
 * 源信息与扩展设置（只读）：T52 的「源详情 / 扩展设置 / 筛选器」三块面板。
 *
 * 这里不新增接口：仍然读 `GET /api/sources/{id}`、`/preferences`、`/filters`。
 * 三个请求互不牵连（一个失败不影响另外两个），因为扩展的 PreferenceScreen
 * 兼容性（如 Komga 的 VerifyError）与源本身是否加载成功是两件事。
 */

interface SourceInfoPanelProps {
  client: EngineClient | null
  source: SourceSummary
  onEditPreferences: () => void
}

/** 筛选节点的「当前值」摘要；HEADER/SEPARATOR 只有名字。 */
function filterText(row: SourceFilter): string {
  switch (row.type) {
    case 'HEADER':
    case 'SEPARATOR':
      return ''
    case 'TEXT':
      return row.value && row.value.trim() ? row.value : '（空）'
    case 'CHECKBOX':
      return row.checked ? '已勾选' : '未勾选'
    case 'TRISTATE':
      return row.state ?? '—'
    case 'SELECT':
      return row.options[row.selected ?? 0] ?? '（默认）'
    case 'SORT':
      return row.selected != null && row.selected >= 0
        ? `${row.options[row.selected] ?? row.selected}${row.ascending ? ' ↑' : ' ↓'}`
        : '未选择'
    case 'AUTOCOMPLETE':
      return row.values.length > 0 ? row.values.join('、') : '（空）'
    case 'GROUP':
      return `${row.children.length} 项`
    default:
      return '—'
  }
}

export function SourceInfoPanel({ client, source, onEditPreferences }: SourceInfoPanelProps) {
  const [detail, setDetail] = useState<LoadState<SourceDetail> | null>(null)
  const [preferences, setPreferences] = useState<LoadState<SourcePreferences> | null>(null)
  const [filters, setFilters] = useState<LoadState<SourceFilters> | null>(null)

  useEffect(() => {
    let alive = true
    setDetail({ kind: 'loading' })
    setPreferences({ kind: 'loading' })
    setFilters({ kind: 'loading' })
    if (!client) {
      const error = { kind: 'error' as const, message: '引擎未就绪，无法读取源信息。', detail: null }
      setDetail(error)
      setPreferences(error)
      setFilters(error)
      return () => {
        alive = false
      }
    }

    void client
      .sourceDetail(source.id)
      .then((value) => alive && setDetail({ kind: 'ready', value }))
      .catch((error: unknown) => alive && setDetail({ kind: 'error', ...describeError(error) }))
    void client
      .sourcePreferences(source.id)
      .then((value) => alive && setPreferences({ kind: 'ready', value }))
      .catch((error: unknown) => alive && setPreferences({ kind: 'error', ...describeError(error) }))
    void client
      .sourceFilters(source.id)
      .then((value) => alive && setFilters({ kind: 'ready', value }))
      .catch((error: unknown) => alive && setFilters({ kind: 'error', ...describeError(error) }))

    return () => {
      alive = false
    }
  }, [client, source.id])

  return (
    <div className="source-panel" data-source-panel>
      <section
        className="source-panel-section"
        data-source-detail-state={detail?.kind ?? 'idle'}
        data-source-detail-id={source.id}
      >
        <h4>源详情</h4>
        {detail?.kind === 'loading' && <p className="sources-note">正在读取源详情…</p>}
        {detail?.kind === 'error' && (
          <div className="source-error" data-source-detail-error>
            <p className="source-error-title">{detail.message}</p>
            {detail.detail && <p className="source-error-detail">{detail.detail}</p>}
          </div>
        )}
        {detail?.kind === 'ready' && (
          <dl className="source-meta">
            <dt>显示名</dt>
            <dd>{detail.value.displayName}</dd>
            <dt>扩展</dt>
            <dd>
              {detail.value.extensionName ?? '—'} · {detail.value.extensionVersion ?? '—'}
            </dd>
            <dt>包名</dt>
            <dd>{detail.value.extensionPackage ?? '—'}</dd>
            <dt>语言</dt>
            <dd>{detail.value.lang || '—'}</dd>
            <dt>最新</dt>
            <dd>{detail.value.supportsLatest ? '支持' : '不支持'}</dd>
            <dt>可配置</dt>
            <dd>{detail.value.isConfigurable ? '是' : '否'}</dd>
            <dt>内容提示</dt>
            <dd>{detail.value.contentWarning || '无'}</dd>
          </dl>
        )}
      </section>

      <section
        className="source-panel-section"
        data-source-config-state={preferences?.kind ?? 'idle'}
        data-source-config-supported={preferences?.kind === 'ready' ? String(preferences.value.supported) : ''}
      >
        <h4>当前实例的扩展设置</h4>
        {((detail?.kind === 'ready' && detail.value.isConfigurable) || (preferences?.kind === 'ready' && preferences.value.supported)) && (
          <button type="button" className="btn-ghost" data-action="edit-source-preferences" onClick={onEditPreferences}>
            配置当前实例
          </button>
        )}
        {preferences?.kind === 'loading' && <p className="sources-note">正在读取扩展设置…</p>}
        {preferences?.kind === 'error' && (
          <div className="source-error" data-source-config-error>
            <p className="source-error-title">{preferences.message}</p>
            {preferences.detail && <p className="source-error-detail">{preferences.detail}</p>}
          </div>
        )}
        {preferences?.kind === 'ready' &&
          (preferences.value.supported ? (
            <ul className="source-prefs" data-source-config-rows={preferences.value.preferences.length}>
              {preferences.value.preferences.map((row, index) => (
                <PreferenceRow key={`${row.key ?? 'row'}-${index}`} row={row} depth={0} />
              ))}
            </ul>
          ) : (
            <div className="source-note" data-source-config-unsupported>
              <p>该扩展没有可用的设置界面：{preferences.value.readOnlyReason ?? '扩展没有声明 PreferenceScreen。'}</p>
              <p className="source-note-hint">
                源已列出，但此处读不到设置。若该源要求地址或登录信息，浏览可能仍会失败。
              </p>
            </div>
          ))}
      </section>

      <section
        className="source-panel-section"
        data-source-filters-state={filters?.kind ?? 'idle'}
        data-source-filters-count={filters?.kind === 'ready' ? filters.value.filters.length : ''}
      >
        <h4>筛选器（只读）</h4>
        {filters?.kind === 'loading' && <p className="sources-note">正在读取筛选器…</p>}
        {filters?.kind === 'error' && (
          <div className="source-error" data-source-filters-error>
            <p className="source-error-title">{filters.message}</p>
            {filters.detail && <p className="source-error-detail">{filters.detail}</p>}
          </div>
        )}
        {filters?.kind === 'ready' &&
          (filters.value.filters.length > 0 ? (
            <ul className="source-filters">
              {filters.value.filters.map((row, index) => (
                <li className={`source-filter source-filter-${row.type.toLowerCase()}`} key={`${row.name}-${index}`}>
                  <span className="source-filter-name">{row.name || '—'}</span>
                  <span className="source-filter-type">{row.type}</span>
                  <span className="source-filter-value">{filterText(row)}</span>
                </li>
              ))}
            </ul>
          ) : (
            <p className="sources-note" data-source-filters-empty>
              {filters.value.unsupportedReason ?? '该源没有筛选器（或宿主当前没有提供筛选树）。'}
            </p>
          ))}
      </section>
    </div>
  )
}

/** 扩展设置的一行；GROUP 递归渲染子项（T23 的 PreferenceScreen 形状）。 */
function PreferenceRow({ row, depth }: { row: SourcePreference; depth: number }) {
  if (row.visible === false) return null
  const title = row.title ?? row.key ?? '（无标题）'
  const indent = { paddingLeft: `${depth * 14}px` }

  if (row.type === 'GROUP') {
    return (
      <li className="source-pref-group" style={indent}>
        <p className="source-pref-title">{title}</p>
        {row.summary && <p className="source-pref-summary">{row.summary}</p>}
        <ul className="source-prefs">
          {row.children.map((child, index) => (
            <PreferenceRow key={`${child.key ?? 'child'}-${index}`} row={child} depth={depth + 1} />
          ))}
        </ul>
      </li>
    )
  }

  return (
    <li className="source-pref" style={indent} data-pref-key={row.key ?? ''} data-pref-type={row.type}>
      <span className="source-pref-title">{title}</span>
      <span className="source-pref-value">{preferenceText(row)}</span>
      {!isSensitivePreference(row) && row.summary && <span className="source-pref-summary">{row.summary}</span>}
    </li>
  )
}

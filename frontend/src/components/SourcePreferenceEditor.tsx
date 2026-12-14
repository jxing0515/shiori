import { useEffect, useRef, useState } from 'react'
import type { EngineClient, ExtensionPreferenceInput, SourcePreference, SourcePreferences } from '../lib/engine'
import { isSensitivePreference, preferenceText } from '../lib/sourcePreferences'
import { describeError } from '../lib/state'
import type { ErrorText } from '../lib/state'

type PreferenceScreenState =
  | { kind: 'loading' }
  | { kind: 'ready'; value: SourcePreferences }
  | { kind: 'error'; error: ErrorText }

/** 按 key 在设置树里找一行（GROUP 递归）；回读用它取「GET 重新读出的值」。 */
function findPreference(rows: SourcePreference[], key: string): SourcePreference | null {
  for (const row of rows) {
    if (row.key === key) return row
    const nested = findPreference(row.children, key)
    if (nested) return nested
  }
  return null
}

async function readScreen(client: EngineClient, sourceId: string) {
  const screen = await client.extensionPreferences(sourceId)
  if (screen.sourceId !== sourceId) throw new Error('引擎返回了其他实例的设置，未打开此表单。')
  return screen
}

/** One editor shared by the extension inventory and the source page. Callers key it by sourceId. */
export function SourcePreferenceEditor({ client, sourceId, onNotify }: {
  client: EngineClient | null
  sourceId: string
  onNotify: (text: string) => void
}) {
  const [preferenceScreen, setPreferenceScreen] = useState<PreferenceScreenState>({ kind: 'loading' })
  const [preferenceReadback, setPreferenceReadback] = useState<string | null>(null)
  const [preferenceError, setPreferenceError] = useState<ErrorText | null>(null)
  const [preferenceBusyKey, setPreferenceBusyKey] = useState<string | null>(null)
  const [drafts, setDrafts] = useState<Record<string, string>>({})
  const [multiDrafts, setMultiDrafts] = useState<Record<string, string[]>>({})
  const generation = useRef(0)
  const writing = useRef(false)

  useEffect(() => {
    const seq = ++generation.current
    setPreferenceScreen({ kind: 'loading' })
    setPreferenceReadback(null)
    setPreferenceError(null)
    setPreferenceBusyKey(null)
    setDrafts({})
    setMultiDrafts({})
    writing.current = false
    if (!client) {
      setPreferenceScreen({ kind: 'error', error: { message: '引擎未连接，无法读取扩展设置。', detail: null } })
    } else {
      void readScreen(client, sourceId).then((value) => {
        if (generation.current === seq) setPreferenceScreen({ kind: 'ready', value })
      }).catch((cause: unknown) => {
        if (generation.current === seq) setPreferenceScreen({ kind: 'error', error: describeError(cause) })
      })
    }
    return () => { generation.current++ }
  }, [client, sourceId])

  const savePreference = async (row: SourcePreference, input: Pick<ExtensionPreferenceInput, 'value' | 'values'>) => {
    const key = row.key
    if (!client || !key || writing.current || preferenceScreen.kind !== 'ready' || !preferenceScreen.value.supported) return
    const seq = generation.current
    const sensitive = isSensitivePreference(row)
    const label = row.title ?? key
    writing.current = true
    setPreferenceBusyKey(key)
    setPreferenceError(null)
    setPreferenceReadback(null)
    try {
      const result = await client.setExtensionPreference({ sourceId, key, ...input })
      if (generation.current !== seq) return
      const screen = await readScreen(client, sourceId)
      if (generation.current !== seq) return
      setPreferenceScreen({ kind: 'ready', value: screen })
      const found = screen.supported ? findPreference(screen.preferences, key) : null
      const confirmed = found != null && (input.values !== undefined
        ? input.values.length === found.values.length && input.values.every((v) => found.values.includes(v))
        : input.value === found.value)
      const outcome = !result.ok ? '未保存' : confirmed ? '已保存' : '写请求已接受，回读未确认'
      const value = !found ? '未读到此项' : sensitive ? (found.value ? '已设置（已隐藏）' : '未设置') : preferenceText(found)
      const reason = !result.ok && !sensitive ? ` · ${result.message}` : ''
      const time = new Date().toLocaleTimeString('zh-CN', { hour12: false })
      setPreferenceReadback(`${outcome}「${label}」：PUT /api/extensions/preferences ok=${result.ok} code=${result.code}${reason} → 回读 GET value=${value} · ${time}`)
      onNotify(`${outcome}「${label}」${result.ok ? '' : `：${result.code}`}`)
      if (result.ok && confirmed) {
        setDrafts((previous) => { const next = { ...previous }; delete next[key]; return next })
        setMultiDrafts((previous) => { const next = { ...previous }; delete next[key]; return next })
      }
    } catch (cause) {
      if (generation.current !== seq) return
      const error = describeError(cause)
      // Validation errors can quote the rejected input. Never echo a credential back.
      setPreferenceError(sensitive ? { message: '写入或回读失败；敏感字段的错误原文已隐藏。', detail: error.detail } : error)
      onNotify(`未能确认「${label}」的保存结果`)
    } finally {
      if (generation.current === seq) {
        writing.current = false
        setPreferenceBusyKey(null)
      }
    }
  }

  const renderPreferenceRow = (row: SourcePreference, depth: number) => {
    if (row.visible === false) return null
    const title = row.title ?? row.key ?? '（无标题）'
    const indent = { paddingLeft: `${depth * 14}px` }
    if (row.type === 'GROUP') {
      return (
        <li className="ext-pref-group" style={indent} key={`group-${row.key ?? title}`}>
          <p className="ext-pref-title">{title}</p>
          {row.summary ? <p className="ext-pref-summary">{row.summary}</p> : null}
          <ul className="ext-prefs">
            {row.children.map((child, index) =>
              renderPreferenceRow(child, depth + 1) ?? (
                <li key={`child-missing-${index}`} className="ext-pref-item">
                  （宿主返回了不可见的设置行）
                </li>
              ),
            )}
          </ul>
        </li>
      )
    }
    const key = row.key ?? ''
    const sensitive = isSensitivePreference(row)
    const disabled = preferenceBusyKey !== null || row.enabled === false || !key
    const draftValue = drafts[key] ?? (sensitive ? '' : row.value ?? '')
    const draftValues = multiDrafts[key] ?? row.values
    return (
      <li
        className="ext-pref"
        style={indent}
        key={`${key}-${row.type}`}
        data-ext-pref-key={key}
        data-ext-pref-type={row.type}
        data-ext-pref-value={sensitive ? undefined : row.value ?? ''}
        data-ext-pref-values={sensitive ? undefined : row.values.join(',')}
      >
        <div className="ext-pref-head">
          <span className="ext-pref-title">{title}</span>
          <span className="ext-pref-type">{row.type}</span>
          <span className="ext-pref-current">{preferenceText(row)}</span>
        </div>
        {!sensitive && row.summary ? <p className="ext-pref-summary">{row.summary}</p> : null}
        {row.type === 'BOOLEAN' ? (
          <label className="ext-pref-control">
            <input
              type="checkbox"
              checked={row.value === 'true'}
              disabled={disabled}
              data-ext-pref-toggle={key}
              aria-label={title}
              onChange={() =>
                void savePreference(row, { value: row.value === 'true' ? 'false' : 'true' })
              }
            />
            <span>{row.value === 'true' ? '已开启（改动立即写入）' : '已关闭（改动立即写入）'}</span>
          </label>
        ) : null}
        {row.type === 'LIST' ? (
          <label className="ext-pref-control">
            <select
              className="text-input"
              value={row.value ?? ''}
              disabled={disabled}
              aria-label={title}
              data-ext-pref-select={key}
              onChange={(event) => void savePreference(row, { value: event.target.value })}
            >
              {row.value != null && !row.entries.some((entry) => entry.value === row.value) ? (
                <option value={row.value}>{row.value}（宿主返回的当前值）</option>
              ) : null}
              {row.entries.map((entry) => (
                <option key={entry.value} value={entry.value}>
                  {entry.label}
                </option>
              ))}
            </select>
          </label>
        ) : null}
        {row.type === 'TEXT' ? (
          <div className="ext-pref-control">
            <input
              className="text-input ext-pref-text"
              type={sensitive ? 'password' : 'text'}
              aria-label={title}
              autoComplete={sensitive ? 'new-password' : 'off'}
              placeholder={sensitive && row.value ? (drafts[key] === '' ? '点保存以清除旧值' : '输入新值以替换') : undefined}
              value={draftValue}
              spellCheck={false}
              disabled={disabled}
              data-ext-pref-input={key}
              onChange={(event) => setDrafts((previous) => ({ ...previous, [key]: event.target.value }))}
            />
            <button
              type="button"
              className="btn-ghost"
              disabled={disabled || (sensitive && drafts[key] === undefined)}
              data-ext-pref-save={key}
              onClick={() => void savePreference(row, { value: draftValue })}
            >
              保存
            </button>
            {sensitive && row.value && (
              <button type="button" className="btn-ghost" disabled={disabled}
                onClick={() => setDrafts((previous) => ({ ...previous, [key]: '' }))}>清空输入以待保存</button>
            )}
          </div>
        ) : null}
        {row.type === 'MULTI_SELECT' ? (
          <div className="ext-pref-control ext-pref-multi">
            {row.entries.length === 0 ? (
              <span className="ext-pref-summary">宿主没有提供可选项。</span>
            ) : (
              row.entries.map((entry) => {
                const checked = draftValues.includes(entry.value)
                return (
                  <label key={entry.value} className="check-row">
                    <input
                      type="checkbox"
                      checked={checked}
                      disabled={disabled}
                      data-ext-pref-multi={key}
                      data-ext-pref-multi-value={entry.value}
                      onChange={() =>
                        setMultiDrafts((previous) => {
                          const current = previous[key] ?? row.values
                          const next = checked
                            ? current.filter((value) => value !== entry.value)
                            : [...current, entry.value]
                          return { ...previous, [key]: next }
                        })
                      }
                    />
                    <span>{entry.label}</span>
                  </label>
                )
              })
            )}
            <button
              type="button"
              className="btn-ghost"
              disabled={disabled || row.entries.length === 0}
              data-ext-pref-save={key}
              onClick={() => void savePreference(row, { values: draftValues })}
            >
              保存勾选
            </button>
          </div>
        ) : null}
        {row.type !== 'BOOLEAN' &&
        row.type !== 'LIST' &&
        row.type !== 'TEXT' &&
        row.type !== 'MULTI_SELECT' &&
        row.type !== 'GROUP' ? (
          <p className="ext-pref-summary">该设置类型（{row.type}）暂不支持在桌面页编辑，只显示宿主返回的值。</p>
        ) : null}
      </li>
    )
  }

  return (
    <div data-preference-editor-source={sourceId}>
      {preferenceScreen.kind === 'loading' ? (
        <p className="source-note" data-ext-pref-state="loading">
          正在读取扩展设置…
        </p>
      ) : null}

      {preferenceScreen.kind === 'error' ? (
        <div className="source-error" data-ext-pref-state="error">
          <p className="source-error-title">{preferenceScreen.error.message}</p>
          {preferenceScreen.error.detail ? (
            <p className="source-error-detail">{preferenceScreen.error.detail}</p>
          ) : null}
        </div>
      ) : null}

      {preferenceScreen.kind === 'ready' ? (
        <>
          <p className="ext-settings-head" data-ext-pref-state="ready">
            <span className="chip">{preferenceScreen.value.sourceName || '（宿主未报告源名）'}</span>
            <span className="chip">source {sourceId}</span>
            <span className="chip">
              {preferenceScreen.value.supported
                ? `${preferenceScreen.value.preferences.length} 项设置`
                : '设置界面不可用'}
            </span>
          </p>
          {!preferenceScreen.value.supported ? (
            <div className="source-note" data-ext-pref-unsupported>
              <p>
                当前实例的设置界面不可用：
                {preferenceScreen.value.readOnlyReason ?? '扩展没有声明 PreferenceScreen。'}
              </p>
              <p className="source-note-hint">
                源已列出不代表能读取内容。若必须设置服务器地址或登录信息，需先解决上述问题。
              </p>
              {preferenceScreen.value.diagnostics.length > 0 ? (
                <ul className="ext-diag-list">
                  {preferenceScreen.value.diagnostics.map((line, index) => (
                    <li key={`diag-${index}`}>{line}</li>
                  ))}
                </ul>
              ) : null}
            </div>
          ) : preferenceScreen.value.preferences.length === 0 ? (
            <p className="source-note" data-ext-pref-rows="0">当前实例没有返回设置项，无法在这里保存配置。</p>
          ) : (
            <ul className="ext-prefs" data-ext-pref-rows={preferenceScreen.value.preferences.length}>
              {preferenceScreen.value.preferences.map((row, index) =>
                renderPreferenceRow(row, 0) ?? (
                  <li key={`pref-missing-${index}`} className="ext-pref-item">
                    （宿主返回了不可见的设置行）
                  </li>
                ),
              )}
            </ul>
          )}
        </>
      ) : null}

      {preferenceError ? (
        <div className="source-error" data-ext-pref-save-error>
          <p className="source-error-title">{preferenceError.message}</p>
          {preferenceError.detail ? (
            <p className="source-error-detail">{preferenceError.detail}</p>
          ) : null}
        </div>
      ) : null}

      {preferenceReadback ? (
        <p className="ext-pref-readback" data-ext-pref-readback role="status">
          {preferenceReadback}
        </p>
      ) : null}
    </div>
  )
}

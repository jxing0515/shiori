import { useCallback, useEffect, useMemo, useState } from 'react'
import type { ReactNode } from 'react'
import type { EngineInfo } from '../types'
import { createEngineClient } from '../lib/engine'
import type { SettingsPatch, WireSettings, WireSettingsResponse } from '../lib/engine'
import type { ErrorText } from '../lib/state'
import { describeError } from '../lib/state'
import { formatDateTime } from '../lib/format'
import { Icon } from './Icon'
import type { IconName } from './Icon'
import {
  READER_CONCRETE_MODE_OPTIONS,
  THEME_MODE_OPTIONS,
  THEME_PRESET_OPTIONS,
  hexFromArgb,
} from '../lib/settings'
import { AboutContent } from './AboutPage'
import { PageError, PageLoading, TechnicalDetails } from './PageStates'

/** 设置页的 8 个分类（顺序按任务书：外观 / 库 / 阅读 / 下载 / 浏览 / 高级 / 隐私 / 关于）。 */
export type SettingsCategoryId =
  | 'appearance'
  | 'library'
  | 'reader'
  | 'downloads'
  | 'browse'
  | 'advanced'
  | 'privacy'
  | 'about'

interface CategoryDef {
  id: SettingsCategoryId
  icon: IconName
  label: string
  sub: string
}

export const SETTINGS_CATEGORIES: readonly CategoryDef[] = [
  { id: 'appearance', icon: 'palette', label: '外观', sub: '主题模式、强调色预设、纯黑、全景封面' },
  { id: 'library', icon: 'grid', label: '书架', sub: '书架列数与卡片标记' },
  { id: 'reader', icon: 'book', label: '阅读', sub: '默认阅读模式、点击区域与缩放' },
  { id: 'downloads', icon: 'downloads', label: '下载', sub: '下载并发数、下载目录' },
  { id: 'browse', icon: 'search', label: '浏览', sub: '全局搜索并发数' },
  { id: 'advanced', icon: 'sliders', label: '高级', sub: '定时更新检查' },
  { id: 'privacy', icon: 'shield', label: '隐私', sub: '无痕模式' },
  { id: 'about', icon: 'info', label: '关于', sub: '版本与数据位置' },
]

interface SettingsPageProps {
  info: EngineInfo | null
  value: WireSettingsResponse | null
  loading: boolean
  error: ErrorText | null
  onReload: () => void
  onUpdated: (next: WireSettingsResponse) => void
  onNotify: (text: string) => void
  initialCategory?: SettingsCategoryId
}

interface SaveState {
  key: string | null
  error: ErrorText | null
  /** 最近一次成功写入的时间戳；null = 本次打开还没写过 */
  savedAt: number | null
}

function applyPatch(current: WireSettingsResponse, patch: SettingsPatch): WireSettingsResponse {
  const settings: WireSettings = { ...current.settings }
  let scheduledUpdate = current.scheduledUpdate
  for (const [key, value] of Object.entries(patch)) {
    if (key === 'scheduledUpdate') {
      const update = patch.scheduledUpdate
      if (update) scheduledUpdate = { ...scheduledUpdate, ...update }
      continue
    }
    if (key === 'clearDefaultCategory') continue
    if (key === 'librarySort' && patch.librarySort) {
      settings.librarySort = patch.librarySort
      continue
    }
    ;(settings as unknown as Record<string, unknown>)[key] = value
  }
  return { ...current, settings, scheduledUpdate }
}

function Toggle({
  checked,
  disabled,
  onChange,
  name,
}: {
  checked: boolean
  disabled?: boolean
  onChange: (next: boolean) => void
  name: string
}) {
  return (
    <label className="utility-switch-hit">
      <input
        type="checkbox"
        className="set-toggle"
        role="switch"
        aria-checked={checked}
        aria-labelledby={`setting-${name}-label`}
        data-setting-toggle={name}
        checked={checked}
        disabled={disabled}
        onChange={(event) => onChange(event.target.checked)}
      />
    </label>
  )
}

function Row({
  settingKey,
  label,
  hint,
  children,
  note,
}: {
  settingKey: string
  label: string
  hint: string
  children: ReactNode
  note?: string
}) {
  return (
    <div className="set-row" data-setting-row={settingKey}>
      <div className="set-text">
        <span className="set-label" id={`setting-${settingKey}-label`}>{label}</span>
        <span className="set-hint">{hint}</span>
        {note ? <span className="set-note">{note}</span> : null}
      </div>
      <div className="set-control">{children}</div>
    </div>
  )
}

/**
 * 设置页（T58）：8 个分类，控件全部接 `GET / PUT /api/settings`。
 *
 * 写入规则（T57 §2.5）：
 *  - 每次只发改过的字段（单字段 PUT），响应是引擎回读的**全量快照**，用它整体替换本地值；
 *  - 引擎校验失败（400）时本地回到写入前的值，并把 `code/message` 显示在页脚；
 *  - 取值范围全部来自响应的 `options`，不在前端硬编码上下限。
 *
 * 「关于」分类是只读的：它复用关于页的内容（GET /health + /api/storage/usage）。
 */
export function SettingsPage({
  info,
  value,
  loading,
  error,
  onReload,
  onUpdated,
  onNotify,
  initialCategory = 'appearance',
}: SettingsPageProps) {
  const client = useMemo(() => (info ? createEngineClient(info) : null), [info])
  const [category, setCategory] = useState<SettingsCategoryId>(initialCategory)
  const [draft, setDraft] = useState<WireSettingsResponse | null>(value)
  const [save, setSave] = useState<SaveState>({ key: null, error: null, savedAt: null })
  const [directoryDraft, setDirectoryDraft] = useState('')


  useEffect(() => {
    if (value) setDraft(value)
    setDirectoryDraft(value?.settings.downloadDirectory ?? '')
  }, [value])

  // 从「下载」页的「打开设置 · 下载」进来时切到对应分类（同一屏内切分类，不跳转）。
  useEffect(() => {
    setCategory(initialCategory)
  }, [initialCategory])

  const current = draft

  const patch = useCallback(
    async (key: string, body: SettingsPatch) => {
      if (!client || !current) return
      const before = current
      setDraft(applyPatch(current, body))
      setSave({ key, error: null, savedAt: save.savedAt })
      try {
        const response = await client.updateSettings(body)
        let next = response
        // 定时更新的 nextRunAt 由调度器在写入之后异步填；PUT 响应里可能还是 null。
        // 等 0.8s 再读一次快照（只在这一组字段上多一次请求，其余字段一次 PUT 就够）。
        if (body.scheduledUpdate) {
          await new Promise((resolve) => window.setTimeout(resolve, 800))
          try {
            next = await client.settings()
          } catch {
            next = response
          }
        }
        setDraft(next)
        onUpdated(next)
        setSave({ key: null, error: null, savedAt: Date.now() })
      } catch (caught) {
        setDraft(before)
        setSave({ key: null, error: describeError(caught), savedAt: save.savedAt })
        onNotify('设置未保存，已恢复原值。请重新选择或查看保存失败原因。')
      }
    },
    [client, current, onNotify, onUpdated, save.savedAt],
  )

  const reload = useCallback(() => {
    setSave({ key: null, error: null, savedAt: null })
    onReload()
  }, [onReload])

  const def = SETTINGS_CATEGORIES.find((item) => item.id === category) ?? SETTINGS_CATEGORIES[0]
  const options = current?.options
  const settings = current?.settings
  const schedule = current?.scheduledUpdate

  const columnChoices = options
    ? Array.from(
        { length: Math.max(1, options.libraryColumnsMax - options.libraryColumnsMin + 1) },
        (_, index) => options.libraryColumnsMin + index,
      )
    : []
  const zoomChoices = options
    ? (() => {
        const values: number[] = []
        const min = Math.max(1, options.readerMaxZoomMin)
        const max = Math.max(min, options.readerMaxZoomMax)
        for (let value = min; value <= max + 0.001; value += 0.5) values.push(Math.round(value * 10) / 10)
        if (settings && !values.includes(settings.readerMaxZoom)) values.push(settings.readerMaxZoom)
        return values.sort((a, b) => a - b)
      })()
    : []

  const concurrencyChoices = (min: number, max: number) =>
    Array.from({ length: Math.max(1, max - min + 1) }, (_, index) => min + index)

  const saveStatus = (
    <span
      className={save.error ? 'save-status is-error' : save.key ? 'save-status is-busy' : 'save-status'}
      data-settings-save={save.error ? 'error' : save.key ? 'saving' : save.savedAt ? 'saved' : 'idle'}
      data-settings-saved-at={save.savedAt ?? ''}
      role="status"
    >
      {save.key
        ? '正在保存…'
        : save.error
          ? '未保存，已恢复到修改前的设置'
          : save.savedAt
            ? `已保存 · ${formatDateTime(save.savedAt)}`
            : ''}
    </span>
  )

  return (
    <div
      className="content-column more-column settings-column utility-page"
      data-content-column
      data-view="list"
      data-settings-page
      data-settings-category={category}
      data-settings-state={loading ? 'loading' : error ? 'error' : current ? 'ready' : 'loading'}
    >
      <header className="page-head settings-head">
        <p className="page-eyebrow">SETTINGS · 设置</p>
        <h2 className="page-head-title">设置</h2>
        <p className="page-head-sub">
          调整书架、阅读和外观。大多数设置会自动保存；更改下载目录后请点「保存目录」。
        </p>
      </header>

      {loading && !current && <PageLoading label="正在读取设置" endpoint="GET /api/settings" />}

      {error && !current && <PageError title="设置读取失败" error={error} onRetry={reload} />}

      {current && settings && options ? (
        <div className="settings-shell">
          <nav className="settings-nav" aria-label="设置分类">
            {SETTINGS_CATEGORIES.map((item) => (
              <button
                type="button"
                key={item.id}
                className={item.id === category ? 'settings-nav-item is-active' : 'settings-nav-item'}
                aria-current={item.id === category ? 'true' : undefined}
                data-settings-nav={item.id}
                onClick={() => setCategory(item.id)}
              >
                <span className="settings-nav-icon" aria-hidden="true"><Icon name={item.icon} size={17} /></span>
                <span className="settings-nav-text">
                  <span className="settings-nav-label">{item.label}</span>
                  <span className="settings-nav-sub">{item.sub}</span>
                </span>
              </button>
            ))}
          </nav>

          <section className="settings-pane" data-settings-pane={category}>
            <header className="settings-pane-head">
              <h3>{def.label}</h3>
              <p>{def.sub}</p>
            </header>

            {category === 'appearance' && (
              <div className="set-rows">
                <Row
                  settingKey="themeMode"
                  label="主题模式"
                  hint="桌面版选择「跟随系统」时使用深色；也可手动切换到浅色。"
                >
                  <div className="seg-choices" role="radiogroup" aria-label="主题模式">
                    {THEME_MODE_OPTIONS.map((option) => (
                      <button
                        type="button"
                        key={option.key}
                        role="radio"
                        aria-checked={settings.themeMode === option.key}
                        className={settings.themeMode === option.key ? 'seg-choice is-active' : 'seg-choice'}
                        data-setting-choice="themeMode"
                        data-choice={option.key}
                        onClick={() => void patch('themeMode', { themeMode: option.key })}
                      >
                        {option.label}
                      </button>
                    ))}
                  </div>
                </Row>

                <Row
                  settingKey="themePreset"
                  label="主题预设"
                  hint="为按钮、选中状态和角标选择颜色。"
                >
                  <div className="preset-grid" role="radiogroup" aria-label="主题预设">
                    {THEME_PRESET_OPTIONS.map((option) => (
                      <button
                        type="button"
                        key={option.key}
                        role="radio"
                        aria-checked={settings.themePreset === option.key}
                        className={
                          settings.themePreset === option.key ? 'preset-card is-active' : 'preset-card'
                        }
                        data-setting-choice="themePreset"
                        data-choice={option.key}
                        onClick={() => void patch('themePreset', { themePreset: option.key })}
                      >
                        <span
                          className="preset-swatch"
                          style={{
                            background:
                              option.key === 'custom' ? hexFromArgb(settings.customThemeSeed) : option.swatch,
                          }}
                          aria-hidden="true"
                        />
                        <span className="preset-label">{option.label}</span>
                      </button>
                    ))}
                  </div>
                </Row>

                <Row
                  settingKey="customThemeSeed"
                  label="自定义颜色"
                  hint="选择颜色后自动切换到「自定义」预设。"
                >
                  <input
                    type="color"
                    className="color-input"
                    data-setting-color="customThemeSeed"
                    aria-labelledby="setting-customThemeSeed-label"
                    value={`#${(settings.customThemeSeed & 0xffffff).toString(16).padStart(6, '0')}`}
                    onChange={(event) => {
                      const hex = event.target.value.replace('#', '')
                      const argb = (0xff000000 + Number.parseInt(hex, 16)) >>> 0
                      void patch('customThemeSeed', { customThemeSeed: argb, themePreset: 'custom' })
                    }}
                  />
                </Row>

                <Row
                  settingKey="amoledDark"
                  label="纯黑深色"
                  hint="仅在深色模式下使用纯黑背景。"
                >
                  <Toggle
                    name="amoledDark"
                    checked={settings.amoledDark}
                    onChange={(next) => void patch('amoledDark', { amoledDark: next })}
                  />
                </Row>

                <Row
                  settingKey="panoramaCovers"
                  label="全景封面"
                  hint="在书架上以横幅代替竖版封面。"
                >
                  <Toggle
                    name="panoramaCovers"
                    checked={settings.panoramaCovers}
                    onChange={(next) => void patch('panoramaCovers', { panoramaCovers: next })}
                  />
                </Row>
              </div>
            )}

            {category === 'library' && (
              <div className="set-rows">
                <Row
                  settingKey="libraryColumns"
                  label="书架列数"
                  hint="自适应会随窗口宽度调整列数。"
                >
                  <select
                    className="text-input"
                    data-setting-select="libraryColumns"
                    aria-labelledby="setting-libraryColumns-label"
                    value={String(settings.libraryColumns)}
                    onChange={(event) =>
                      void patch('libraryColumns', { libraryColumns: Number.parseInt(event.target.value, 10) })
                    }
                  >
                    {columnChoices.map((count) => (
                      <option key={count} value={count}>
                        {count === 0 ? '自适应' : `${count} 列`}
                      </option>
                    ))}
                  </select>
                </Row>

                <Row settingKey="showUnreadBadges" label="未读角标" hint="封面右上角的未读数；0 时不显示。">
                  <Toggle
                    name="showUnreadBadges"
                    checked={settings.showUnreadBadges}
                    onChange={(next) => void patch('showUnreadBadges', { showUnreadBadges: next })}
                  />
                </Row>

                <Row settingKey="libraryLocalBadge" label="本地角标" hint="本地导入的作品显示「本地」。">
                  <Toggle
                    name="libraryLocalBadge"
                    checked={settings.libraryLocalBadge}
                    onChange={(next) => void patch('libraryLocalBadge', { libraryLocalBadge: next })}
                  />
                </Row>

                <Row settingKey="libraryDownloadBadge" label="下载角标" hint="有已下载章节时，在封面显示数量。">
                  <Toggle
                    name="libraryDownloadBadge"
                    checked={settings.libraryDownloadBadge}
                    onChange={(next) => void patch('libraryDownloadBadge', { libraryDownloadBadge: next })}
                  />
                </Row>

                <Row settingKey="libraryLanguageBadge" label="语言角标" hint="封面左上角的 ZH / JA / EN。">
                  <Toggle
                    name="libraryLanguageBadge"
                    checked={settings.libraryLanguageBadge}
                    onChange={(next) => void patch('libraryLanguageBadge', { libraryLanguageBadge: next })}
                  />
                </Row>

                <Row settingKey="librarySourceBadge" label="来源名" hint="卡片副标题里的来源名（关掉只留作者）。">
                  <Toggle
                    name="librarySourceBadge"
                    checked={settings.librarySourceBadge}
                    onChange={(next) => void patch('librarySourceBadge', { librarySourceBadge: next })}
                  />
                </Row>

                <Row settingKey="libraryCategoryLabels" label="分类标签" hint="在书架卡片上显示作品所属的分类。">
                  <Toggle
                    name="libraryCategoryLabels"
                    checked={settings.libraryCategoryLabels}
                    onChange={(next) => void patch('libraryCategoryLabels', { libraryCategoryLabels: next })}
                  />
                </Row>

                <p className="set-footnote">
                  书架的布局、筛选与排序可以直接在书架页调整。
                </p>
              </div>
            )}

            {category === 'reader' && (
              <div className="set-rows">
                <Row
                  settingKey="readerMode"
                  label="默认阅读模式"
                  hint="作品没有单独设过模式时用它。阅读器里改模式是按作品记住的（不写这里）；方向由模式本身决定（左到右 / 右到左）。"
                >
                  <div className="seg-choices" role="radiogroup" aria-label="默认阅读模式">
                    {READER_CONCRETE_MODE_OPTIONS.map((option) => (
                      <button
                        type="button"
                        key={option.key}
                        role="radio"
                        aria-checked={settings.readerMode === option.key}
                        className={settings.readerMode === option.key ? 'seg-choice is-active' : 'seg-choice'}
                        data-setting-choice="readerMode"
                        data-choice={option.key}
                        onClick={() => void patch('readerMode', { readerMode: option.key })}
                      >
                        {option.label}
                      </button>
                    ))}
                  </div>
                </Row>

                <Row
                  settingKey="tapZoneMode"
                  label="点击区域"
                  hint="单页模式下点左右区域翻页；三分区时中间区域隐藏/显示工具栏。"
                >
                  <select
                    className="text-input"
                    data-setting-select="tapZoneMode"
                    aria-labelledby="setting-tapZoneMode-label"
                    value={settings.tapZoneMode}
                    onChange={(event) => void patch('tapZoneMode', { tapZoneMode: event.target.value })}
                  >
                    <option value="thirds">左右三分区（中间切换工具栏）</option>
                    <option value="halves">左右半屏</option>
                    <option value="disabled">关闭点击翻页</option>
                  </select>
                </Row>

                <Row
                  settingKey="readerMaxZoom"
                  label="最大缩放"
                  hint="阅读器里可用 ± 或 Ctrl+滚轮放大，上限就是这里选的倍数。"
                >
                  <select
                    className="text-input"
                    data-setting-select="readerMaxZoom"
                    aria-labelledby="setting-readerMaxZoom-label"
                    value={String(settings.readerMaxZoom)}
                    onChange={(event) =>
                      void patch('readerMaxZoom', { readerMaxZoom: Number.parseFloat(event.target.value) })
                    }
                  >
                    {zoomChoices.map((value) => (
                      <option key={value} value={value}>
                        {Number.isInteger(value) ? `${value}×` : `${value.toFixed(1)}×`}
                      </option>
                    ))}
                  </select>
                </Row>

                <p className="set-footnote">
                  在阅读器中临时切换模式或缩放，不会改变这里的默认值。
                </p>
              </div>
            )}

            {category === 'downloads' && (
              <div className="set-rows">
                <Row
                  settingKey="downloadConcurrency"
                  label="下载并发数"
                  hint="保存允许同时下载的任务数。桌面版暂不支持新建下载任务。"
                >
                  <select
                    className="text-input"
                    data-setting-select="downloadConcurrency"
                    aria-labelledby="setting-downloadConcurrency-label"
                    value={String(settings.downloadConcurrency)}
                    onChange={(event) =>
                      void patch('downloadConcurrency', {
                        downloadConcurrency: Number.parseInt(event.target.value, 10),
                      })
                    }
                  >
                    {concurrencyChoices(options.downloadConcurrencyMin, options.downloadConcurrencyMax).map(
                      (count) => (
                        <option key={count} value={count}>
                          {count}
                        </option>
                      ),
                    )}
                  </select>
                </Row>

                <Row
                  settingKey="downloadDirectory"
                  label="下载目录"
                  hint="填写完整路径，留空使用默认目录。下次启动后生效。"
                >
                  <div className="inline-form">
                    <input
                      className="text-input"
                      type="text"
                      spellCheck={false}
                      data-setting-text="downloadDirectory"
                      aria-labelledby="setting-downloadDirectory-label"
                      value={directoryDraft}
                      placeholder="（默认：数据目录下的 downloads）"
                      onChange={(event) => setDirectoryDraft(event.target.value)}
                    />
                    <button
                      type="button"
                      className="btn-ghost"
                      data-setting-save="downloadDirectory"
                      onClick={() => void patch('downloadDirectory', { downloadDirectory: directoryDraft.trim() })}
                    >
                      保存目录
                    </button>
                  </div>
                </Row>
                <p className="set-footnote">
                  已保存目录：<code>{settings.downloadDirectory ?? '（未设置，使用默认目录）'}</code>
                </p>
              </div>
            )}

            {category === 'browse' && (
              <div className="set-rows">
                <Row
                  settingKey="searchConcurrency"
                  label="全局搜索并发数（未实现）"
                  hint="可保存此值，但不会影响单个来源内的搜索。"
                >
                  <select
                    className="text-input"
                    data-setting-select="searchConcurrency"
                    aria-labelledby="setting-searchConcurrency-label"
                    value={String(settings.searchConcurrency)}
                    onChange={(event) =>
                      void patch('searchConcurrency', {
                        searchConcurrency: Number.parseInt(event.target.value, 10),
                      })
                    }
                  >
                    {concurrencyChoices(options.searchConcurrencyMin, options.searchConcurrencyMax).map((count) => (
                      <option key={count} value={count}>
                        {count}
                      </option>
                    ))}
                  </select>
                </Row>
                <p className="set-footnote" data-setting-note="searchConcurrency">
                  要找某个来源的作品，请在「浏览」中打开该来源，再输入关键词。
                </p>
              </div>
            )}

            {category === 'advanced' && schedule && (
              <div className="set-rows">
                <Row
                  settingKey="scheduledUpdate.enabled"
                  label="定时检查更新"
                  hint="应用运行时，按设定的间隔检查书架更新。"
                >
                  <Toggle
                    name="scheduledUpdate.enabled"
                    checked={schedule.enabled}
                    onChange={(next) => void patch('scheduledUpdate', { scheduledUpdate: { enabled: next } })}
                  />
                </Row>

                <Row
                  settingKey="scheduledUpdate.intervalHours"
                  label="检查间隔"
                  hint="两次自动检查之间的时间。"
                >
                  <select
                    className="text-input"
                    data-setting-select="scheduledUpdate.intervalHours"
                    aria-labelledby="setting-scheduledUpdate.intervalHours-label"
                    value={String(schedule.intervalHours)}
                    onChange={(event) =>
                      void patch('scheduledUpdate', {
                        scheduledUpdate: { intervalHours: Number.parseInt(event.target.value, 10) },
                      })
                    }
                  >
                    {options.scheduledUpdateIntervalHours.map((hours) => (
                      <option key={hours} value={hours}>
                        {hours} 小时
                      </option>
                    ))}
                  </select>
                </Row>

                <div className="set-readonly" data-setting-readonly="scheduledUpdate">
                  <span>上次检查：{schedule.lastRunAt ? formatDateTime(schedule.lastRunAt) : '从未'}</span>
                  <span>下次检查：{schedule.nextRunAt ? formatDateTime(schedule.nextRunAt) : '未排期'}</span>
                </div>

                <TechnicalDetails label="旧版引导状态">
                  <div className="set-readonly" data-setting-readonly="onboardingDone">
                  <span>
                    引导完成标记：<strong>{settings.onboardingDone ? '已完成' : '未完成'}</strong>
                  </span>
                  <span className="set-hint-inline">
                    这是旧版引导页保存的状态，不影响当前版本。
                  </span>
                  </div>
                </TechnicalDetails>
              </div>
            )}

            {category === 'privacy' && (
              <div className="set-rows">
                <Row
                  settingKey="incognitoMode"
                  label="无痕模式"
                  hint="开启后不保存新的阅读历史、页码或已读状态。已有记录不会被清除。"
                >
                  <Toggle
                    name="incognitoMode"
                    checked={settings.incognitoMode}
                    onChange={(next) => void patch('incognitoMode', { incognitoMode: next })}
                  />
                </Row>
                <p className="set-footnote">
                  无痕模式不会加密本地数据。共用电脑时，离开前请锁定系统账户。
                </p>
              </div>
            )}

            {category === 'about' && (
              <div className="settings-about">
                <AboutContent info={info} compact />
              </div>
            )}

            <footer className="settings-footer">
              {saveStatus}
              {save.error && <TechnicalDetails label="查看保存失败原因"><p>{save.error.message}</p>{save.error.detail && <pre>{save.error.detail}</pre>}</TechnicalDetails>}
            </footer>
          </section>
        </div>
      ) : null}
    </div>
  )
}

import { useEffect, useId, useRef, useState } from 'react'
import {
  READER_COLOR_FILTER_MODES,
  READER_IMAGE_SCALE_OPTIONS,
  READER_MODE_OPTIONS,
  READER_PAGE_LAYOUT_OPTIONS,
  READER_THEME_OPTIONS,
  READER_WEBTOON_SCALE_OPTIONS,
  argbFromRgbHex,
  isStripMode,
  rgbHexFromArgb,
} from '../lib/settings'
import type {
  ReaderColorFilterModeKey,
  ReaderImageScaleKey,
  ReaderModeKey,
  ReaderPageLayoutKey,
  ReaderThemeKey,
  ReaderWebtoonScaleKey,
} from '../lib/settings'

/**
 * 阅读设置面板（T79）——对齐上游阅读器内的「阅读模式」页
 * （`ReadingModePage`：本作品模式 + 页面布局 + 双页切分）。
 *
 * 与上游一致的分工：
 *  - **阅读模式按作品**存（`mangas.viewer`，`PUT /api/reader/mode`），选「跟随默认」会清回 0；
 *  - **页面布局 / 双页切分 / 反向是全局偏好**（上游 `page_layout`、`pref_dual_page_split`、
 *    `pref_dual_page_invert`），走 `PUT /api/settings`；
 *  - 面板本身不读也不写进度：它只调父组件给的回调，父组件负责落库与本地状态。
 *
 * 纯展示组件：所有状态与请求都在 `ReaderScreen`，这里只负责「点哪个、当前选中哪个」。
 */

interface ReaderSettingsPanelProps {
  open: boolean
  onClose: () => void
  /** 当前正在用的具体模式（`default` 不会出现在这里）。 */
  mode: ReaderModeKey
  /** 这部作品自己存的模式；`null` = 没有（面板显示「跟随默认」选中）。 */
  viewerMode: ReaderModeKey | null
  /** 全局默认模式：用于「跟随默认」后面的说明。 */
  defaultMode: ReaderModeKey
  layout: ReaderPageLayoutKey
  split: boolean
  invert: boolean
  /** T80: 图像缩放（只对翻页模式生效）。 */
  imageScale: ReaderImageScaleKey
  /** T81: 阅读器主题与显示页码（「通用」页签）。 */
  theme: ReaderThemeKey
  showPageNumber: boolean
  /** T82: 裁剪白边（只对翻页模式生效）。 */
  cropBorders: boolean
  /** T83: 灰度 / 反色（「自定义滤镜」页签）。 */
  grayscale: boolean
  invertedColors: boolean
  /** T84: 自定义颜色滤镜（开关 / ARGB / 混合模式）。 */
  colorFilter: boolean
  colorFilterValue: number
  colorFilterMode: ReaderColorFilterModeKey
  /** T86: 长条模式的图像缩放（只对长条两种模式生效）。 */
  webtoonScale: ReaderWebtoonScaleKey
  busy: boolean
  error: string | null
  onSelectMode: (key: ReaderModeKey) => void
  onSelectLayout: (key: ReaderPageLayoutKey) => void
  onToggleSplit: (next: boolean) => void
  onToggleInvert: (next: boolean) => void
  onSelectImageScale: (key: ReaderImageScaleKey) => void
  onSelectTheme: (key: ReaderThemeKey) => void
  onTogglePageNumber: (next: boolean) => void
  onToggleCropBorders: (next: boolean) => void
  onToggleGrayscale: (next: boolean) => void
  onToggleInvertedColors: (next: boolean) => void
  onToggleColorFilter: (next: boolean) => void
  onSelectColorFilterValue: (argb: number) => void
  onSelectColorFilterMode: (key: ReaderColorFilterModeKey) => void
  onSelectWebtoonScale: (key: ReaderWebtoonScaleKey) => void
}

function labelOfMode(key: ReaderModeKey): string {
  return READER_MODE_OPTIONS.find((option) => option.key === key)?.label ?? key
}

export function ReaderSettingsPanel({
  open, onClose, mode, viewerMode, defaultMode, layout, split, invert, imageScale,
  theme, showPageNumber, cropBorders, grayscale, invertedColors,
  colorFilter, colorFilterValue, colorFilterMode, webtoonScale, busy, error,
  onSelectMode, onSelectLayout, onToggleSplit, onToggleInvert, onSelectImageScale,
  onSelectTheme, onTogglePageNumber, onToggleCropBorders, onToggleGrayscale, onToggleInvertedColors,
  onToggleColorFilter, onSelectColorFilterValue, onSelectColorFilterMode, onSelectWebtoonScale,
}: ReaderSettingsPanelProps) {
  const dialog = useRef<HTMLDialogElement>(null)
  const titleId = useId()
  const groupId = useId()
  const paged = !isStripMode(mode)
  /** 上游阅读设置对话框的第一页就是「阅读模式」，这里默认也停在这一页。 */
  const [tab, setTab] = useState<'mode' | 'general' | 'filter'>('mode')

  useEffect(() => {
    const element = dialog.current
    if (!element) return
    if (open && !element.open) element.showModal()
    if (!open && element.open) element.close()
  }, [open])

  return (
    <dialog
      ref={dialog}
      className="reader-jump-dialog reader-settings-dialog"
      aria-labelledby={titleId}
      data-reader-settings-panel={open ? 'open' : 'closed'}
      onClose={onClose}
      onCancel={(event) => { event.preventDefault(); onClose() }}
    >
      <header className="reader-jump-head">
        <h3 id={titleId}>阅读设置</h3>
        <button type="button" className="btn-ghost" data-action="reader-settings-close" onClick={onClose}>
          关闭
        </button>
      </header>

      {/* 上游这个对话框是「阅读模式 / 通用 / 自定义滤镜」三页；这里做前两页，滤镜还没有。 */}
      <div className="reader-settings-tabs" role="tablist" aria-label="阅读设置页签">
        <button
          type="button"
          role="tab"
          aria-selected={tab === 'mode'}
          className={tab === 'mode' ? 'reader-settings-tab is-active' : 'reader-settings-tab'}
          data-reader-settings-tab="mode"
          onClick={() => setTab('mode')}
        >
          阅读模式
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={tab === 'general'}
          className={tab === 'general' ? 'reader-settings-tab is-active' : 'reader-settings-tab'}
          data-reader-settings-tab="general"
          onClick={() => setTab('general')}
        >
          通用
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={tab === 'filter'}
          className={tab === 'filter' ? 'reader-settings-tab is-active' : 'reader-settings-tab'}
          data-reader-settings-tab="filter"
          onClick={() => setTab('filter')}
        >
          自定义滤镜
        </button>
      </div>

      {tab === 'filter' && (
        <section className="reader-settings-section" aria-labelledby={`${groupId}-filter`}>
          <h4 id={`${groupId}-filter`} className="reader-settings-heading">页面滤镜</h4>
          <label className="reader-settings-toggle">
            <input
              type="checkbox"
              checked={grayscale}
              disabled={busy}
              data-reader-toggle="grayscale"
              onChange={(event) => onToggleGrayscale(event.target.checked)}
            />
            <span>灰度（看起来像黑白印刷）</span>
          </label>
          <label className="reader-settings-toggle">
            <input
              type="checkbox"
              checked={invertedColors}
              disabled={busy}
              data-reader-toggle="invert"
              onChange={(event) => onToggleInvertedColors(event.target.checked)}
            />
            <span>反色（深底浅图，夜读省眼）</span>
          </label>
          <p className="reader-note reader-settings-note">
            两项可以同时开；滤镜只作用于页面图片，不动工具栏与页码。上游这一页还有「自定义亮度」与
            「自定义颜色滤镜（RGBA + 混合模式）」：前者是手机屏幕亮度，后者需要在每页上叠一层混合图层，
            桌面端这轮没做。
          </p>

          <h4 className="reader-settings-heading reader-settings-subheading">自定义颜色滤镜</h4>
          <label className="reader-settings-toggle">
            <input
              type="checkbox"
              checked={colorFilter}
              disabled={busy}
              data-reader-toggle="color-filter"
              onChange={(event) => onToggleColorFilter(event.target.checked)}
            />
            <span>给页面叠一层颜色（混合模式见下）</span>
          </label>
          {colorFilter && (
            <>
              <div className="reader-color-row">
                <label className="reader-color-label" htmlFor={`${groupId}-color`}>颜色</label>
                <input
                  id={`${groupId}-color`}
                  type="color"
                  className="reader-color-input"
                  value={rgbHexFromArgb(colorFilterValue)}
                  disabled={busy}
                  data-reader-color-filter-value
                  onChange={(event) => onSelectColorFilterValue(argbFromRgbHex(event.target.value, (colorFilterValue >>> 24) & 0xff))}
                />
                <label className="reader-color-label" htmlFor={`${groupId}-alpha`}>透明度</label>
                <input
                  id={`${groupId}-alpha`}
                  type="range"
                  min={0}
                  max={255}
                  step={1}
                  className="reader-color-range"
                  value={(colorFilterValue >>> 24) & 0xff}
                  disabled={busy}
                  data-reader-color-filter-alpha
                  onChange={(event) => onSelectColorFilterValue(argbFromRgbHex(rgbHexFromArgb(colorFilterValue), Number(event.target.value)))}
                />
                <span className="reader-color-alpha">{(colorFilterValue >>> 24) & 0xff}</span>
              </div>
              <div className="seg-choices" role="radiogroup" aria-label="颜色滤镜混合模式">
                {READER_COLOR_FILTER_MODES.map((option) => {
                  const selected = colorFilterMode === option.key
                  return (
                    <button
                      type="button"
                      key={option.key}
                      role="radio"
                      aria-checked={selected}
                      className={selected ? 'seg-choice is-active' : 'seg-choice'}
                      data-reader-setting-choice="color-mode"
                      data-choice={option.key}
                      disabled={busy}
                      onClick={() => onSelectColorFilterMode(option.key)}
                    >
                      {option.label}
                    </button>
                  )
                })}
              </div>
              {((colorFilterValue >>> 24) & 0xff) === 0 && (
                <p className="reader-note reader-settings-note">透明度为 0 时看不出效果——把上面的滑块拉起来。</p>
              )}
            </>
          )}
        </section>
      )}

      {tab === 'general' && (
        <>
          <section className="reader-settings-section" aria-labelledby={`${groupId}-theme`}>
            <h4 id={`${groupId}-theme`} className="reader-settings-heading">阅读器主题</h4>
            <div className="seg-choices" role="radiogroup" aria-label="阅读器主题">
              {READER_THEME_OPTIONS.map((option) => {
                const selected = theme === option.key
                return (
                  <button
                    type="button"
                    key={option.key}
                    role="radio"
                    aria-checked={selected}
                    className={selected ? 'seg-choice is-active' : 'seg-choice'}
                    data-reader-setting-choice="theme"
                    data-choice={option.key}
                    disabled={busy}
                    onClick={() => onSelectTheme(option.key)}
                  >
                    {option.label}
                  </button>
                )
              })}
            </div>
            <p className="reader-note reader-settings-note">
              阅读区背景色，独立于应用主题（上游同款）；「自动」按当前页的平均亮度在黑 / 白之间选。
            </p>

            <label className="reader-settings-toggle">
              <input
                type="checkbox"
                checked={showPageNumber}
                disabled={busy}
                data-reader-toggle="page-number"
                onChange={(event) => onTogglePageNumber(event.target.checked)}
              />
              <span>显示页码（阅读区右下角的「第 N / M 页」）</span>
            </label>

            <p className="reader-note reader-settings-note">
              全屏、保持屏幕常亮、刘海屏、长按阅读是手机侧的开关，桌面端没有对应行为，这里不列。
            </p>
          </section>
        </>
      )}

      {tab === 'mode' && (
      <>
      <section className="reader-settings-section" aria-labelledby={groupId}>
        <h4 id={groupId} className="reader-settings-heading">阅读模式（本作品）</h4>
        <div className="seg-choices" role="radiogroup" aria-label="阅读模式">
          {READER_MODE_OPTIONS.map((option) => {
            const selected = option.key === 'default' ? viewerMode === null : viewerMode === option.key
            const label = option.key === 'default' ? `跟随默认（${labelOfMode(defaultMode)}）` : option.label
            return (
              <button
                type="button"
                key={option.key}
                role="radio"
                aria-checked={selected}
                className={selected ? 'seg-choice is-active' : 'seg-choice'}
                data-reader-setting-choice="mode"
                data-choice={option.key}
                disabled={busy}
                onClick={() => onSelectMode(option.key)}
              >
                {label}
              </button>
            )
          })}
        </div>
        <p className="reader-note reader-settings-note">
          模式按作品记住（存在书架条目上，重新打开仍是这个模式）；「跟随默认」会清回
          设置页里的默认阅读模式（当前：{labelOfMode(defaultMode)}）。
        </p>
      </section>

      {paged ? (
        <section className="reader-settings-section" aria-labelledby={`${groupId}-layout`}>
          <h4 id={`${groupId}-layout`} className="reader-settings-heading">页面布局</h4>
          <div className="seg-choices" role="radiogroup" aria-label="页面布局">
            {READER_PAGE_LAYOUT_OPTIONS.map((option) => {
              const selected = layout === option.key
              return (
                <button
                  type="button"
                  key={option.key}
                  role="radio"
                  aria-checked={selected}
                  className={selected ? 'seg-choice is-active' : 'seg-choice'}
                  data-reader-setting-choice="layout"
                  data-choice={option.key}
                  disabled={busy}
                  onClick={() => onSelectLayout(option.key)}
                >
                  {option.label}
                </button>
              )
            })}
          </div>
          <p className="reader-note reader-settings-note">
            双页：并排两页，跨页宽图（宽 &gt; 高）仍独占一屏。自动：窗口比高度宽时并排。
          </p>

          <label className="reader-settings-toggle">
            <input
              type="checkbox"
              checked={split}
              disabled={busy}
              data-reader-toggle="split"
              onChange={(event) => onToggleSplit(event.target.checked)}
            />
            <span>双页切分（跨页宽图按左右两半显示）</span>
          </label>
          {split && (
            <label className="reader-settings-toggle">
              <input
                type="checkbox"
                checked={invert}
                disabled={busy}
                data-reader-toggle="invert"
                onChange={(event) => onToggleInvert(event.target.checked)}
              />
              <span>双页切分顺序反向（从右到左默认先读右半，勾上后先读左半）</span>
            </label>
          )}

          <h4 className="reader-settings-heading reader-settings-subheading">图像缩放</h4>
          <div className="seg-choices" role="radiogroup" aria-label="图像缩放">
            {READER_IMAGE_SCALE_OPTIONS.map((option) => {
              const selected = imageScale === option.key
              return (
                <button
                  type="button"
                  key={option.key}
                  role="radio"
                  aria-checked={selected}
                  className={selected ? 'seg-choice is-active' : 'seg-choice'}
                  data-reader-setting-choice="image-scale"
                  data-choice={option.key}
                  disabled={busy}
                  onClick={() => onSelectImageScale(option.key)}
                >
                  {option.label}
                </button>
              )
            })}
          </div>
          <p className="reader-note reader-settings-note">
            适应屏幕：整页放进视野；适应宽度 / 适应高度：一边铺满、另一边滚动；原始尺寸：按图片像素；
            拉伸：填满并改变比例。放大（± / Ctrl+滚轮）时以放大倍率为准。
          </p>

          <label className="reader-settings-toggle">
            <input
              type="checkbox"
              checked={cropBorders}
              disabled={busy}
              data-reader-toggle="crop"
              onChange={(event) => onToggleCropBorders(event.target.checked)}
            />
            <span>裁剪白边（先裁掉页面四周统一的浅色边框再适配）</span>
          </label>
          <p className="reader-note reader-settings-note">
            只对翻页模式生效；「拉伸」档不裁。长条模式在上游是另一组开关，这里暂未提供。
          </p>
        </section>
      ) : (
        <>
          <section className="reader-settings-section">
            <h4 className="reader-settings-heading">长条图像缩放</h4>
            <div className="seg-choices" role="radiogroup" aria-label="长条图像缩放">
              {READER_WEBTOON_SCALE_OPTIONS.map((option) => {
                const selected = webtoonScale === option.key
                return (
                  <button
                    type="button"
                    key={option.key}
                    role="radio"
                    aria-checked={selected}
                    className={selected ? 'seg-choice is-active' : 'seg-choice'}
                    data-reader-setting-choice="webtoon-scale"
                    data-choice={option.key}
                    disabled={busy}
                    onClick={() => onSelectWebtoonScale(option.key)}
                  >
                    {option.label}
                  </button>
                )
              })}
            </div>
            <p className="reader-note reader-settings-note">
              「适应宽度」是原来的按宽度铺；其余档位把页面宽度定成「视口高 × 比例」，让一屏看起来是
              4:3 / 3:2 / 16:9 / 20:9（上游 `webtoonScaleType`）。页面布局与双页切分只对翻页模式生效。
            </p>
          </section>
        </>
      )}
      </>
      )}

      {error && (
        <p className="reader-note reader-settings-error" role="alert" data-reader-settings-error>
          {error}
        </p>
      )}

      <p className="reader-jump-help">
        模式按作品保存；页面布局与双页切分是全局设置，与上游一致。
      </p>
    </dialog>
  )
}

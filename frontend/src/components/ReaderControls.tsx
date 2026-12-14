import { useId, useRef } from 'react'
import { READER_MODE_OPTIONS, isStripMode } from '../lib/settings'
import type { ReaderModeKey, ReaderPageLayoutKey } from '../lib/settings'
import { Icon } from './Icon'

/** Reader-only controls. Navigation always delegates to the same page/exit handlers as the
 * keyboard and the strip; this component never reads or writes progress on its own. */
interface ReaderControlsProps {
  index: number
  count: number
  resumeIndex: number | null
  /** T79: one of the six upstream modes (the concrete one in use). */
  mode: ReaderModeKey
  direction: 'ltr' | 'rtl'
  /** T79: 页面布局 + 生效状态，用于 HUD 上的说明（双页时翻页一次两张）。 */
  pageLayout: ReaderPageLayoutKey
  doubleOn: boolean
  split: boolean
  /** T73: current zoom and its setting-defined ceiling. */
  zoom: number
  maxZoom: number
  onZoom: (next: number) => void
  /** T74: neighbouring chapters (null at the ends). */
  previousChapter: string | null
  nextChapter: string | null
  onPreviousChapter?: () => void
  onNextChapter?: () => void
  chapterPosition: string | null
  saving: string
  saveLabel: string
  saveDetail: string | undefined
  exiting: boolean
  onJump: (index: number) => void
  onExit: () => void
  /** T79: 翻页按钮走阅读器自己的 advance（双页/切分时一步 = 一屏，和点击区、键盘同一套语义）。 */
  onPrev: () => void
  onNext: () => void
  /** T79: 打开阅读设置面板（上游底栏的阅读模式入口）。 */
  onOpenSettings: () => void
  /** T85: 双页配对方式（上游 `shiftDoublePage`）——只在双页生效时显示切换按钮。 */
  shiftDoublePage: boolean
  onToggleShift?: () => void
  /** T79: 双页时最后一屏可能已经含末页，用它把「下一页」禁用掉。 */
  endReached?: boolean
  /** T79: 切分时 index=0 的右半还能往左半翻，用真实起点覆盖 `index === 0` 的判断。 */
  atStart?: boolean
}

export function ReaderControls({
  index, count, resumeIndex, mode, direction, saving, saveLabel, saveDetail, exiting, onJump, onExit,
  zoom, maxZoom, onZoom, pageLayout, doubleOn, split, onOpenSettings, endReached, onPrev, onNext, atStart: atStartOverride,
  shiftDoublePage, onToggleShift,
  previousChapter, nextChapter, onPreviousChapter, onNextChapter, chapterPosition,
}: ReaderControlsProps) {
  const dialog = useRef<HTMLDialogElement>(null)
  const input = useRef<HTMLInputElement>(null)
  const dialogId = useId()
  const atFirst = atStartOverride === undefined ? index === 0 : atStartOverride
  const atLast = count > 0 && index === count - 1
  const atEnd = atLast || Boolean(endReached)
  const rtl = direction === 'rtl'
  const resumed = resumeIndex !== null && resumeIndex === index
  const strip = isStripMode(mode)
  const edge = count === 1 ? '本章仅一页' : atEnd ? '本章末页' : atFirst ? '本章首页' : ''
  const modeLabel = READER_MODE_OPTIONS.find((option) => option.key === mode)?.label ?? mode
  // 长条类模式没有「页面布局」这回事，徽标只写模式，不假装有个单页/双页。
  const spreadLabel = strip
    ? null
    : doubleOn ? '双页' : split ? '切分' : pageLayout === 'automatic' ? '自动' : '单页'
  const modeHint = strip
    ? '上下滚动阅读'
    : mode === 'vertical'
      ? '上下滑动翻页'
      : doubleOn
        ? `${rtl ? '向左' : '向右'}滑动翻下一屏（两页）`
        : rtl ? '向右滑动翻下一页' : '向左滑动翻下一页'
  const note = count === 0
    ? '阅读位置'
    : [resumed ? `接上次第 ${index + 1} 页` : '', edge].filter(Boolean).join(' · ') || `${modeLabel} · ${modeHint}`
  const keys = strip
    ? 'PgUp / PgDn 滚动一屏'
    : mode === 'vertical'
      ? '↑ 上一页 · ↓ 下一页'
      : rtl ? '← 下一页 · → 上一页' : '← 上一页 · → 下一页'

  const jump = (target: number) => {
    dialog.current?.close()
    onJump(target)
  }
  const openJump = () => {
    if (count < 2 || exiting || !dialog.current || dialog.current.open) return
    if (input.current) input.current.value = String(index + 1)
    dialog.current.showModal()
    input.current?.focus()
    input.current?.select()
  }
  const turnButton = (next: boolean, left: boolean) => (
    <button type="button" className={`reader-nav-step${next ? ' is-next' : ''}`}
      data-action={next ? 'reader-next' : 'reader-prev'} aria-label={next ? '下一页' : '上一页'}
      disabled={exiting || (next ? atEnd : atFirst)} onClick={() => (next ? onNext() : onPrev())}>
      {left && <Icon name="chevron-left" size={16} />}
      {next ? '下一页' : '上一页'}
      {!left && <Icon name="chevron-right" size={16} />}
    </button>
  )

  return (
    <footer className="reader-footer" aria-label="阅读操作">
      {count > 0 && <div className="reader-track" aria-hidden="true"><span style={{ width: `${100 * (index + 1) / count}%` }} /></div>}
      {/* 状态行：位置说明 / 落库结果 / 快捷键。只占一行小字，主操作留给下面三个分组（T89）。 */}
      <div className="reader-status">
        <span className="reader-position-note" data-reader-position-note>{note}</span>
        <span className={`reader-save is-${saving}`} data-reader-save-state title={saveDetail ?? saveLabel}>
          {saveLabel}
        </span>
        {count > 0 && <span className="reader-shortcuts">{keys} · Space 翻页 · Esc 返回</span>}
      </div>
      <div className="reader-chapter-nav" role="group" aria-label="章节切换">
        <button type="button" className="btn-ghost" data-action="reader-previous-chapter"
          disabled={exiting || !previousChapter} title={previousChapter ?? '已经是第一章'}
          onClick={onPreviousChapter}><Icon name="chevron-left" size={15} /> 上一章</button>
        {chapterPosition && <span className="reader-chapter-position" data-reader-chapter-position>{chapterPosition}</span>}
        <button type="button" className="btn-ghost" data-action="reader-next-chapter"
          disabled={exiting || !nextChapter} title={nextChapter ?? '已经是最后一章'}
          onClick={onNextChapter}>下一章 <Icon name="chevron-right" size={15} /></button>
      </div>
      {count > 0 ? (
        <nav className="reader-navigation" aria-label="章节翻页">
          {turnButton(rtl, true)}
          <button type="button" className="reader-position" data-action="reader-jump" aria-haspopup="dialog"
            aria-controls={dialogId} aria-label={`第 ${index + 1} 页，共 ${count} 页${count > 1 ? '，跳页' : ''}`}
            disabled={count === 1 || exiting} onClick={openJump}>
            <span className="reader-counter" data-reader-counter>{index + 1} / {count}</span>
            {count > 1 && <span className="reader-position-label" aria-hidden="true">跳页</span>}
          </button>
          {turnButton(!rtl, false)}
        </nav>
      ) : <nav className="reader-navigation" aria-label="章节翻页">
        <span className="reader-counter reader-no-position" data-reader-counter>— / —</span>
      </nav>}
      <div className="reader-footer-end">
        <div className="reader-zoom" role="group" aria-label="页面缩放">
          <button type="button" className="btn-ghost" data-action="reader-zoom-out"
            disabled={exiting || zoom <= 1} aria-label="缩小"
            onClick={() => onZoom(zoom - 0.25)}><Icon name="minus" size={16} /></button>
          <button type="button" className="reader-zoom-value" data-reader-zoom-value
            title="恢复 100%" disabled={exiting || zoom === 1}
            onClick={() => onZoom(1)}>{Math.round(zoom * 100)}%</button>
          <button type="button" className="btn-ghost" data-action="reader-zoom-in"
            disabled={exiting || zoom >= maxZoom} aria-label="放大"
            onClick={() => onZoom(zoom + 0.25)}><Icon name="plus" size={16} /></button>
        </div>
        {doubleOn && onToggleShift && (
          <button type="button" className="btn-ghost reader-shift-button" data-action="reader-shift"
            aria-pressed={shiftDoublePage} disabled={exiting}
            data-reader-shift-mode={shiftDoublePage ? 'shifted' : 'aligned'}
            title={shiftDoublePage
              ? '双页从当前页起配对（错位）；点一下改回按页码对齐'
              : '双页按页码对齐（0-1、2-3…）；点一下改成从当前页起配对'}
            onClick={onToggleShift}>
            {shiftDoublePage ? '双页错位' : '双页对齐'}
          </button>
        )}
        <button type="button" className="btn-ghost reader-settings-button" data-action="reader-settings"
          aria-haspopup="dialog" disabled={exiting} title="阅读设置（模式 / 页面布局 / 双页切分）"
          onClick={onOpenSettings}>
          阅读设置
          <span className="reader-settings-badge" data-reader-settings-badge>{modeLabel}{spreadLabel ? ` · ${spreadLabel}` : ''}</span>
        </button>
        <button type="button" className="reader-return" data-action="reader-exit-bottom"
          disabled={exiting} onClick={onExit}>{exiting ? '正在返回…' : '返回详情'}</button>
      </div>
      <dialog className="reader-jump-dialog" id={dialogId} ref={dialog} aria-labelledby={`${dialogId}-title`}>
        <form onSubmit={(event) => {
          event.preventDefault()
          const number = input.current?.valueAsNumber ?? NaN
          if (Number.isInteger(number) && number >= 1 && number <= count) jump(number - 1)
        }}>
          <header className="reader-jump-head">
            <h3 id={`${dialogId}-title`}>跳到指定页</h3>
            <button type="button" className="btn-ghost" onClick={() => dialog.current?.close()}>取消</button>
          </header>
          <p className="reader-note">当前第 {index + 1} 页，共 {count} 页。</p>
          <label className="reader-jump-label" htmlFor={`${dialogId}-page`}>目标页码</label>
          <div className="reader-jump-field">
            <input ref={input} id={`${dialogId}-page`} type="number" inputMode="numeric" required
              min={1} max={Math.max(1, count)} step={1} />
            <button type="submit" className="btn-primary">前往</button>
          </div>
          <div className="reader-quick-jumps" aria-label="常用位置" role="group">
            <button type="button" disabled={atFirst} onClick={() => jump(0)}>首页</button>
            {resumeIndex !== null && !resumed && resumeIndex !== count - 1 && (
              <button type="button" onClick={() => jump(resumeIndex)}>上次第 {resumeIndex + 1} 页</button>
            )}
            <button type="button" disabled={atEnd} onClick={() => jump(count - 1)}>末页</button>
          </div>
          <p className="reader-jump-help">{keys}。Space / Shift+Space 翻页。{strip ? '左右键也可逐页跳转。' : mode === 'vertical' ? '也可用滚轮或 PgUp / PgDn 翻页。' : '也可用 PgUp / PgDn 或滚轮翻页。'}</p>
        </form>
      </dialog>
    </footer>
  )
}

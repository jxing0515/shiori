import { useCallback, useEffect, useRef, useState } from 'react'
import type { PointerEvent as ReactPointerEvent, ReactNode } from 'react'

interface ThumbState {
  visible: boolean
  top: number
  height: number
  percent: number
}

const HIDDEN: ThumbState = { visible: false, top: 0, height: 0, percent: 0 }

interface ScrollAreaProps {
  children: ReactNode
  label: string
  /** 内容整体换掉时（切换视图 / 过滤 / 换页）重新量一次并把滚动位置归零 */
  resetKey: string
  hidden?: boolean
}

/**
 * 自定义滚动条：thumb 绝对定位覆盖在内容右侧，不占布局宽度。
 *
 * 为什么不用 Chromium 原生滚动条：原生滚动条会占 10px 布局宽度，
 * 内容列就永远比设计值窄 10px（BIGSCREEN-CONTENT-COLUMN.md §4.2 的档位表按「窗口 − rail」算）。
 * 桌面版 Compose 的 FastScroll 也是覆盖式的，这里保持同一取向。
 *
 * thumb 用 top / height 定位，不用 transform（T40：合成层会退回灰度 AA）。
 */
export function ScrollArea({ children, label, resetKey, hidden = false }: ScrollAreaProps) {
  const scrollerRef = useRef<HTMLDivElement>(null)
  const [thumb, setThumb] = useState<ThumbState>(HIDDEN)
  const dragRef = useRef<{ startY: number; startScrollTop: number; ratio: number } | null>(null)
  const lastResetKey = useRef(resetKey)

  const sync = useCallback(() => {
    const el = scrollerRef.current
    if (!el) return
    const { scrollHeight, clientHeight, scrollTop } = el
    if (scrollHeight <= clientHeight + 1) {
      setThumb((prev) => (prev.visible ? HIDDEN : prev))
      return
    }
    const height = Math.max(36, Math.round((clientHeight * clientHeight) / scrollHeight))
    const maxTop = Math.max(0, clientHeight - height)
    const maxScroll = Math.max(1, scrollHeight - clientHeight)
    const top = Math.round((scrollTop / maxScroll) * maxTop)
    const percent = Math.round((scrollTop / maxScroll) * 100)
    setThumb({ visible: true, top, height, percent })
  }, [])

  useEffect(() => {
    const el = scrollerRef.current
    if (!el) return
    sync()
    el.addEventListener('scroll', sync, { passive: true })
    const observer = new ResizeObserver(sync)
    observer.observe(el)
    if (el.firstElementChild) observer.observe(el.firstElementChild)
    return () => {
      el.removeEventListener('scroll', sync)
      observer.disconnect()
    }
  }, [sync])

  useEffect(() => {
    const el = scrollerRef.current
    if (!el) return
    if (lastResetKey.current !== resetKey) {
      lastResetKey.current = resetKey
      el.scrollTop = 0
    }
    sync()
  }, [resetKey, sync])

  const ratioFor = (el: HTMLDivElement, thumbHeight: number) =>
    (el.scrollHeight - el.clientHeight) / Math.max(1, el.clientHeight - thumbHeight)

  const onThumbPointerDown = (event: ReactPointerEvent<HTMLDivElement>) => {
    const el = scrollerRef.current
    if (!el) return
    event.preventDefault()
    dragRef.current = {
      startY: event.clientY,
      startScrollTop: el.scrollTop,
      ratio: ratioFor(el, thumb.height),
    }
    event.currentTarget.setPointerCapture(event.pointerId)
  }

  const onThumbPointerMove = (event: ReactPointerEvent<HTMLDivElement>) => {
    const el = scrollerRef.current
    const drag = dragRef.current
    if (!el || !drag) return
    el.scrollTop = drag.startScrollTop + (event.clientY - drag.startY) * drag.ratio
  }

  const onThumbPointerUp = (event: ReactPointerEvent<HTMLDivElement>) => {
    dragRef.current = null
    if (event.currentTarget.hasPointerCapture(event.pointerId)) {
      event.currentTarget.releasePointerCapture(event.pointerId)
    }
  }

  return (
    <div className="scroll-area" hidden={hidden}>
      <div className="scroll-body" ref={scrollerRef} tabIndex={-1} aria-label={label}>
        <div className="scroll-content">{children}</div>
      </div>
      {thumb.visible && (
        <div
          className="scroll-thumb"
          role="scrollbar"
          aria-orientation="vertical"
          aria-valuemin={0}
          aria-valuemax={100}
          aria-valuenow={thumb.percent}
          style={{ top: `${thumb.top}px`, height: `${thumb.height}px` }}
          onPointerDown={onThumbPointerDown}
          onPointerMove={onThumbPointerMove}
          onPointerUp={onThumbPointerUp}
          onPointerCancel={onThumbPointerUp}
        />
      )}
    </div>
  )
}

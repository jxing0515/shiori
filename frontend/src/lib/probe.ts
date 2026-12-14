import type { LayoutSnapshot } from './layout'
import type { Route, ViewMode } from '../types'

export interface ProbeHandlers {
  layout: () => LayoutSnapshot
  setView: (view: ViewMode) => void
  openChecklist: () => void
  openDetail: (id: string) => void
  openContextMenu: (id?: string) => void
  navigate: (route: Route) => void
}

export interface ProbeApi extends ProbeHandlers {
  /** 面板里展示的读数（含 summary 字符串） */
  snapshot: () => LayoutSnapshot
}

let current: ProbeHandlers | null = null

/**
 * 验收辅助接口：只暴露布局读数与「像用户那样点一下」的动作，
 * 不暴露数据写入口；正常使用界面时不会用到它。
 * 主进程的 SHIORI_PROBE 模式通过 executeJavaScript 调用。
 */
export function installProbe(handlers: ProbeHandlers): void {
  current = handlers
  window.__shioriProbe = {
    ...handlers,
    snapshot: handlers.layout,
  }
}

export function removeProbe(): void {
  current = null
  delete window.__shioriProbe
}

export function probeReady(): boolean {
  return current !== null
}

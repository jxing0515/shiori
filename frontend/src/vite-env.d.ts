/// <reference types="vite/client" />

import type { LayoutSnapshot } from './lib/layout'
import type { Route, ShioriApi, ViewMode } from './types'

declare global {
  interface Window {
    /** preload 注入；浏览器预览里为 undefined */
    shiori?: ShioriApi
    /** 验收辅助（主进程 SHIORI_PROBE 用） */
    __shioriProbe?: {
      layout: () => LayoutSnapshot
      snapshot: () => LayoutSnapshot
      setView: (view: ViewMode) => void
      openChecklist: () => void
      openDetail: (id: string) => void
      openContextMenu: (id?: string) => void
      navigate: (route: Route) => void
    }
  }
}

export {}

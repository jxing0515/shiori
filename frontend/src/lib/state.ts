import { EngineApiError } from './engine'

/**
 * 页面级三态：加载 / 就绪 / 错误。空态由各页面用「就绪但 0 条」自行表达，
 * 因为空态文案取决于请求（书架为空 / 搜索无结果 / 源没返回作品）。
 */
export type LoadState<T> =
  | { kind: 'loading' }
  | { kind: 'ready'; value: T }
  | { kind: 'error'; message: string; detail: string | null }

export interface ErrorText {
  message: string
  detail: string | null
}

/** 引擎错误统一带 `{code,message}`；网络错误 status=0 code=network_error。 */
export function describeError(error: unknown): ErrorText {
  if (error instanceof EngineApiError) {
    return { message: error.message, detail: `HTTP ${error.status} · ${error.code}` }
  }
  return { message: error instanceof Error ? error.message : String(error), detail: null }
}

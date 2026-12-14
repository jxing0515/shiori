import type {
  BackupPreview,
  CacheClearResult,
  PickedBackupTarget,
  PickedPackage,
  ShellCacheInfo,
  ShioriApi,
} from '../types'

/** 浏览器（vite dev / 预览）里没有 preload，这里统一做降级 */
export function shellApi(): ShioriApi | undefined {
  return window.shiori
}

/**
 * T62：原生备份对话框 + 文件检查 + 缓存读写。
 *
 * 返回 `null` = 当前没有桌面外壳（浏览器预览 / 旧 preload），页面必须把「没有对话框」
 * 与「用户取消」分开显示。错误（主进程拒绝、IPC 失败）抛出可读文案，由页面显示。
 */
function backupBridge(): ShioriApi | undefined {
  const api = shellApi()
  if (!api) return undefined
  if (typeof api.pickBackupSaveTarget !== 'function') return undefined
  return api
}

export function hasBackupBridge(): boolean {
  return backupBridge() !== undefined
}

/** Open one of the app's own folders. `null` = no desktop shell in this context. */
export async function openAppFolder(
  target: 'data' | 'logs' | 'extensions' | 'local',
): Promise<{ ok: boolean; reason?: string } | null> {
  const api = shellApi()
  if (!api || typeof api.openFolder !== 'function') return null
  try {
    return await api.openFolder(target)
  } catch (error) {
    throw bridgeError('打开文件夹', error)
  }
}

function bridgeError(action: string, error: unknown): Error {
  const detail = error instanceof Error ? error.message : String(error)
  return new Error(`${action}不可用：${detail}`)
}

export async function pickBackupSaveTarget(): Promise<PickedBackupTarget | null> {
  const api = backupBridge()
  if (!api) return null
  try {
    return await api.pickBackupSaveTarget()
  } catch (error) {
    throw bridgeError('原生保存对话框', error)
  }
}

export async function pickBackupFile(): Promise<PickedBackupTarget | null> {
  const api = backupBridge()
  if (!api) return null
  try {
    return await api.pickBackupFile()
  } catch (error) {
    throw bridgeError('原生打开对话框', error)
  }
}

export async function inspectBackup(path: string): Promise<BackupPreview | null> {
  const api = backupBridge()
  if (!api || typeof api.inspectBackup !== 'function') return null
  try {
    return await api.inspectBackup(path)
  } catch (error) {
    throw bridgeError('备份文件检查', error)
  }
}

export async function readShellCacheInfo(): Promise<ShellCacheInfo | null> {
  const api = backupBridge()
  if (!api || typeof api.cacheInfo !== 'function') return null
  try {
    return await api.cacheInfo()
  } catch (error) {
    throw bridgeError('缓存读数', error)
  }
}

export async function clearShellCaches(): Promise<CacheClearResult | null> {
  const api = backupBridge()
  if (!api || typeof api.clearCache !== 'function') return null
  try {
    return await api.clearCache()
  } catch (error) {
    throw bridgeError('清理缓存', error)
  }
}

/**
 * T60：弹出原生文件对话框选扩展包。
 *
 * 返回 `null` 表示**当前没有桌面外壳的对话框**（浏览器预览 / 旧版 preload）；
 * 返回 `{ canceled: true }` 表示用户在看得到的原生对话框里点了取消 —— 两者是不同的事实，
 * 页面必须分开显示，不能把「没有对话框」说成「用户取消」。
 */
export async function pickExtensionPackage(): Promise<PickedPackage | null> {
  const api = shellApi()
  if (!api || typeof api.pickExtensionPackage !== 'function') return null
  try {
    return await api.pickExtensionPackage()
  } catch (error) {
    const detail = error instanceof Error ? error.message : String(error)
    throw new Error(`原生文件对话框不可用：${detail}`)
  }
}

/**
 * 外链：桌面外壳里一律走主进程的 shell.openExternal（系统浏览器打开），
 * 绝不在应用内导航 —— 浏览器预览时退回 window.open。
 */
export function openExternal(url: string): void {
  const api = shellApi()
  if (api) {
    void api.openExternal(url)
    return
  }
  window.open(url, '_blank', 'noopener,noreferrer')
}

export async function copyText(text: string): Promise<boolean> {
  const api = shellApi()
  if (api) {
    await api.copyText(text)
    return true
  }
  try {
    await navigator.clipboard.writeText(text)
    return true
  } catch {
    return false
  }
}

'use strict';

/**
 * preload：renderer 与主进程之间唯一的桥。
 *
 * 只暴露白名单方法；不暴露 ipcRenderer、不暴露 Node、不暴露任意通道。
 * 主进程侧对每个入参都做类型与协议校验。
 *
 * 阶段 2-B 新增 `engine` 窄接口：renderer 拿到的只有
 *   info() -> { status, port, baseUrl, token, apiVersion, version, pid, host, error }
 *   restart() -> { accepted }
 *   onState(cb) -> unsubscribe（主进程推 crashed/failed/starting）
 * token 只在引擎 ready 时存在；主进程不清算、不把 token 写进日志/URL。
 */

const { contextBridge, ipcRenderer } = require('electron');

const COMMAND_CHANNEL = 'shiori:command';
const ENGINE_STATE_CHANNEL = 'shiori:engine-state';

contextBridge.exposeInMainWorld('shiori', {
  versions: {
    electron: process.versions.electron,
    chromium: process.versions.chrome,
    node: process.versions.node,
  },

  /** 引擎握手信息：renderer 用它直连 http://127.0.0.1:<port>（Bearer token）。 */
  engine: {
    info: () => ipcRenderer.invoke('shiori:engine-info'),
    restart: () => ipcRenderer.invoke('shiori:engine-restart'),
    onState: (callback) => {
      if (typeof callback !== 'function') return () => {};
      const listener = (_event, snapshot) => callback(snapshot);
      ipcRenderer.on(ENGINE_STATE_CHANNEL, listener);
      return () => ipcRenderer.removeListener(ENGINE_STATE_CHANNEL, listener);
    },
  },

  showContextMenu: (request) => ipcRenderer.invoke('shiori:context-menu', request),

  onCommand: (callback) => {
    if (typeof callback !== 'function') return () => {};
    const listener = (_event, command) => callback(command);
    ipcRenderer.on(COMMAND_CHANNEL, listener);
    return () => ipcRenderer.removeListener(COMMAND_CHANNEL, listener);
  },

  copyText: (text) => ipcRenderer.invoke('shiori:copy-text', text),

  openExternal: (url) => ipcRenderer.invoke('shiori:open-external', url),

  appInfo: () => ipcRenderer.invoke('shiori:app-info'),

  /**
   * 打开应用自己的数据目录（data / logs / extensions）。渲染层只能传这三个名字，
   * 主进程自己解析绝对路径；不接受任意路径参数。
   */
  openFolder: (target) => ipcRenderer.invoke('shiori:open-folder', target),

  /**
   * T60：原生「打开文件」对话框，只用于选择扩展包（.apk / .jar）。
   *
   * 窄通道：renderer 不能传通道名、路径、filters 或任意选项；主进程只做一件事
   * （弹出过滤器已定的打开对话框），返回 { canceled, path, fileName }。
   * 浏览器预览里没有 preload，调用方必须先判断 window.shiori 是否存在。
   */
  pickExtensionPackage: () => ipcRenderer.invoke('shiori:pick-extension-package'),

  /**
   * T62：备份相关的四个窄方法（数据与存储页）。
   *
   * - pickBackupSaveTarget()：原生「保存文件」对话框（过滤器写死 .zip）→ { canceled, path, fileName }
   * - pickBackupFile()：原生「打开文件」对话框（.zip / .tachibk）→ { canceled, path, fileName }
   * - inspectBackup(path)：只读解析「对话框返回过的」备份文件，给出导入前条目预览；
   *   路径不是本会话对话框选过的会被主进程拒绝（不是通用文件读取器）。
   * - cacheInfo() / clearCache()：缓存读数与清理；清理不接受任何路径参数，
   *   目标由主进程自己解析（<engineDataDir>/cache + 外壳 Cache）。
   */
  pickBackupSaveTarget: () => ipcRenderer.invoke('shiori:pick-backup-save'),
  pickBackupFile: () => ipcRenderer.invoke('shiori:pick-backup-open'),
  inspectBackup: (filePath) => ipcRenderer.invoke('shiori:inspect-backup', filePath),
  cacheInfo: () => ipcRenderer.invoke('shiori:cache-info'),
  clearCache: () => ipcRenderer.invoke('shiori:clear-cache'),
});

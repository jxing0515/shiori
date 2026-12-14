import { useEffect, useState } from 'react'
import { CONTENT_COLUMN, measureLayout, summarizeLayout } from '../lib/layout'
import type { LayoutSnapshot } from '../lib/layout'
import { openAppFolder, shellApi } from '../lib/shell'
import type { AppInfo, EngineInfo } from '../types'

interface CheckSection {
  title: string
  items: readonly string[]
}

/** Plain-language facts about what this build does. No roadmap, no internal task ids. */
const SECTIONS: readonly CheckSection[] = [
  {
    title: '你的数据',
    items: [
      '书架、阅读进度、历史、分类与设置都保存在本机数据目录，不上传。',
      '便携版把数据放在程序目录下的 data；移动整个文件夹即可带走书架。',
      '可以导出备份到文件，用于换机或重装后恢复。',
    ],
  },
  {
    title: '网络与隐私',
    items: [
      '只连接本机的阅读引擎（127.0.0.1），不向 Shiori 服务器发送任何内容。',
      '漫画与图片直接来自你安装的扩展所指向的网站。',
      '应用不请求摄像头、麦克风或通知权限。',
    ],
  },
  {
    title: '扩展',
    items: [
      'Shiori 本身不提供漫画内容，也不捆绑第三方扩展。',
      '扩展是第三方程序，安装后拥有该扩展自身的网络与解析能力，请只安装可信来源。',
      '安装、卸载与扩展设置都在「更多 → 扩展」中完成。',
    ],
  },
  {
    title: '系统行为',
    items: [
      '窗口位置与尺寸会被记住。',
      '右键菜单由系统弹出；外链交给默认浏览器。',
      '含文字的界面不做位移/透明动画，保证中文小字清晰。',
    ],
  },
]

function fmtInt(value: number): string {
  return Number.isInteger(value) ? String(value) : value.toFixed(2)
}

interface ShellOverlayProps {
  engine: EngineInfo | null
  onClose: () => void
}

export function ShellOverlay({ engine, onClose }: ShellOverlayProps) {
  const [snapshot, setSnapshot] = useState<LayoutSnapshot>(() => measureLayout())
  const [info, setInfo] = useState<AppInfo | null>(null)
  const [folderNote, setFolderNote] = useState<string | null>(null)

  useEffect(() => {
    const refresh = () => setSnapshot(measureLayout())
    window.addEventListener('resize', refresh)
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') onClose()
    }
    window.addEventListener('keydown', onKeyDown)

    let alive = true
    const api = shellApi()
    if (api) {
      void api.appInfo().then((value) => {
        if (alive) setInfo(value)
      })
    }
    return () => {
      alive = false
      window.removeEventListener('resize', refresh)
      window.removeEventListener('keydown', onKeyDown)
    }
  }, [onClose])

  const openFolder = async (target: 'data' | 'logs' | 'extensions') => {
    const result = await openAppFolder(target)
    if (result === null) {
      setFolderNote('浏览器预览里没有文件管理器接口。')
    } else if (!result.ok) {
      setFolderNote(result.reason ?? '无法打开该文件夹。')
    }
  }

  const modeLabel = snapshot.mode === 'grid' ? '网格' : '列表'

  return (
    <div className="overlay" onClick={onClose}>
      <div
        className="sheet"
        role="dialog"
        aria-modal="true"
        aria-label="运行诊断"
        onClick={(event) => event.stopPropagation()}
      >
        <div className="sheet-head">
          <div>
            <span className="eyebrow">SHIORI · 本机运行信息</span>
            <h2>运行诊断</h2>
            <p className="sheet-sub">数据位置、网络行为与当前窗口读数；遇到问题时把这里的信息提供给维护者。</p>
          </div>
          <button type="button" className="icon-btn" onClick={onClose} aria-label="关闭运行诊断">
            <svg viewBox="0 0 24 24" aria-hidden="true">
              <path d="M18.3 5.7 12 12l6.3 6.3-1.4 1.4L10.6 13.4 4.3 19.7 2.9 18.3 9.2 12 2.9 5.7 4.3 4.3l6.3 6.3 6.3-6.3 1.4 1.4Z" />
            </svg>
          </button>
        </div>

        <div className="sheet-body">
          <div className="sheet-folders">
            <button type="button" className="btn-ghost" onClick={() => void openFolder('data')}>打开数据目录</button>
            <button type="button" className="btn-ghost" onClick={() => void openFolder('logs')}>打开日志目录</button>
            <button type="button" className="btn-ghost" onClick={() => void openFolder('extensions')}>打开扩展目录</button>
            {folderNote && <p className="sheet-note" role="status">{folderNote}</p>}
          </div>

          <div className="check-groups">
            {SECTIONS.map((section) => (
              <section className="check-group" key={section.title}>
                <h3>{section.title}</h3>
                <ul className="check-list">
                  {section.items.map((item) => (
                    <li key={item}>{item}</li>
                  ))}
                </ul>
              </section>
            ))}
          </div>

          <section className="check-group">
            <h3>窗口与内容列（实时）</h3>
            <dl className="metrics">
              <div>
                <dt>视口</dt>
                <dd>{fmtInt(snapshot.viewportWidth)} × {fmtInt(snapshot.viewportHeight)} CSS px</dd>
              </div>
              <div>
                <dt>缩放</dt>
                <dd>{snapshot.devicePixelRatio}</dd>
              </div>
              <div>
                <dt>内容区</dt>
                <dd>{fmtInt(snapshot.contentAreaWidth)} px（窗口 − {CONTENT_COLUMN.railWidth} px 导航）</dd>
              </div>
              <div>
                <dt>档位</dt>
                <dd>{snapshot.breakpoint}</dd>
              </div>
              <div>
                <dt>显示模式</dt>
                <dd>{modeLabel}</dd>
              </div>
              <div>
                <dt>内容列</dt>
                <dd>{fmtInt(snapshot.columnWidth)} / 上限 {fmtInt(snapshot.columnMaxWidth)} px</dd>
              </div>
              <div>
                <dt>左右留白</dt>
                <dd>{fmtInt(snapshot.gutterLeft)} / {fmtInt(snapshot.gutterRight)} px</dd>
              </div>
              {snapshot.mode === 'grid' ? (
                <div>
                  <dt>网格</dt>
                  <dd>{snapshot.columnCount} 列 × {fmtInt(snapshot.cardWidth)} px</dd>
                </div>
              ) : (
                <div>
                  <dt>列表行</dt>
                  <dd>行宽 {fmtInt(snapshot.cardWidth)} px</dd>
                </div>
              )}
              <div>
                <dt>间距 / 页边距</dt>
                <dd>{fmtInt(snapshot.gap)} / {fmtInt(snapshot.columnPaddingLeft || snapshot.gutterLeft)} px</dd>
              </div>
              <div>
                <dt>条目数</dt>
                <dd>{snapshot.totalItems} 条</dd>
              </div>
              <div>
                <dt>内容列上限</dt>
                <dd>列表 {CONTENT_COLUMN.listsMaxWidth} / 网格 {CONTENT_COLUMN.gridMaxWidth} px</dd>
              </div>
              <div>
                <dt>卡片最小宽</dt>
                <dd>{CONTENT_COLUMN.cardMinWidth} px</dd>
              </div>
            </dl>
            <p className="metrics-summary">{summarizeLayout(snapshot)}</p>
          </section>

          <section className="check-group">
            <h3>阅读引擎（实时）</h3>
            <dl className="metrics">
              <div>
                <dt>状态</dt>
                <dd>{engine ? engine.status : '未连接'}</dd>
              </div>
              <div>
                <dt>本地端口</dt>
                <dd>{engine && engine.port ? `127.0.0.1:${engine.port}` : '—'}</dd>
              </div>
              <div>
                <dt>版本 / 进程</dt>
                <dd>{engine ? `${engine.version ?? '?'} / ${engine.pid ?? '?'}` : '—'}</dd>
              </div>
              <div>
                <dt>书源宿主</dt>
                <dd>{engine ? (engine.host === 'fixture' ? '内置示例（离线）' : engine.host === 'native' || engine.host === 'real' ? '真实扩展宿主' : '未知') : '—'}</dd>
              </div>
              {engine && engine.hostDist && (
                <div>
                  <dt>宿主运行时</dt>
                  <dd>{engine.hostDist}</dd>
                </div>
              )}
              <div>
                <dt>数据目录</dt>
                <dd>{engine && engine.dataDir ? engine.dataDir : '—'}</dd>
              </div>
            </dl>
            <p className="metrics-summary">
              端口与临时访问令牌来自本机引擎启动握手；令牌不显示、不写日志。
            </p>
          </section>

          <div className="sheet-foot">
            <p>
              {info
                ? `Shiori ${info.version} · Electron ${info.versions.electron} · Chromium ${info.versions.chromium}`
                : '浏览器预览（没有桌面外壳）'}
            </p>
          </div>
        </div>
      </div>
    </div>
  )
}

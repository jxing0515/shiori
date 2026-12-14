import type { MoreEntryId } from '../types'
import { Icon } from './Icon'
import type { IconName } from './Icon'

type MoreLink = { id: MoreEntryId; icon: IconName; label: string; hint: string; flag?: string }
const groups: { title: string; entries: MoreLink[] }[] = [
  { title: '我的阅读', entries: [
    { id: 'history', icon: 'history', label: '阅读历史', hint: '找回读过的作品和章节' },
    { id: 'updates', icon: 'updates', label: '书架更新', hint: '检查收藏作品的新章节' },
    { id: 'statistics', icon: 'statistics', label: '阅读统计', hint: '查看阅读量与书库分布' },
  ] },
  { title: '书库管理', entries: [
    { id: 'extensions', icon: 'extensions', label: '扩展', hint: '安装漫画源，配置服务器与账号' },
    { id: 'categories', icon: 'categories', label: '分类与标签', hint: '整理书架里的作品' },
    { id: 'storage', icon: 'storage', label: '数据与存储', hint: '导入或导出备份，管理缓存' },
    { id: 'downloads', icon: 'downloads', label: '下载', hint: '了解当前版本的离线阅读限制', flag: '暂不支持' },
  ] },
  { title: '应用', entries: [
    { id: 'settings', icon: 'settings', label: '设置', hint: '外观、书架、阅读与隐私' },
    { id: 'about', icon: 'info', label: '关于 Shiori', hint: '应用版本与运行环境' },
  ] },
]

export function MoreHub({ onOpen, onDiagnostics }: { onOpen: (id: MoreEntryId) => void; onDiagnostics: () => void }) {
  return (
    <div className="content-column more-column more-home" data-content-column data-view="list">
      <header className="page-head" data-more-hub data-more-count={groups.reduce((n, g) => n + g.entries.length, 0)}>
        <span className="eyebrow" aria-hidden="true">SHIORI / TOOLS</span>
        <h1 className="page-head-title">更多</h1>
      </header>
      {groups.map(group => (
        <section className="more-group" key={group.title} aria-label={group.title}>
          <h2 className="more-group-title">{group.title}</h2>
          <div className="more-rows">{group.entries.map(entry => (
            <button type="button" key={entry.id} className="more-row" data-more-entry={entry.id} onClick={() => onOpen(entry.id)}>
              <span className="more-mark" aria-hidden="true"><Icon name={entry.icon} size={19} /></span>
              <span className="more-text"><span className="more-label">{entry.label}{entry.flag && <small className="chip chip-warn">{entry.flag}</small>}</span>
                <span className="more-sub">{entry.hint}</span></span>
              <Icon name="chevron-right" size={15} className="more-go" />
            </button>
          ))}</div>
        </section>
      ))}
      <button type="button" className="btn-ghost diagnostic-link" onClick={onDiagnostics}>查看运行诊断</button>
    </div>
  )
}

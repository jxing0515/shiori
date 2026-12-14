import type { EngineInfo, ViewMode } from '../types'
import { Icon } from './Icon'

interface StateAction { label: string; onClick: () => void; variant?: 'primary' | 'ghost'; dataAction?: string }
function StateActions({ actions }: { actions: StateAction[] }) {
  return <div className="state-actions">{actions.map(action => (
    <button type="button" key={action.label} className={action.variant === 'primary' ? 'btn-primary' : 'btn-ghost'}
      data-action={action.dataAction} onClick={action.onClick}>{action.label}</button>
  ))}</div>
}

export function LibraryLoading({ view }: { view: ViewMode }) {
  return <div className="skeleton-column" data-content-column data-view={view} aria-busy="true" aria-label="正在读取书架">
    <div className={view === 'grid' ? 'skeleton-grid' : 'skeleton-list'} aria-hidden="true">
      {Array.from({ length: view === 'grid' ? 12 : 6 }, (_, i) => <div className="skeleton-card" key={i}>
        <div className="skeleton-cover" /><div className="skeleton-body"><div className="skeleton-line" /><div className="skeleton-line skeleton-line-short" /></div>
      </div>)}
    </div><p className="skeleton-note">正在读取书架…</p>
  </div>
}

function ShelfIllustration() {
  return <svg className="shelf-illustration" viewBox="0 0 148 96" fill="none" aria-hidden="true">
    <g fill="none" stroke="currentColor" strokeWidth="2" strokeLinejoin="round" strokeLinecap="round">
      <path d="M12 80h124M22 73V22h15v51zM41 73V14h18v59zM63 73V30h12v43zM81 26l13-4 14 48-13 4z"/>
      <path d="M26 31h7m-7 32h7m13-40h8m-8 40h8m30-28 10-3m1 30 9-3M15 86h112"/>
    </g><path d="M46 15h8v19l-4-3-4 3z" fill="var(--accent)"/>
  </svg>
}

interface LibraryEmptyProps {
  query: string; onClearSearch: () => void; onRefresh: () => void
  categoryName?: string | null; downloadedOnly?: boolean; onShowAll?: () => void
  onOpenCategories?: () => void; onDiscover: () => void; onBackup: () => void
}
export function LibraryEmpty({ query, categoryName, downloadedOnly, onClearSearch, onRefresh, onShowAll, onOpenCategories, onDiscover, onBackup }: LibraryEmptyProps) {
  const kind = query.trim() ? 'search' : categoryName || downloadedOnly ? 'filter' : 'shelf'
  const title = kind === 'search' ? '没有匹配的作品' : kind === 'shelf' ? '把第一部漫画放上书架' : '当前筛选下没有作品'
  const message = kind === 'search' ? `没找到与「${query}」匹配的标题、作者或来源。`
    : kind === 'shelf' ? '从漫画源找到喜欢的作品，在详情页点「加入书架」，下次就能从这里接着读。'
      : `${categoryName ? `分类「${categoryName}」` : '当前书架'}${downloadedOnly ? '里没有已下载的作品' : '里还没有作品'}。`
  return <section className="content-column empty-column" data-content-column data-view="list" data-library-empty={kind}>
    {kind === 'shelf' ? <ShelfIllustration /> : (
      <span className="empty-mark" aria-hidden="true">
        <Icon name={kind === 'search' ? 'search' : 'filter'} size={30} strokeWidth={1.6} />
      </span>
    )}
    <h2 className="empty-title">{title}</h2><p className="empty-sub">{message}</p>
    <StateActions actions={kind === 'shelf' ? [
      { label: '去找漫画', onClick: onDiscover, variant: 'primary', dataAction: 'discover-sources' },
      { label: '备份与导入', onClick: onBackup, dataAction: 'open-backup' },
    ] : kind === 'search' ? [ { label: '清空搜索', onClick: onClearSearch, variant: 'primary', dataAction: 'clear-search' } ] : [
      ...(onShowAll ? [{ label: '显示全部作品', onClick: onShowAll, variant: 'primary' as const, dataAction: 'clear-library-filter' }] : []),
      ...(onOpenCategories ? [{ label: '管理分类', onClick: onOpenCategories, dataAction: 'open-categories' }] : []),
    ]} />
    {kind === 'shelf' && <button type="button" className="quiet-link" data-action="refresh-library" onClick={onRefresh}>刷新书架</button>}
  </section>
}

interface EngineErrorViewProps { eyebrow: string; title: string; message: string; detailLines?: string[]; actions: StateAction[] }
export function EngineErrorView({ title, message, detailLines = [], actions }: EngineErrorViewProps) {
  return <div className="content-column error-column" data-content-column data-view="list" role="alert">
    <div className="error-mark" aria-hidden="true"><Icon name="alert" size={22} strokeWidth={1.7} /></div><h2 className="error-title">{title}</h2>
    <p className="error-message" data-engine-error-text>{message}</p><StateActions actions={actions} />
    {detailLines.length > 0 && <details className="technical-details"><summary>查看错误详情</summary><pre className="error-detail">{detailLines.join('\n')}</pre></details>}
  </div>
}

export function EngineBanner({ info, busy, onReconnect }: { info: EngineInfo | null; busy: boolean; onReconnect: () => void }) {
  if (!info) return null
  const starting = info.status === 'starting' || info.status === 'stopping'
  if (!starting && info.status !== 'crashed' && info.status !== 'failed') return null
  return <div className="engine-banner" data-engine-banner role="alert">
    <span className="engine-banner-dot" aria-hidden="true" />
    <span className="engine-banner-text">{starting ? '正在重新连接…' : (info.error?.message ?? '连接已中断，请重试。')}</span>
    {!starting && <button type="button" className="btn-ghost engine-banner-action" data-action="reconnect-engine" onClick={onReconnect} disabled={busy}>{busy ? '正在连接…' : '重新连接'}</button>}
  </div>
}

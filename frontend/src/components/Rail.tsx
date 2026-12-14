import type { Route } from '../types'
import { Icon } from './Icon'
import type { IconName } from './Icon'

interface RailItem {
  route: Route
  label: string
  icon: IconName
}

/** T91: 导航图标改为统一的线性图标集，不再内联 Material 填充路径。 */
const ITEMS: readonly RailItem[] = [
  { route: 'library', label: '书架', icon: 'library' },
  { route: 'updates', label: '更新', icon: 'updates' },
  { route: 'history', label: '历史', icon: 'history' },
  { route: 'browse', label: '源目录', icon: 'browse' },
  { route: 'more', label: '更多', icon: 'more' },
]

interface RailProps {
  route: Route
  onNavigate: (route: Route) => void
  onDiagnostics: () => void
}

export function Rail({ route, onNavigate, onDiagnostics }: RailProps) {
  return (
    <nav className="rail" aria-label="主导航">
      <div className="rail-brand" aria-label="Shiori">
        <span className="rail-brand-mark" aria-hidden="true">栞</span>
        <span className="rail-wordmark">Shiori</span>
      </div>

      {ITEMS.map((item) => (
        <button
          key={item.route}
          type="button"
          className={route === item.route ? 'rail-item is-active' : 'rail-item'}
          aria-current={route === item.route ? 'page' : undefined}
          onClick={() => onNavigate(item.route)}
          title={item.label}
        >
          <Icon name={item.icon} size={20} />
          <span>{item.label}</span>
        </button>
      ))}

      <div className="rail-grow" />

      <button type="button" className="rail-item rail-note" onClick={onDiagnostics} title="运行诊断（F1）" aria-label="运行诊断">
        <Icon name="info" size={20} />
        <span>运行诊断</span>
      </button>
    </nav>
  )
}

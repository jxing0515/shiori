import type { ReactNode } from 'react'

interface TopBarProps {
  title: string
  actions?: ReactNode
  meta?: ReactNode
}

/** The shelf owns this header. Other screens use their own page title, not a second banner. */
export function TopBar({ title, actions, meta }: TopBarProps) {
  return (
    <header className="topbar">
      <div className="topbar-inner aligned">
        <div className="title-block">
          <span className="eyebrow" aria-hidden="true">SHIORI / COLLECTION</span>
          <h1 className="page-title">{title}</h1>
          {meta && <div className="shelf-meta">{meta}</div>}
        </div>
        {actions && <div className="topbar-actions">{actions}</div>}
      </div>
    </header>
  )
}

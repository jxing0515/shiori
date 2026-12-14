import type { ReactNode } from 'react'
import type { ErrorText } from '../lib/state'
import { Icon } from './Icon'
import type { IconName } from './Icon'

/** Keep raw diagnostics available without making them the main message or announcing a stack trace. */
export function TechnicalDetails({ label = '技术详情', children }: { label?: string; children: ReactNode }) {
  return (
    <details className="utility-details">
      <summary>{label}</summary>
      <div className="utility-details-body">{children}</div>
    </details>
  )
}

export function PageLoading({ label, endpoint }: { label: string; endpoint: string }) {
  return (
    <div className="page-state page-state-loading" aria-busy="true" data-page-state="loading" data-endpoint={endpoint}>
      <div className="page-skeleton-lines" aria-hidden="true"><span /><span /><span /></div>
      <p className="page-state-note" role="status">{label}…</p>
    </div>
  )
}

interface PageEmptyProps {
  /** T91: 空态图标（不再接受单个汉字）。 */
  icon?: IconName
  title: string
  children?: ReactNode
  actions?: ReactNode
}

export function PageEmpty({ icon = 'inbox', title, children, actions }: PageEmptyProps) {
  return (
    <div className="page-state page-state-empty" data-page-state="empty">
      <div className="empty-mark" aria-hidden="true"><Icon name={icon} size={30} strokeWidth={1.6} /></div>
      <p className="empty-title">{title}</p>
      {children ? <div className="page-state-body">{children}</div> : null}
      {actions ? <div className="state-actions">{actions}</div> : null}
    </div>
  )
}

interface PageErrorProps {
  title: string
  error: ErrorText
  onRetry?: () => void
  hint?: string
}

export function PageError({ title, error, onRetry, hint }: PageErrorProps) {
  return (
    <div className="page-state page-state-error" data-page-state="error">
      <div className="error-mark" aria-hidden="true"><Icon name="alert" size={22} strokeWidth={1.7} /></div>
      <p className="error-title" role="alert">{title}</p>
      {hint ? <p className="error-hint">{hint}</p> : null}
      {onRetry ? (
        <div className="state-actions">
          <button type="button" className="btn-ghost" data-action="page-retry" onClick={onRetry}>重试</button>
        </div>
      ) : null}
      <TechnicalDetails label="查看错误详情">
        <p className="error-message" data-page-error-text>{error.message}</p>
        {error.detail ? <pre className="error-detail">{error.detail}</pre> : null}
      </TechnicalDetails>
    </div>
  )
}

export function PageNote({ title, children }: { title: string; children: ReactNode }) {
  return (
    <section className="page-note">
      <h3>{title}</h3>
      <div className="page-note-body">{children}</div>
    </section>
  )
}

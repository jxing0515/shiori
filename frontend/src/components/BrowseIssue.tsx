import type { ErrorText } from '../lib/state'

/** Keep recovery first. Plugin/server diagnostics are still available, not the headline. */
export function BrowseIssue({ title, issue, hint }: { title: string; issue: ErrorText; hint: string }) {
  const text = `${issue.message} ${issue.detail ?? ''}`
  const guidance = /Set Address in Settings/i.test(text) ? '这个书源还没设置服务器地址。先配置当前实例，再重试。'
    : /\b401\b|unauthori[sz]ed/i.test(text) ? '服务器未接受登录信息。请检查当前实例的账号或密钥，再重试。'
    : hint
  return <>
    <p className="source-error-title">{title}</p>
    <p className="source-note-hint">{guidance}</p>
    <details className="find-diagnostics">
      <summary>查看错误详情</summary>
      <p>{issue.message}</p>
      {issue.detail && <p>{issue.detail}</p>}
    </details>
  </>
}

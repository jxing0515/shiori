import { useCallback, useEffect, useMemo, useState } from 'react'
import type { AppInfo, EngineInfo } from '../types'
import { createEngineClient } from '../lib/engine'
import type { WireHealth, WireStorageUsage } from '../lib/engine'
import { describeError } from '../lib/state'
import type { ErrorText } from '../lib/state'
import { shellApi } from '../lib/shell'
import { PageError, TechnicalDetails } from './PageStates'

interface AboutState {
  kind: 'loading' | 'ready' | 'error'
  health: WireHealth | null
  storage: WireStorageUsage | null
  appInfo: AppInfo | null
  error: ErrorText | null
}

interface AboutContentProps {
  info: EngineInfo | null
  /** 设置页的「关于」分类里用紧凑排版（去掉大标题块）。 */
  compact?: boolean
}

/**
 * 关于（T58）：版本 / 数据目录 / 引擎版本与端口。
 *
 * 每一项都写明来源，全部是真实接口或真实进程信息：
 *  - 引擎版本 / API 版本 / pid → `GET /health`（免鉴权端点）；
 *  - 数据目录 / 回环地址 → `GET /api/storage/usage` 与握手行里的 baseUrl；
 *  - 端口 → 引擎 stdout 握手（`window.shiori.engine.info()`），不是猜的；
 *  - 外壳版本 → preload 的 `versions` 与 `appInfo()`。
 * 任何一个读不到就显示「读取失败」并带错误码，不用固定文案冒充版本号。
 */
export function AboutContent({ info, compact = false }: AboutContentProps) {
  const client = useMemo(() => (info ? createEngineClient(info) : null), [info])
  const [state, setState] = useState<AboutState>({
    kind: 'loading',
    health: null,
    storage: null,
    appInfo: null,
    error: null,
  })

  const load = useCallback(async () => {
    setState((previous) => ({ ...previous, kind: 'loading' }))
    const api = shellApi()
    const appInfoPromise = api ? api.appInfo().catch(() => null) : Promise.resolve(null)
    if (!client) {
      const appInfo = await appInfoPromise
      setState({
        kind: 'error',
        health: null,
        storage: null,
        appInfo,
        error: { message: '引擎未就绪：没有 port/token 握手信息。', detail: null },
      })
      return
    }
    try {
      const [health, storage, appInfo] = await Promise.all([
        client.health(),
        client.storageUsage().catch(() => null),
        appInfoPromise,
      ])
      setState({ kind: 'ready', health, storage, appInfo, error: null })
    } catch (error) {
      const appInfo = await appInfoPromise
      setState({ kind: 'error', health: null, storage: null, appInfo, error: describeError(error) })
    }
  }, [client])

  useEffect(() => {
    void load()
  }, [load])

  const health = state.health
  const storage = state.storage
  const versions = window.shiori?.versions ?? null
  const hostLabel = info?.host === 'fixture' ? '离线夹具（fixture）' : info?.host ? `扩展宿主（${info.host}）` : '未知'

  return (
    <div className={compact ? 'about-body is-compact' : 'about-body'} data-about-body data-about-state={state.kind}>
      {!compact ? (
        <header className="about-plate">
          <div className="about-wordmark" aria-hidden="true">栞</div>
          <div className="about-plate-text">
            <p className="page-eyebrow">SHIORI · 桌面版</p>
            <h2 className="about-title">Shiori</h2>
            <p className="about-sub">桌面漫画阅读器</p>
          </div>
        </header>
      ) : null}

      {state.kind === 'error' && state.error ? (
        <PageError title="引擎信息读取失败" error={state.error} onRetry={() => void load()} />
      ) : null}

      <dl className="about-facts">
        <div className="about-fact" data-about="version">
          <dt>版本</dt>
          <dd>
            {health ? (
              <strong>{health.version}</strong>
            ) : state.kind === 'loading' ? (
              <span className="about-pending">正在读取版本…</span>
            ) : (
              <span className="about-failed">版本暂时无法读取</span>
            )}
          </dd>
        </div>

        <div className="about-fact" data-about="data-dir">
          <dt>数据目录</dt>
          <dd>
            {storage?.dataDirectory ? (
              <>
                <code>{storage.dataDirectory}</code>
                <span className="about-hint">书架与阅读记录保存在这里</span>
              </>
            ) : (
              <span className="about-failed">未能读取数据位置</span>
            )}
          </dd>
        </div>

      </dl>
      <TechnicalDetails label="运行环境与诊断">
        <dl className="about-facts">
        <div className="about-fact" data-about="engine">
          <dt>引擎</dt>
          <dd>
            {health ? (
              <>
                <strong>api v{health.apiVersion}</strong>
                <span className="about-hint">pid {health.pid} · {health.service}</span>
              </>
            ) : (
              <span className="about-pending">—</span>
            )}
          </dd>
        </div>

        <div className="about-fact" data-about="port">
          <dt>端口</dt>
          <dd>
            {info?.port ? (
              <>
                <strong>{info.port}</strong>
                <span className="about-hint">
                  {info.baseUrl ?? `http://127.0.0.1:${info.port}`} · 来自引擎 stdout 握手行
                </span>
              </>
            ) : (
              <span className="about-failed">握手行没有给出端口</span>
            )}
          </dd>
        </div>

        <div className="about-fact" data-about="host">
          <dt>扩展宿主</dt>
          <dd>
            <strong>{hostLabel}</strong>
            {info?.hostDist ? <span className="about-hint"><code>{info.hostDist}</code></span> : null}
          </dd>
        </div>

        <div className="about-fact" data-about="shell">
          <dt>外壳</dt>
          <dd>
            {versions ? (
              <>
                <strong>Electron {versions.electron}</strong>
                <span className="about-hint">
                  Chromium {versions.chromium} · Node {versions.node}
                </span>
              </>
            ) : (
              <span className="about-failed">未在 Electron 外壳中运行</span>
            )}
          </dd>
        </div>

        <div className="about-fact" data-about="shell-data">
          <dt>外壳数据</dt>
          <dd>
            {state.appInfo?.userData ? (
              <>
                <code>{state.appInfo.userData}</code>
                <span className="about-hint">窗口几何与本地存储（不是引擎数据库）</span>
              </>
            ) : (
              <span className="about-pending">—</span>
            )}
          </dd>
        </div>
        </dl>
      </TechnicalDetails>

      <p className="page-footnote about-footnote">
        Shiori 与 Tachiyomi / Komikku 上游没有从属关系，扩展格式与阅读语义向上游对齐。
      </p>
    </div>
  )
}

export function AboutPage({ info }: AboutContentProps) {
  return (
    <div className="content-column more-column utility-page" data-content-column data-view="list" data-about-page>
      <header className="page-head">
        <p className="page-eyebrow">ABOUT · 关于</p>
        <h2 className="page-head-title">关于 Shiori</h2>
        <p className="page-head-sub">
          查看当前版本和本地数据存放位置。
        </p>
      </header>
      <AboutContent info={info} />
    </div>
  )
}

/**
 * 홈페이지 공통: 사이트 루트 주소, API 호출, 링크 만들기.
 * features/*.html 처럼 하위 폴더 페이지는 <meta name="site-root" content="../"> 로 루트를 알려 준다.
 */
const rootMeta = document.querySelector<HTMLMetaElement>('meta[name="site-root"]')?.content ?? './'

/** 사이트 루트(끝에 / 포함). 예: http://host/ 또는 http://host/sigma/ */
export const SITE_ROOT = new URL(rootMeta, document.baseURI).href

/** 루트 기준 상대 경로를 실제 주소로 */
export const href = (path: string) => new URL(path, SITE_ROOT).href

export const LINKS = {
  home: href('./'),
  director: href('features/director.html'),
  parent: href('features/parent.html'),
  attendance: href('features/attendance.html'),
  pricing: href('pricing.html'),
  support: href('support.html'),
  docs: href('docs.html'),
  login: href('app/#/login'),
  signup: href('app/#/signup'),
  app: href('app/'),
}

export const shot = (name: string) => href(`site/shots/${name}.webp`)

export class SiteApiError extends Error {
  constructor(
    message: string,
    readonly status: number,
    readonly code?: string,
  ) {
    super(message)
  }
}

/** /api/v1 아래 호출. 오류는 서버 안내 문구(detail)를 그대로 쓴다 */
export async function api<T>(path: string, init: RequestInit & { json?: unknown } = {}): Promise<T> {
  const headers = new Headers(init.headers)
  let body = init.body
  if (init.json !== undefined) {
    headers.set('Content-Type', 'application/json')
    body = JSON.stringify(init.json)
  }
  let res: Response
  try {
    res = await fetch(href(`api/v1${path}`), { ...init, headers, body, credentials: 'omit' })
  } catch {
    throw new SiteApiError('서버에 연결하지 못했습니다. 잠시 후 다시 시도해 주세요.', 0)
  }
  if (res.status === 204) return undefined as T
  const text = await res.text()
  const data = text ? safeJson(text) : null
  if (!res.ok) {
    const p = (data ?? {}) as { detail?: string; title?: string; code?: string }
    const fallback =
      res.status === 429
        ? '요청이 너무 많습니다. 잠시 후 다시 시도해 주세요.'
        : res.status === 404
          ? '요청한 정보를 찾을 수 없습니다.'
          : res.status >= 500
            ? '일시적인 오류가 생겼습니다. 잠시 후 다시 시도해 주세요.'
            : '요청을 처리하지 못했습니다.'
    // 서비스가 만든 안내(code 있음)만 그대로 보여 주고, 서버 내부 문구는 감춘다
    throw new SiteApiError(p.code && p.detail ? p.detail : fallback, res.status, p.code)
  }
  return data as T
}

function safeJson(text: string): unknown {
  try {
    return JSON.parse(text)
  } catch {
    return null
  }
}

export const won = (n: number) => `${n.toLocaleString('ko-KR')}원`

export function fmtDate(iso: string, withTime = false) {
  const d = new Date(iso)
  const p = (n: number) => String(n).padStart(2, '0')
  const date = `${d.getFullYear()}.${p(d.getMonth() + 1)}.${p(d.getDate())}`
  return withTime ? `${date} ${p(d.getHours())}:${p(d.getMinutes())}` : date
}

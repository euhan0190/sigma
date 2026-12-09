/**
 * API 호출 공통부.
 *
 * 영역(domain)별로 실제 백엔드 API와 예시 데이터(mock/db.ts)를 나눠 쓴다.
 * 실제 API를 쓸 영역은 빌드 환경 변수 VITE_REAL_APIS로 정한다 (예: auth,integrations,messaging,students).
 *  - 개발(npm run dev): 모두 예시 데이터 — 화면 시연용
 *  - npm run dev -- --mode real / 운영 빌드: 백엔드가 있는 영역은 실제 API
 */
export type Domain =
  | 'auth'
  | 'integrations'
  | 'messaging'
  | 'students'
  | 'attendance'
  | 'codes'
  | 'dashboard'
  // 미리보기 화면 실제 연결 (03_design/04_screens/01_real-data-connection.md)
  | 'classes'
  | 'staff'
  | 'consult'
  | 'learning'
  | 'notices'
  | 'settings'
  | 'reports'
  | 'platform'
  | 'billing'
  | 'portal'

/**
 * API 주소. 앱은 /app/ 아래에 있고 API는 그 위(/api/v1)다. 컨텍스트 경로(/sigma 등)가 붙어도 맞도록 페이지 주소 기준으로 계산한다.
 * (/app/index.html → ../api/v1, 개발 서버의 /app/ 도 같다)
 */
export const API_ROOT = new URL('../api/v1', document.baseURI).pathname.replace(/\/$/, '')

const REAL = new Set((import.meta.env.VITE_REAL_APIS ?? '').split(',').map((s: string) => s.trim()).filter(Boolean))

export function isReal(domain: Domain): boolean {
  return REAL.has(domain)
}

/** 실제 인증을 쓰는지 (이때 예시 데이터 화면에는 '미리보기' 표시를 띄운다) */
export const REAL_AUTH = REAL.has('auth')

/** @deprecated 영역별 isReal()을 쓴다 */
export const USE_MOCK = !REAL_AUTH

export function respond<T>(value: T, ms = 140): Promise<T> {
  return new Promise((resolve) => setTimeout(() => resolve(structuredCloneSafe(value)), ms))
}

/** 화면에서 받은 데이터를 고쳐도 저장소가 바뀌지 않도록 복사해서 준다. */
function structuredCloneSafe<T>(value: T): T {
  return value === undefined ? value : (JSON.parse(JSON.stringify(value)) as T)
}

export interface ProblemDetail {
  code: string
  title: string
  status: number
  detail?: string
  errors?: { field: string; message: string }[]
}

export class ApiError extends Error {
  constructor(public readonly problem: ProblemDetail) {
    super(problem.errors?.[0]?.message ?? problem.detail ?? problem.title)
  }
}

// ---------------------------------------------------------------------
// Access 토큰은 메모리에만 둔다(XSS로 저장소에서 훔쳐 갈 수 없게).
// 새로고침하면 HttpOnly 쿠키의 Refresh 토큰으로 다시 받는다.
// ---------------------------------------------------------------------
let accessToken: string | null = null
let refreshing: Promise<boolean> | null = null

export function setAccessToken(token: string | null) {
  accessToken = token
}

export function hasAccessToken() {
  return accessToken !== null
}

/** Refresh 쿠키로 새 Access 토큰을 받는다. 동시에 여러 번 불려도 한 번만 요청한다. */
export function refreshAccessToken(): Promise<boolean> {
  refreshing ??= (async () => {
    try {
      const res = await fetch(`${API_ROOT}/auth/token/refresh`, { method: 'POST', credentials: 'same-origin' })
      if (!res.ok) {
        accessToken = null
        return false
      }
      accessToken = ((await res.json()) as { accessToken: string }).accessToken
      return true
    } catch {
      return false
    } finally {
      setTimeout(() => (refreshing = null), 0)
    }
  })()
  return refreshing
}

/** 실제 API 호출 (API 규약: Bearer 토큰, RFC 9457 오류). 토큰이 만료되면 한 번 갱신 후 다시 시도한다. */
export async function request<T>(path: string, init: RequestInit & { token?: string } = {}, retried = false): Promise<T> {
  const token = init.token ?? accessToken
  const response = await fetch(`${API_ROOT}${path}`, {
    ...init,
    credentials: 'same-origin',
    headers: {
      // FormData는 브라우저가 경계(boundary)를 붙인 multipart 헤더를 직접 넣는다
      ...(init.body && !(init.body instanceof FormData) ? { 'Content-Type': 'application/json' } : {}),
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...init.headers,
    },
  })
  if (response.status === 401 && !retried && !init.token && !path.startsWith('/auth/') && !path.startsWith('/public/')) {
    if (await refreshAccessToken()) return request<T>(path, init, true)
    window.dispatchEvent(new CustomEvent('sigma:session-expired'))
  }
  if (!response.ok) {
    const problem = (await response.json().catch(() => ({ code: `HTTP_${response.status}`, title: response.statusText || '요청을 처리하지 못했습니다', status: response.status }))) as ProblemDetail
    throw new ApiError(problem)
  }
  const text = await response.text()
  return (text ? JSON.parse(text) : undefined) as T
}

export const get = <T>(path: string) => request<T>(path)
export const post = <T>(path: string, body?: unknown, token?: string) => {
  const json = body === undefined ? undefined : JSON.stringify(body)
  const key = idempotencyKey(path, json)
  return request<T>(path, { method: 'POST', body: json, token, headers: key ? { 'Idempotency-Key': key } : undefined })
}

// ---------------------------------------------------------------------
// 멱등 키 (API 규약 4.5). 결제·청구·발송·구독 변경은 키가 필수다.
// 같은 경로·같은 내용을 10초 안에 다시 보내면(두 번 클릭, 네트워크 재시도) 같은 키를 써서
// 서버가 한 번만 실행하고 첫 결과를 돌려준다. 내용이 다르면 새 키를 쓴다.
// ---------------------------------------------------------------------
const IDEMPOTENT = [/^\/academy\/invoices\/batch$/, /^\/academy\/invoices\/[^/]+\/payments$/, /^\/academy\/invoices\/send$/, /^\/academy\/message-sends$/, /^\/academy\/subscription\/change$/, /^\/platform\/tenants\/[^/]+\/message-points$/]
const REUSE_MS = 10_000
const recentKeys = new Map<string, { key: string; at: number }>()

function idempotencyKey(path: string, body: string | undefined): string | null {
  if (!IDEMPOTENT.some((re) => re.test(path))) return null
  const now = Date.now()
  for (const [k, v] of recentKeys) if (now - v.at > REUSE_MS) recentKeys.delete(k)
  const sig = `${path}\n${body ?? ''}`
  const hit = recentKeys.get(sig)
  if (hit) return hit.key
  const key = randomKey()
  recentKeys.set(sig, { key, at: now })
  return key
}

/** crypto.randomUUID는 HTTPS에서만 있으므로 getRandomValues로 만든다 (http 접속 서버 대응) */
function randomKey(): string {
  const bytes = crypto.getRandomValues(new Uint8Array(16))
  return Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('')
}
export const put = <T>(path: string, body?: unknown) => request<T>(path, { method: 'PUT', body: body === undefined ? undefined : JSON.stringify(body) })
export const del = <T>(path: string) => request<T>(path, { method: 'DELETE' })

/** multipart/form-data 전송 (파일 첨부). 값이 배열이면 같은 이름으로 여러 번 넣는다 */
export function postForm<T>(path: string, fields: Record<string, string | number | Blob | File | (string | Blob | File)[] | null | undefined>): Promise<T> {
  const form = new FormData()
  for (const [key, value] of Object.entries(fields)) {
    if (value === null || value === undefined) continue
    for (const v of Array.isArray(value) ? value : [value]) form.append(key, v instanceof Blob ? v : String(v))
  }
  return request<T>(path, { method: 'POST', body: form })
}

/** 인증이 필요한 파일(이미지 등)을 Blob으로 받는다. <img src>로는 Bearer 토큰을 보낼 수 없어서 쓴다 */
export async function getBlob(path: string, retried = false): Promise<Blob> {
  const response = await fetch(`${API_ROOT}${path}`, {
    credentials: 'same-origin',
    headers: accessToken ? { Authorization: `Bearer ${accessToken}` } : {},
  })
  if (response.status === 401 && !retried) {
    if (await refreshAccessToken()) return getBlob(path, true)
  }
  if (!response.ok) {
    const problem = (await response.json().catch(() => ({ code: `HTTP_${response.status}`, title: '파일을 불러오지 못했습니다', status: response.status }))) as ProblemDetail
    throw new ApiError(problem)
  }
  return response.blob()
}

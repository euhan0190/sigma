/**
 * 인증 API (FR-CM-001~008). VITE_REAL_APIS에 auth가 있으면 실제 백엔드를 쓴다.
 *
 * 흐름: 로그인 → 소속 학원 목록 + 임시 토큰 → 학원(또는 운영 콘솔) 선택 → Access 토큰(메모리) + Refresh 토큰(HttpOnly 쿠키)
 */
import { API_ROOT, get, isReal, post, refreshAccessToken, request, respond, setAccessToken, USE_MOCK } from './client'

export type SocialProvider = 'kakao' | 'naver' | 'google'

export const SOCIAL_LABEL: Record<SocialProvider, string> = {
  kakao: '카카오',
  naver: '네이버',
  google: 'Google',
}

export interface SocialProfile {
  provider: SocialProvider
  name: string | null
  email: string | null
}

/** 간편 로그인 콜백 뒤 결과: 연결된 계정이면 login, 처음 쓰는 계정이면 linkRequired */
export interface SocialResult {
  login: LoginResult | null
  linkRequired: boolean
  provider: SocialProvider
  name: string | null
  email: string | null
}
export const completeSocialLogin = () => post<SocialResult>('/auth/social/complete', {})
/** 처음 쓰는 간편 로그인 계정을 기존 아이디에 연결하고 로그인 */
export const linkSocialLogin = (loginId: string, password: string) => post<LoginResult>('/auth/social/link', { loginId, password })
export interface SocialAccount {
  provider: string
  email: string | null
  linkedAt: string
}
export const mySocialAccounts = () => get<SocialAccount[]>('/auth/social-accounts')
export const unlinkSocialAccount = (provider: string) => request<void>(`/auth/social-accounts/${provider.toLowerCase()}`, { method: 'DELETE' })

/** 간편 로그인 시작. 실제 OAuth 흐름은 각 사 키 등록 후 백엔드에서 구현한다(FR-CM-003). */
export function startSocialLogin(provider: SocialProvider): Promise<SocialProfile> {
  if (!USE_MOCK) {
    window.location.href = `${API_ROOT}/auth/oauth2/${provider}`
    return new Promise(() => {})
  }
  const email = { kakao: 'jihoon.kim@kakao.com', naver: 'jihoon_kim@naver.com', google: 'jihoon.kim@gmail.com' }[provider]
  return respond({ provider, name: '김지훈', email }, 900)
}

/** 예시 모드에서 운영 콘솔의 '간편 로그인 사용' 스위치와 제공자별 '로그인 화면에 표시' 값 */
export const mockSocialLogin = { enabled: true, providers: ['kakao'] as SocialProvider[] }

/**
 * 로그인 화면에 보일 간편 로그인 버튼 (운영 콘솔 > 연동 설정). 전체 사용이 켜져 있고
 * 제공자별 '로그인 화면에 표시'가 켜진 것만. 확인하지 못하면 숨긴다
 */
export function socialLoginProviders(): Promise<SocialProvider[]> {
  if (!isReal('auth')) return respond(mockSocialLogin.enabled ? [...mockSocialLogin.providers] : [], 60)
  return get<{ enabled: boolean; providers?: SocialProvider[] }>('/public/social-login').then(
    (r) => (r.enabled ? (r.providers ?? []) : []),
    () => [],
  )
}

// ---------------------------------------------------------------------
export interface TenantOption {
  tenantId: string
  name: string
  logoUrl: string | null
  roleCode: string
  tenantStatus: string
}

export interface LoginResult {
  loginToken: string
  /** OTP를 켠 계정: verifyMfa로 코드를 확인해야 학원을 고를 수 있다 */
  mfaRequired: boolean
  /** 운영자인데 필수 OTP를 아직 등록하지 않음: 등록해야 운영 콘솔에 들어간다 */
  mfaSetupRequired?: boolean
  isPlatformOperator: boolean
  name: string
  tenants: TenantOption[]
}

export interface Me {
  userId: string
  name: string
  loginId: string
  tenant: { id: string; name: string; status: string; planCode: string | null; trialEndsAt: string | null; features: string[] } | null
  member: { id: string; displayName: string; roleCode: string; dataScope: string } | null
  permissions: string[]
  operatorRole: string | null
}

export const realAuth = () => isReal('auth')

export function login(loginId: string, password: string): Promise<LoginResult> {
  return post<LoginResult>('/auth/login', { loginId, password })
}

/** 학원(tenantId) 또는 운영 콘솔(platform) 선택 → Access 토큰 저장 */
export async function selectSession(loginToken: string, target: { tenantId?: string; platform?: boolean }): Promise<void> {
  const res = await post<{ accessToken: string }>('/auth/tenant-session', target, loginToken)
  setAccessToken(res.accessToken)
}

export function me(): Promise<Me> {
  return get<Me>('/auth/me')
}

/** 새로고침 후 세션 복구: Refresh 쿠키가 살아 있으면 Access 토큰을 다시 받는다 */
export async function restoreSession(): Promise<Me | null> {
  if (!(await refreshAccessToken())) return null
  try {
    return await me()
  } catch {
    return null
  }
}

/** 로그인한 본인의 비밀번호 변경. 다른 기기의 로그인은 끊기고 지금 로그인은 유지된다 */
export function changePassword(currentPassword: string, newPassword: string): Promise<void> {
  if (!isReal('auth')) return respond(undefined, 300)
  return post<void>('/auth/password', { currentPassword, newPassword })
}

// ---------------------------------------------------------------------
// 2단계 인증 (FR-CM-004). token을 넘기면 로그인 토큰으로 부른다(로그인 화면), 없으면 지금 세션
// ---------------------------------------------------------------------
export interface MfaStatus {
  enabled: boolean
  enabledAt: string | null
  /** 운영자 필수 (끌 수 없음) */
  required: boolean
}
export interface MfaSetup {
  secret: string
  otpauthUri: string
}

const mockMfa = { enabled: false, enabledAt: null as string | null }

export function mfaStatus(token?: string): Promise<MfaStatus> {
  if (!isReal('auth')) return respond({ ...mockMfa, required: false }, 120)
  return request<MfaStatus>('/auth/mfa', { token })
}

export function startMfaSetup(token?: string): Promise<MfaSetup> {
  if (!isReal('auth')) return respond({ secret: 'JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP', otpauthUri: 'otpauth://totp/Sigma:owner?secret=JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP&issuer=Sigma' }, 200)
  return post<MfaSetup>('/auth/mfa/setup', undefined, token)
}

export async function enableMfa(code: string, token?: string): Promise<void> {
  if (!isReal('auth')) {
    mockMfa.enabled = true
    mockMfa.enabledAt = new Date().toISOString()
    return respond(undefined, 200)
  }
  await post<void>('/auth/mfa/enable', { code }, token)
}

export async function disableMfa(code: string): Promise<void> {
  if (!isReal('auth')) {
    mockMfa.enabled = false
    mockMfa.enabledAt = null
    return respond(undefined, 200)
  }
  await post<void>('/auth/mfa/disable', { code })
}

/** 로그인 2단계: 확인되면 학원을 고를 수 있는 새 로그인 토큰을 준다 */
export async function verifyMfa(loginToken: string, code: string): Promise<string> {
  const res = await post<{ loginToken: string }>('/auth/mfa/verify', { code }, loginToken)
  return res.loginToken
}

export async function logout(): Promise<void> {
  try {
    await post('/auth/logout')
  } finally {
    setAccessToken(null)
  }
}

export interface Terms {
  id: string
  type: 'SERVICE' | 'PRIVACY' | 'MARKETING' | 'CHILD_PRIVACY'
  version: string
  content: string
  required: boolean
}

export function terms(): Promise<Terms[]> {
  return get<Terms[]>('/public/terms')
}

export function sendSignupCode(email: string): Promise<{ verificationId: string; expiresAt: string }> {
  return post('/public/signup/verification', { channel: 'EMAIL', target: email })
}

export interface SignupInput {
  verificationId: string
  verificationCode: string
  loginId: string
  password: string
  name: string
  email: string
  phone: string
  academy: { name: string; businessNo: string; academyRegNo: string; address: string }
  agreements: { termsId: string; agreed: boolean }[]
}

export async function signup(input: SignupInput): Promise<void> {
  const res = await post<{ accessToken: string }>('/public/signup', input)
  setAccessToken(res.accessToken)
}

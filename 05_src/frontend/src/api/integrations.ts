/**
 * 외부 연동 설정 API — 플랫폼 운영 콘솔 (FR-PA-026). SUPER_ADMIN 전용.
 *
 * 보안 규칙 (실제 서버 구현도 같아야 함)
 *  - 비밀 값(Client Secret, API Secret, 발신 프로필 키)은 서버에서 암호화해 저장하고, 조회 응답에는 원문 대신 끝 4자리만 준다.
 *  - 저장 요청에서 비밀 값이 null이면 '기존 값 유지', 문자열이면 '새 값으로 교체'로 처리한다.
 *  - 모든 변경은 감사 로그(INTEGRATION_CHANGE)에 남긴다. 비밀 값 자체는 로그에 남기지 않는다.
 */
import { reactive } from 'vue'
import { get, isReal, post, put, respond } from './client'
import { db } from './mock/db'
import { mockSocialLogin, SOCIAL_LABEL, type SocialProvider } from './auth'

export type IntegrationStatus = 'CONNECTED' | 'NOT_CONFIGURED' | 'DISABLED' | 'ERROR'

/** 조회 응답의 비밀 값: 원문 없이 설정 여부와 끝 4자리만 */
export interface MaskedSecret {
  configured: boolean
  last4: string | null
  updatedAt: string | null
}

export interface SocialLoginSetting {
  provider: SocialProvider
  enabled: boolean
  clientId: string
  clientSecret: MaskedSecret
  redirectUri: string
  status: IntegrationStatus
  lastTestedAt: string | null
  lastTestMessage: string | null
}

export type MessagingVendor = 'NHN_CLOUD' | 'SOLAPI' | 'BIZM' | 'ALIGO'

/** 백엔드가 발송 어댑터를 갖춘 대행사만 고를 수 있다 (NHN Cloud, 솔라피, 알리고) */
export const MESSAGING_VENDORS: { value: MessagingVendor; label: string }[] = [
  { value: 'NHN_CLOUD', label: 'NHN Cloud KakaoTalk Bizmessage' },
  { value: 'SOLAPI', label: '솔라피 (SOLAPI)' },
  { value: 'ALIGO', label: '알리고 (smartsms.aligo.in)' },
]

const REAL = isReal('integrations')

export interface MessagingSetting {
  vendor: MessagingVendor
  apiKey: string
  apiSecret: MaskedSecret
  smsSenderNumber: string
  sharedSenderKey: MaskedSecret
  sharedChannelId: string
  smsFallback: boolean
  /** NHN Cloud 문자(SMS) 상품 앱키 — 알림톡 앱키와 다르다 (솔라피는 쓰지 않음) */
  smsAppKey: string
  smsSecret: MaskedSecret
  webhookUrl: string
  status: IntegrationStatus
  lastTestedAt: string | null
  lastTestMessage: string | null
}

export type ChannelStatus = 'CONNECTED' | 'PENDING' | 'NOT_REGISTERED' | 'ERROR'

export interface TenantChannel {
  tenantId: string
  tenantName: string
  planCode: string
  channelId: string | null
  senderKey: MaskedSecret
  status: ChannelStatus
  approvedTemplates?: number
  pendingTemplates?: number
  useSharedChannel: boolean
  pointBalance?: number
}

// ---------------------------------------------------------------------
// 예시 저장소 (서버에서는 integration_setting / tenant_messaging_channel 테이블, 비밀 값은 암호화)
// ---------------------------------------------------------------------
const BASE_URL = 'https://app.sigma.example'
const masked = (value: string | null, updatedAt: string | null = null): MaskedSecret => ({
  configured: !!value,
  last4: value ? value.slice(-4) : null,
  updatedAt,
})
const secrets = new Map<string, string>()

const store = reactive({
  social: [
    { provider: 'kakao', enabled: true, clientId: '8f3a1c9e4b7d2a6f0e5c3b1a9d8e7f6c', status: 'CONNECTED', lastTestedAt: '2026-10-10T10:12:00+09:00', lastTestMessage: '인가 서버 응답 정상' },
    { provider: 'naver', enabled: false, clientId: '', status: 'NOT_CONFIGURED', lastTestedAt: null, lastTestMessage: null },
    { provider: 'google', enabled: false, clientId: '402918377561-k3p9q2m8v1t6x4z0.apps.googleusercontent.com', status: 'DISABLED', lastTestedAt: '2026-09-28T15:40:00+09:00', lastTestMessage: '인가 서버 응답 정상' },
  ] as Omit<SocialLoginSetting, 'clientSecret' | 'redirectUri'>[],
  messaging: {
    vendor: 'NHN_CLOUD' as MessagingVendor,
    apiKey: 'nc-app-7Hq2Lk9Xw3',
    smsSenderNumber: '1588-0000',
    sharedChannelId: '@시그마알림',
    smsFallback: true,
    smsAppKey: 'nc-sms-4Fq8Tz1Ld6',
    status: 'CONNECTED' as IntegrationStatus,
    lastTestedAt: '2026-10-12T09:30:00+09:00',
    lastTestMessage: '테스트 메시지 발송 성공 (010-****-0001)',
  },
  channels: new Map<string, { channelId: string | null; status: ChannelStatus; approved: number; pending: number; useShared: boolean }>(),
  audit: [
    { at: '2026-10-12T09:30:00+09:00', actor: '운영관리자', text: '메시지 발송 연결 테스트 성공' },
    { at: '2026-09-28T15:38:00+09:00', actor: '운영관리자', text: 'Google 간편 로그인 Client Secret 교체' },
    { at: '2026-09-02T11:00:00+09:00', actor: '운영관리자', text: '카카오 간편 로그인 설정 (사용 ON)' },
  ] as { at: string; actor: string; text: string }[],
})
const secretUpdatedAt = new Map<string, string>()
secrets.set('social.kakao', 'kS9xQ2mP7vL4nR8tW1zY5cB3a7d2')
secretUpdatedAt.set('social.kakao', '2026-09-02T11:00:00+09:00')
secrets.set('social.google', 'GOCSPX-9vT2kQ7mX4pL1nR8wZ5c6e1')
secretUpdatedAt.set('social.google', '2026-09-28T15:38:00+09:00')
secrets.set('messaging.apiSecret', 'nc-secret-Rt8Vb2Qy6Mz1Kp4Ws9')
secretUpdatedAt.set('messaging.apiSecret', '2026-08-20T14:05:00+09:00')
secrets.set('messaging.sharedSenderKey', 'b2f5c8e1a4d7f0c3e6b9a2d5f8c1e4b7a0d3f6c9')
secretUpdatedAt.set('messaging.sharedSenderKey', '2026-08-20T14:06:00+09:00')

// 학원별 채널 예시: 상태를 골고루 배정
db.tenants.forEach((t, i) => {
  const status: ChannelStatus = i === 0 ? 'CONNECTED' : (['CONNECTED', 'CONNECTED', 'PENDING', 'NOT_REGISTERED', 'CONNECTED', 'NOT_REGISTERED'] as ChannelStatus[])[i % 6]!
  const channelId = status === 'NOT_REGISTERED' ? null : i === 0 ? '@시그마학원' : `@${t.name.replace(/\s/g, '').slice(0, 8)}`
  store.channels.set(t.id, { channelId, status, approved: status === 'CONNECTED' ? 5 + (i % 4) : 0, pending: status === 'PENDING' ? 3 : i % 3 === 0 ? 1 : 0, useShared: status === 'NOT_REGISTERED' })
  if (status === 'CONNECTED' || status === 'PENDING') {
    secrets.set(`channel.${t.id}`, `sk${(i * 7919).toString(16).padStart(8, '0')}c0ffee${i}`)
    secretUpdatedAt.set(`channel.${t.id}`, '2026-07-15T10:00:00+09:00')
  }
})

const secretOf = (key: string) => masked(secrets.get(key) ?? null, secretUpdatedAt.get(key) ?? null)
function putSecret(key: string, value: string | null | undefined) {
  if (value === null || value === undefined) return
  if (value === '') {
    secrets.delete(key)
    secretUpdatedAt.delete(key)
    return
  }
  secrets.set(key, value)
  secretUpdatedAt.set(key, new Date().toISOString())
}
/** 변경 이력 (서버에서는 audit_log, action = INTEGRATION_CHANGE). 비밀 값은 기록하지 않는다 */
function audit(text: string) {
  store.audit.unshift({ at: new Date().toISOString(), actor: '운영관리자', text })
}

export function listIntegrationAudit() {
  if (REAL) return Promise.resolve([] as { at: string; actor: string; text: string }[])
  return respond(store.audit.slice(0, 10), 60)
}

// ---------------------------------------------------------------------
// 간편 로그인
// ---------------------------------------------------------------------
export function listSocialLogins(): Promise<SocialLoginSetting[]> {
  if (REAL) return get<SocialLoginSetting[]>('/platform/integrations/social')
  return respond(
    store.social.map((s) => ({
      ...s,
      clientSecret: secretOf(`social.${s.provider}`),
      redirectUri: `${BASE_URL}/api/v1/auth/oauth2/${s.provider}/callback`,
    })),
  )
}

/** 간편 로그인 전체 사용 여부. 끄면 로그인 화면에 소셜 로그인 버튼이 보이지 않는다 */
export interface SocialLoginMaster {
  enabled: boolean
  updatedAt: string | null
}

export function getSocialLoginMaster(): Promise<SocialLoginMaster> {
  if (REAL) return get<SocialLoginMaster>('/platform/integrations/social/master')
  return respond({ enabled: mockSocialLogin.enabled, updatedAt: null })
}

export function saveSocialLoginMaster(enabled: boolean): Promise<SocialLoginMaster> {
  if (REAL) return put<SocialLoginMaster>('/platform/integrations/social/master', { enabled })
  mockSocialLogin.enabled = enabled
  audit(`간편 로그인 전체 사용 ${enabled ? 'ON' : 'OFF'}`)
  return respond({ enabled, updatedAt: new Date().toISOString() }, 300)
}

export interface SocialLoginInput {
  enabled: boolean
  clientId: string
  /** null = 기존 값 유지 */
  clientSecret: string | null
}

export function saveSocialLogin(provider: SocialProvider, input: SocialLoginInput): Promise<void> {
  if (REAL) return put<unknown>(`/platform/integrations/social/${provider}`, input).then(() => undefined)
  const row = store.social.find((s) => s.provider === provider)!
  const hasSecret = input.clientSecret ? true : secrets.has(`social.${provider}`)
  if (input.enabled && (!input.clientId || !hasSecret)) {
    return Promise.reject(new Error('사용하려면 Client ID와 Client Secret을 모두 입력해야 합니다.'))
  }
  row.clientId = input.clientId.trim()
  row.enabled = input.enabled
  putSecret(`social.${provider}`, input.clientSecret)
  row.status = !row.clientId || !secrets.has(`social.${provider}`) ? 'NOT_CONFIGURED' : row.enabled ? 'CONNECTED' : 'DISABLED'
  mockSocialLogin.providers = store.social.filter((s) => s.status === 'CONNECTED').map((s) => s.provider)
  audit(`${SOCIAL_LABEL[provider]} 간편 로그인 설정 변경 (사용 ${input.enabled ? 'ON' : 'OFF'}${input.clientSecret ? ', Secret 교체' : ''})`)
  return respond(undefined, 400)
}

export function testSocialLogin(provider: SocialProvider): Promise<{ ok: boolean; message: string }> {
  if (REAL) return post(`/platform/integrations/social/${provider}/test`)
  const row = store.social.find((s) => s.provider === provider)!
  const ok = !!row.clientId && secrets.has(`social.${provider}`)
  row.lastTestedAt = new Date().toISOString()
  row.lastTestMessage = ok ? '인가 서버 응답 정상' : 'Client ID 또는 Secret이 설정되지 않았습니다'
  if (!ok) row.status = 'NOT_CONFIGURED'
  return respond({ ok, message: row.lastTestMessage }, 900)
}

// ---------------------------------------------------------------------
// 메시지 발송 (알림톡·문자 대행사)
// ---------------------------------------------------------------------
export function getMessagingSetting(): Promise<MessagingSetting> {
  if (REAL) return get<MessagingSetting>('/platform/integrations/messaging')
  return respond({
    ...store.messaging,
    apiSecret: secretOf('messaging.apiSecret'),
    sharedSenderKey: secretOf('messaging.sharedSenderKey'),
    smsAppKey: store.messaging.smsAppKey ?? '',
    smsSecret: secretOf('messaging.smsSecret'),
    webhookUrl: `${BASE_URL}/api/v1/webhooks/messages/${store.messaging.vendor.toLowerCase()}`,
  })
}

export interface MessagingInput {
  vendor: MessagingVendor
  apiKey: string
  apiSecret: string | null
  smsSenderNumber: string
  sharedChannelId: string
  sharedSenderKey: string | null
  smsFallback: boolean
  smsAppKey: string
  smsSecret: string | null
}

export function saveMessagingSetting(input: MessagingInput): Promise<void> {
  if (REAL) return put<unknown>('/platform/integrations/messaging', input).then(() => undefined)
  if (!/^(0\d{1,2}-?\d{3,4}-?\d{4}|1\d{3}-?\d{4})$/.test(input.smsSenderNumber)) {
    return Promise.reject(new Error('문자 발신번호 형식이 올바르지 않습니다. (사전 등록된 번호만 사용 가능)'))
  }
  Object.assign(store.messaging, {
    vendor: input.vendor,
    apiKey: input.apiKey.trim(),
    smsSenderNumber: input.smsSenderNumber,
    sharedChannelId: input.sharedChannelId,
    smsFallback: input.smsFallback,
    smsAppKey: input.smsAppKey.trim(),
  })
  putSecret('messaging.apiSecret', input.apiSecret)
  putSecret('messaging.smsSecret', input.smsSecret)
  putSecret('messaging.sharedSenderKey', input.sharedSenderKey)
  store.messaging.status = store.messaging.apiKey && secrets.has('messaging.apiSecret') ? 'CONNECTED' : 'NOT_CONFIGURED'
  audit(`메시지 발송 대행사 설정 변경 (${input.vendor})`)
  return respond(undefined, 400)
}

export interface MessagingTestInput {
  phone: string
  templateCode: string
  templateContent: string
}

/** 공용 채널로 실제 알림톡 1건 발송. 템플릿은 카카오 심사를 통과한 것이어야 한다 */
export function testMessaging(input: MessagingTestInput): Promise<{ ok: boolean; message: string }> {
  if (REAL) return post('/platform/integrations/messaging/test', { ...input, variables: {} })
  const phone = input.phone
  const ok = store.messaging.status === 'CONNECTED' && /^01\d-?\d{3,4}-?\d{4}$/.test(phone)
  const msg = ok ? `테스트 메시지 발송 성공 (${phone.replace(/(\d{3})-?(\d{3,4})-?(\d{4})/, '$1-****-$3')})` : !/^01\d/.test(phone) ? '받을 휴대폰 번호를 확인하세요' : '대행사 API 키를 먼저 저장하세요'
  store.messaging.lastTestedAt = new Date().toISOString()
  store.messaging.lastTestMessage = msg
  return respond({ ok, message: msg }, 1100)
}

/** 문자(SMS) 1건 실제 발송 — 발신번호·문자 키 확인용 */
export function testSms(input: { phone: string; text: string }): Promise<{ ok: boolean; message: string }> {
  if (REAL) return post('/platform/integrations/messaging/test-sms', input)
  const ok = /^01\d-?\d{3,4}-?\d{4}$/.test(input.phone) && !!store.messaging.smsSenderNumber
  return respond({ ok, message: ok ? '문자 테스트 발송 성공 (예시)' : '받을 휴대폰 번호와 발신번호를 확인하세요' }, 900)
}

// ---------------------------------------------------------------------
// 학원별 카카오톡 채널 (발신 프로필)
// ---------------------------------------------------------------------
export function listTenantChannels(): Promise<TenantChannel[]> {
  if (REAL) return get<TenantChannel[]>('/platform/integrations/channels')
  return respond(
    db.tenants.map((t) => {
      const c = store.channels.get(t.id)!
      return {
        tenantId: t.id,
        tenantName: t.name,
        planCode: t.planCode,
        channelId: c.channelId,
        senderKey: secretOf(`channel.${t.id}`),
        status: c.status,
        approvedTemplates: c.approved,
        pendingTemplates: c.pending,
        useSharedChannel: c.useShared,
      }
    }),
  )
}

export interface TenantChannelInput {
  channelId: string
  senderKey: string | null
  status: ChannelStatus
  useSharedChannel: boolean
}

export function saveTenantChannel(tenantId: string, input: TenantChannelInput): Promise<void> {
  if (REAL) return put<unknown>(`/platform/integrations/channels/${tenantId}`, input).then(() => undefined)
  const c = store.channels.get(tenantId)!
  const hasKey = input.senderKey ? true : secrets.has(`channel.${tenantId}`)
  if (input.status === 'CONNECTED' && (!input.channelId || !hasKey)) {
    return Promise.reject(new Error('연결됨으로 두려면 채널 ID와 발신 프로필 키가 모두 필요합니다.'))
  }
  c.channelId = input.channelId || null
  c.status = input.status
  c.useShared = input.useSharedChannel
  putSecret(`channel.${tenantId}`, input.senderKey)
  audit(`${db.tenants.find((t) => t.id === tenantId)?.name} 카카오톡 채널 설정 변경`)
  return respond(undefined, 350)
}

/** 메시지 포인트 충전(+)·차감(-) (FR-PA-017) */
export function chargePoints(tenantId: string, amount: number, memo: string): Promise<{ balance: number }> {
  if (REAL) return post(`/platform/tenants/${tenantId}/message-points`, { amount, memo })
  return respond({ balance: amount })
}

// ---------------------------------------------------------------------
// 메일 발송 (Gmail 등 SMTP)
// ---------------------------------------------------------------------
/** 공용 발신 계정 — 가입 인증번호 메일이 이 계정으로 나간다 */
export interface MailSetting {
  enabled: boolean
  host: string
  port: number
  /** SMTP 로그인 계정 = 보내는 주소 */
  username: string
  /** Gmail은 2단계 인증 후 발급하는 '앱 비밀번호' */
  password: MaskedSecret
  fromName: string
  status: IntegrationStatus
  lastTestedAt: string | null
  lastTestMessage: string | null
}

export interface MailInput {
  enabled: boolean
  host: string
  port: number
  username: string
  /** null = 기존 값 유지 */
  password: string | null
  fromName: string
}

/** 학원별 발신 계정 — 꺼져 있으면 공용 계정으로 나간다 */
export interface TenantMail {
  tenantId: string
  tenantName: string
  enabled: boolean
  host: string
  port: number
  username: string
  password: MaskedSecret
  fromName: string
  useShared: boolean
  status: IntegrationStatus
  lastTestedAt: string | null
  lastTestMessage: string | null
}

export interface TenantMailInput {
  enabled: boolean
  host: string
  port: number
  username: string
  password: string | null
  fromName: string
  useShared: boolean
}

const mailStore = reactive({
  enabled: false,
  host: 'smtp.gmail.com',
  port: 587,
  username: '',
  fromName: 'Sigma 학원관리',
  lastTestedAt: null as string | null,
  lastTestMessage: null as string | null,
})
const tenantMails = new Map<string, Omit<TenantMailInput, 'password'> & { lastTestedAt: string | null; lastTestMessage: string | null }>()

const mailStatus = (enabled: boolean, configured: boolean, lastOk: boolean | null): IntegrationStatus =>
  !configured ? 'NOT_CONFIGURED' : !enabled ? 'DISABLED' : lastOk === false ? 'ERROR' : 'CONNECTED'

export function getMailSetting(): Promise<MailSetting> {
  if (REAL) return get<MailSetting>('/platform/integrations/mail')
  const configured = !!mailStore.username && secrets.has('mail.password')
  return respond({
    ...mailStore,
    password: secretOf('mail.password'),
    status: mailStatus(mailStore.enabled, configured, mailStore.lastTestMessage ? !mailStore.lastTestMessage.startsWith('보내지') : null),
  })
}

export function saveMailSetting(input: MailInput): Promise<MailSetting> {
  if (REAL) return put<MailSetting>('/platform/integrations/mail', input)
  const hasPassword = input.password ? true : secrets.has('mail.password')
  if (input.enabled && (!input.username || !hasPassword)) {
    return Promise.reject(new Error('메일 발송을 켜려면 보내는 메일 주소와 앱 비밀번호가 모두 필요합니다.'))
  }
  Object.assign(mailStore, { enabled: input.enabled, host: input.host, port: input.port, username: input.username.trim().toLowerCase(), fromName: input.fromName })
  putSecret('mail.password', input.password)
  audit(`메일 발송 설정 변경 (사용 ${input.enabled ? 'ON' : 'OFF'})`)
  return getMailSetting()
}

/** 저장된 계정으로 실제 메일 1건을 보낸다 */
export function testMail(to: string): Promise<{ ok: boolean; message: string }> {
  if (REAL) return post('/platform/integrations/mail/test', { to })
  const ok = mailStore.enabled && !!mailStore.username && secrets.has('mail.password')
  const msg = ok ? `테스트 메일을 보냈습니다 (${to})` : '보내지 못했습니다. 메일 주소와 앱 비밀번호를 저장하고 사용을 켜세요.'
  mailStore.lastTestedAt = new Date().toISOString()
  mailStore.lastTestMessage = msg
  return respond({ ok, message: msg }, 900)
}

export function listTenantMails(): Promise<TenantMail[]> {
  if (REAL) return get<TenantMail[]>('/platform/integrations/mail/tenants')
  return respond(
    db.tenants.map((t) => {
      const m = tenantMails.get(t.id)
      const configured = !!m?.username && secrets.has(`mail.${t.id}`)
      return {
        tenantId: t.id,
        tenantName: t.name,
        enabled: m?.enabled ?? false,
        host: m?.host ?? 'smtp.gmail.com',
        port: m?.port ?? 587,
        username: m?.username ?? '',
        password: secretOf(`mail.${t.id}`),
        fromName: m?.fromName ?? '',
        useShared: m?.useShared ?? true,
        status: mailStatus(m?.enabled ?? false, configured, null),
        lastTestedAt: m?.lastTestedAt ?? null,
        lastTestMessage: m?.lastTestMessage ?? null,
      }
    }),
  )
}

export function saveTenantMail(tenantId: string, input: TenantMailInput): Promise<void> {
  if (REAL) return put<unknown>(`/platform/integrations/mail/tenants/${tenantId}`, input).then(() => undefined)
  const hasPassword = input.password ? true : secrets.has(`mail.${tenantId}`)
  if (input.enabled && (!input.username || !hasPassword)) {
    return Promise.reject(new Error('학원 계정을 쓰려면 보내는 메일 주소와 앱 비밀번호가 모두 필요합니다.'))
  }
  const prev = tenantMails.get(tenantId)
  tenantMails.set(tenantId, { ...input, username: input.username.trim().toLowerCase(), lastTestedAt: prev?.lastTestedAt ?? null, lastTestMessage: prev?.lastTestMessage ?? null })
  putSecret(`mail.${tenantId}`, input.password)
  audit(`${db.tenants.find((t) => t.id === tenantId)?.name} 메일 계정 설정 변경`)
  return respond(undefined, 350)
}

export function testTenantMail(tenantId: string, to: string): Promise<{ ok: boolean; message: string }> {
  if (REAL) return post(`/platform/integrations/mail/tenants/${tenantId}/test`, { to })
  const m = tenantMails.get(tenantId)
  const own = !!m?.enabled && !!m.username && secrets.has(`mail.${tenantId}`)
  const shared = (m?.useShared ?? true) && mailStore.enabled && secrets.has('mail.password')
  const ok = own || shared
  const msg = ok ? `테스트 메일을 보냈습니다 (${to}, ${own ? '학원 계정' : '공용 계정'})` : '보낼 계정이 없습니다. 학원 계정을 설정하거나 공용 계정 사용을 켜세요.'
  if (m) Object.assign(m, { lastTestedAt: new Date().toISOString(), lastTestMessage: msg })
  return respond({ ok, message: msg }, 900)
}

export const integrationsReal = REAL

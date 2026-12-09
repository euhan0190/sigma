/** 문자·알림톡 발송 — 실제 백엔드 API (FR-AC-070~072). 03_contracts/03_api-catalog.md 2.8절 */
import { del, get, post, put } from './client'

export interface AlimtalkTemplate {
  id: string
  name: string
  content: string
  alimtalkTemplateCode: string
  variables: string[]
}

export type Scope = 'ALL_GUARDIANS' | 'STUDENTS' | 'PHONES'

export type SendChannel = 'ALIMTALK' | 'SMS'

export interface SendInput {
  /** ALIMTALK = 템플릿 발송, SMS = 내용 직접 입력 (90byte 넘으면 LMS) */
  channel: SendChannel
  templateId?: string
  content?: string
  title?: string
  variables: Record<string, string>
  recipients: { scope: Scope; studentIds?: string[]; phones?: string[] }
  scheduledAt?: string | null
}

export interface Estimate {
  recipients: number
  excluded: number
  points: number
  balance: number
  blockedReason: 'INSUFFICIENT_POINTS' | 'ALIMTALK_BLOCKED' | null
  /** 문자일 때 DEVICE = 학원 휴대폰(포인트 차감 없음), VENDOR = 문자 대행사. 알림톡은 null */
  route: 'DEVICE' | 'VENDOR' | null
}

export interface HistoryRow {
  id: string
  title: string
  targetLabel: string
  status: 'QUEUED' | 'SENDING' | 'DONE' | 'PARTIAL' | 'CANCELED' | 'FAILED'
  total: number
  success: number
  fail: number
  points: number
  createdAt: string
  scheduledAt: string | null
  completedAt: string | null
  errorMessage: string | null
  requester: string | null
  channel: 'SMS' | 'LMS' | 'ALIMTALK'
  /** 보낸 문구 앞부분 (줄바꿈은 공백으로) */
  preview: string
  /** 실패한 수신자가 있고 아직 재발송하지 않았으면 true */
  resendable?: boolean
  /** 재발송한 발송 ID */
  resentId?: string | null
}

export interface RecipientRow {
  name: string | null
  phone: string
  status: 'PENDING' | 'SENT' | 'DELIVERED' | 'FAILED'
  resultCode: string | null
  sentAt: string | null
  /** 변수(학생명 등)를 채운 실제 발송 문구 */
  content: string | null
  /** 알림톡 실패로 문자로 대신 보냄 */
  fallbackSms: boolean
}

export interface SendDetail {
  id: string
  title: string
  targetLabel: string
  channel: 'SMS' | 'LMS' | 'ALIMTALK'
  route: 'VENDOR' | 'DEVICE'
  triggerType: 'MANUAL' | 'AUTO'
  eventCode: string | null
  ad: boolean
  alimtalkTemplateCode: string | null
  /** 보낸 문구 원문 (변수 채우기 전) */
  content: string
  createdAt: string
  scheduledAt: string | null
  completedAt: string | null
  requester: string | null
}

/** 학원 안에서 템플릿에 자동으로 채워지는 변수 */
export const AUTO_VARIABLES = ['학생명', '학원명']

export const listTemplates = () => get<AlimtalkTemplate[]>('/academy/message-templates')
export const createTemplate = (t: { name: string; content: string; alimtalkTemplateCode: string }) => post<AlimtalkTemplate>('/academy/message-templates', t)
export const updateTemplate = (id: string, t: { name: string; content: string; alimtalkTemplateCode: string }) => put<void>(`/academy/message-templates/${id}`, t)
export const deleteTemplate = (id: string) => del<void>(`/academy/message-templates/${id}`)
export const estimate = (input: SendInput) => post<Estimate>('/academy/message-sends/estimate', input)
export const send = (input: SendInput) => post<{ id: string; status: string; totalCount: number }>('/academy/message-sends', input)
export const history = () => get<HistoryRow[]>('/academy/message-sends')
export const recipients = (id: string) => get<RecipientRow[]>(`/academy/message-sends/${id}/recipients`)
export const sendDetail = (id: string) => get<SendDetail>(`/academy/message-sends/${id}`)
export const cancel = (id: string) => post<void>(`/academy/message-sends/${id}/cancel`)
/** 실패한 수신자에게만 다시 보낸다 (한 발송당 한 번) */
export const resend = (id: string) => post<{ id: string; status: string; totalCount: number; pointsReserved: number }>(`/academy/message-sends/${id}/resend`)
export const points = () => get<{ balance: number; prices?: Record<'ALIMTALK' | 'SMS' | 'LMS', number>; recent: { type: string; amount: number; balance_after: number; memo: string; created_at: string }[] }>('/academy/message-points')

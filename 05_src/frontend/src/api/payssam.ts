/**
 * 학원 설정 > 결제선생: 학원이 결제선생(페이민트)에서 받은 API Key·파트너 사용자 코드(member)·파트너 매장 코드(merchant)를 등록한다 (SETTINGS_WRITE).
 * 켜 두면 청구서의 [결제 안내 발송]이 결제선생 모바일 청구서로 나가고, 보호자가 결제하면 콜백으로 수납이 자동 기록된다.
 * 비밀 값 규칙은 다른 연동 설정과 같다: 조회는 끝 4자리만, 저장 시 apiKey null = 그대로, 문자열 = 교체.
 * 백엔드: /api/v1/academy/settings/payssam, /api/v1/academy/invoices/{id}/payssam/sync
 */
import { get, isReal, post, put, respond } from './client'
import type { MaskedSecret } from './integrations'

const REAL = isReal('billing')
const BASE = '/academy/settings/payssam'

export type PaySsamEnv = 'SANDBOX' | 'PROD'
export type PaySsamSendType = 'TALK' | 'URL'
export type PaySsamState = 'W' | 'F' | 'C' | 'D'

export interface PaySsamSettings {
  enabled: boolean
  env: PaySsamEnv
  sandboxUrl: string
  /** 운영 API 주소 (연동 검수 후 결제선생이 알려 준다) */
  baseUrl: string | null
  apiKey: MaskedSecret
  member: string | null
  merchant: string | null
  sendType: PaySsamSendType
  billIssuer: string | null
  expireDays: number
  /** 결제선생에 등록할 결제 완료 콜백 주소 (청구서마다 자동으로 넘긴다) */
  callbackUrl: string
  status: 'OFF' | 'NOT_TESTED' | 'OK' | 'ERROR'
  lastTestedAt: string | null
  lastTestMessage: string | null
}

export interface PaySsamInput {
  enabled: boolean
  env: PaySsamEnv
  baseUrl: string | null
  apiKey: string | null
  member: string
  merchant: string
  sendType: PaySsamSendType
  billIssuer: string
  expireDays: number
}

export const PAYSSAM_STATE: Record<PaySsamState, { tone: 'info' | 'good' | 'neutral' | 'warning'; label: string }> = {
  W: { tone: 'info', label: '결제 대기' },
  F: { tone: 'good', label: '결제 완료' },
  C: { tone: 'warning', label: '결제 취소' },
  D: { tone: 'neutral', label: '파기' },
}

// 예시 데이터: 새로고침하면 처음으로 돌아간다
const mock: PaySsamSettings = {
  enabled: false,
  env: 'SANDBOX',
  sandboxUrl: 'https://sandbox.paymint.co.kr/partner',
  baseUrl: null,
  apiKey: { configured: false, last4: null, updatedAt: null },
  member: null,
  merchant: null,
  sendType: 'TALK',
  billIssuer: null,
  expireDays: 14,
  callbackUrl: `${location.origin}/api/v1/webhooks/payssam/(학원 ID)`,
  status: 'OFF',
  lastTestedAt: null,
  lastTestMessage: null,
}

export function getPaySsam(): Promise<PaySsamSettings> {
  if (REAL) return get<PaySsamSettings>(BASE)
  return respond({ ...mock })
}

export function savePaySsam(input: PaySsamInput): Promise<PaySsamSettings> {
  if (REAL) return put<PaySsamSettings>(BASE, input)
  if (input.enabled && !input.apiKey && !mock.apiKey.configured) return Promise.reject(new Error('사용하려면 API Key를 입력하세요.'))
  Object.assign(mock, { ...input, apiKey: input.apiKey ? { configured: true, last4: input.apiKey.slice(-4), updatedAt: new Date().toISOString() } : mock.apiKey, status: input.enabled ? 'NOT_TESTED' : 'OFF' })
  return respond({ ...mock })
}

export function testPaySsam(): Promise<{ ok: boolean; message: string }> {
  if (REAL) return post<{ ok: boolean; message: string }>(`${BASE}/test`)
  return respond({ ok: mock.apiKey.configured, message: mock.apiKey.configured ? '연결 성공 · 쌤포인트 잔액 1,000P (예시)' : 'API Key를 먼저 저장하세요.' })
}

/** 결제선생에서 청구서 상태를 읽어 수납에 반영 (콜백을 못 받았을 때) */
export function syncPaySsamInvoice(invoiceId: string): Promise<{ state: PaySsamState }> {
  if (REAL) return post<{ state: PaySsamState }>(`/academy/invoices/${invoiceId}/payssam/sync`)
  return respond({ state: 'W' as PaySsamState })
}

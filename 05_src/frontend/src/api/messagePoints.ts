/**
 * 운영 콘솔 > 메시지 포인트: 학원별 잔액·충전, 1건당 차감 포인트, 공용 알림톡 채널 사용 허용.
 * 충전·차감(POST /platform/tenants/{id}/message-points)은 integrations.chargePoints를 쓴다.
 */
import { get, isReal, put, respond } from './client'
import { db } from './mock/db'

const REAL = isReal('integrations')

/** 1건당 차감 포인트 */
export interface PointPrices {
  alimtalk: number
  sms: number
  lms: number
}

/** 학원별 단가. null이면 기본 단가 */
export interface TenantPrices {
  alimtalk: number | null
  sms: number | null
  lms: number | null
}

export interface TenantPoints {
  tenantId: string
  tenantName: string
  planCode: string | null
  tenantStatus: string
  balance: number
  usedThisMonth: number
  chargedThisMonth: number
  channelStatus: 'CONNECTED' | 'PENDING' | 'NOT_REGISTERED' | 'ERROR'
  channelId: string | null
  useSharedChannel: boolean
  prices: TenantPrices
  lastUsedAt: string | null
}

export interface LedgerRow {
  id: string
  type: 'CHARGE' | 'GRANT' | 'USE' | 'REFUND' | 'EXPIRE'
  amount: number
  balanceAfter: number
  refType: string | null
  memo: string | null
  createdAt: string
}

// ---------------------------------------------------------------- 예시 저장소
const mockPrices: PointPrices = { alimtalk: 1, sms: 1, lms: 3 }
const mockTenants = new Map<string, { useShared: boolean; prices: TenantPrices }>()
const policyOf = (id: string) => {
  if (!mockTenants.has(id)) mockTenants.set(id, { useShared: true, prices: { alimtalk: null, sms: null, lms: null } })
  return mockTenants.get(id)!
}

export function getPointPrices(): Promise<{ prices: PointPrices; updatedAt: string | null }> {
  if (REAL) return get('/platform/message-points/prices')
  return respond({ prices: { ...mockPrices }, updatedAt: null })
}

export function savePointPrices(input: PointPrices): Promise<{ prices: PointPrices; updatedAt: string | null }> {
  if (REAL) return put('/platform/message-points/prices', input)
  Object.assign(mockPrices, input)
  return respond({ prices: { ...mockPrices }, updatedAt: new Date().toISOString() }, 300)
}

export function listTenantPoints(): Promise<TenantPoints[]> {
  if (REAL) return get('/platform/message-points/tenants')
  return respond(
    db.tenants.map((t, i) => {
      const p = policyOf(t.id)
      return {
        tenantId: t.id,
        tenantName: t.name,
        planCode: t.planCode,
        tenantStatus: 'ACTIVE',
        balance: 1200 - i * 150,
        usedThisMonth: 80 + i * 13,
        chargedThisMonth: i % 2 ? 0 : 500,
        channelStatus: i === 0 ? 'CONNECTED' : 'NOT_REGISTERED',
        channelId: i === 0 ? '@시그마수학' : null,
        useSharedChannel: p.useShared,
        prices: { ...p.prices },
        lastUsedAt: new Date().toISOString(),
      }
    }),
  )
}

export function saveTenantPolicy(tenantId: string, input: { useSharedChannel: boolean; prices: TenantPrices }): Promise<void> {
  if (REAL) return put<unknown>(`/platform/tenants/${tenantId}/message-policy`, input).then(() => undefined)
  const p = policyOf(tenantId)
  p.useShared = input.useSharedChannel
  p.prices = { ...input.prices }
  return respond(undefined, 250)
}

export function getTenantLedger(tenantId: string): Promise<{ balance: number; rows: LedgerRow[] }> {
  if (REAL) return get(`/platform/tenants/${tenantId}/message-points`)
  const now = Date.now()
  return respond({
    balance: 1200,
    rows: [
      { id: '1', type: 'USE', amount: -12, balanceAfter: 1200, refType: 'MESSAGE_SEND', memo: '결석 안내', createdAt: new Date(now - 3600e3).toISOString() },
      { id: '2', type: 'CHARGE', amount: 1000, balanceAfter: 1212, refType: null, memo: '운영자 충전', createdAt: new Date(now - 86400e3).toISOString() },
    ],
  })
}

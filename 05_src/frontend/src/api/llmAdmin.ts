/**
 * 운영 콘솔 — AI(LLM) 연동과 학원별 AI 사용량 한도·과금 (최고 관리자 전용).
 * 백엔드: /api/v1/platform/integrations/llm/**
 * 비밀 값 규칙은 다른 연동 설정과 같다: 조회는 끝 4자리만, 저장 시 apiKey null = 그대로, 문자열 = 교체.
 */
import { reactive } from 'vue'
import { get, isReal, post, put, respond } from './client'
import { db } from './mock/db'
import type { MaskedSecret } from './integrations'

const REAL = isReal('integrations')
const BASE = '/platform/integrations/llm'

export type LlmProvider = 'CLAUDE' | 'OPENAI' | 'GEMINI' | 'DEEPSEEK'
export type LlmStatus = 'OK' | 'ERROR' | 'NOT_TESTED' | 'OFF'
export type OveragePolicy = 'BLOCK' | 'CHARGE'
/** 호출에 쓴 키: 학원이 등록한 키 / 운영사 공용 키 */
export type KeySource = 'TENANT' | 'PLATFORM'

export const PROVIDER_LABEL: Record<LlmProvider, string> = { CLAUDE: 'Claude(Anthropic)', OPENAI: 'OpenAI', GEMINI: 'Google Gemini', DEEPSEEK: 'DeepSeek' }

export interface LlmProviderSetting {
  provider: LlmProvider
  label: string
  enabled: boolean
  model: string
  defaultModel: string
  baseUrl: string | null
  apiKey: MaskedSecret
  supportsFiles: boolean
  supportsImages: boolean
  status: LlmStatus
  lastTestedAt: string | null
  lastTestMessage: string | null
}

export interface LlmSettings {
  activeProvider: LlmProvider | null
  providers: LlmProviderSetting[]
  usage: { month: string; calls: number; failures: number; inputTokens: number; outputTokens: number }
  recent: { at: string; tenantName: string | null; provider: LlmProvider; model: string; purpose: string; ok: boolean; inputTokens: number; outputTokens: number; message: string | null; keySource: KeySource }[]
}

export interface PlanQuota {
  planId: string
  planCode: string
  planName: string
  aiEnabled: boolean
  includedTokens: number | null
  overagePolicy: OveragePolicy
  overagePricePer1k: number
  overageCapTokens: number | null
}

export type QuotaStatus = 'OK' | 'NEAR' | 'LIMIT' | 'BLOCKED' | 'DISABLED'

export interface TenantUsageRow {
  tenantId: string
  tenantName: string
  planCode: string
  planName: string
  calls: number
  failures: number
  usedTokens: number
  includedTokens: number | null
  overageTokens: number
  overageCharge: number
  policy: OveragePolicy
  status: QuotaStatus
  hasOverride: boolean
  /** 학원 키 사용 (참고용 — 한도·과금 대상 아님) */
  ownKeyCalls: number
  ownKeyTokens: number
  usesOwnKey: boolean
}

export interface TenantUsage {
  month: string
  totals: { calls: number; usedTokens: number; overageCharge: number }
  rows: TenantUsageRow[]
}

export interface TenantOverride {
  aiEnabled: boolean | null
  includedTokens: number | null
  overagePolicy: OveragePolicy | null
  overagePricePer1k: number | null
  overageCapTokens: number | null
  memo: string | null
}

// =====================================================================
// 예시 데이터
// =====================================================================
const DEFAULT_MODEL: Record<LlmProvider, string> = { CLAUDE: 'claude-opus-5-5', OPENAI: 'gpt-4.1', GEMINI: 'gemini-2.5-flash', DEEPSEEK: 'deepseek-chat' }
const unset = (): MaskedSecret => ({ configured: false, last4: null, updatedAt: null })
const m = reactive({
  active: 'CLAUDE' as LlmProvider | null,
  providers: (Object.keys(PROVIDER_LABEL) as LlmProvider[]).map<LlmProviderSetting>((p) => ({
    provider: p,
    label: PROVIDER_LABEL[p],
    enabled: p === 'CLAUDE',
    model: DEFAULT_MODEL[p],
    defaultModel: DEFAULT_MODEL[p],
    baseUrl: null,
    apiKey: p === 'CLAUDE' ? { configured: true, last4: 'x9Qa', updatedAt: new Date(Date.now() - 86400000 * 3).toISOString() } : unset(),
    supportsFiles: true,
    supportsImages: p !== 'DEEPSEEK',
    status: p === 'CLAUDE' ? 'OK' : 'OFF',
    lastTestedAt: p === 'CLAUDE' ? new Date(Date.now() - 86400000).toISOString() : null,
    lastTestMessage: p === 'CLAUDE' ? '연결 성공 (1.2초)' : null,
  })),
  quotas: [
    { planId: 'plan-basic', planCode: 'BASIC', planName: 'Basic', aiEnabled: true, includedTokens: 200_000, overagePolicy: 'BLOCK', overagePricePer1k: 0, overageCapTokens: null },
    { planId: 'plan-standard', planCode: 'STANDARD', planName: 'Standard', aiEnabled: true, includedTokens: 1_000_000, overagePolicy: 'CHARGE', overagePricePer1k: 30, overageCapTokens: 2_000_000 },
    { planId: 'plan-premium', planCode: 'PREMIUM', planName: 'Premium', aiEnabled: true, includedTokens: 5_000_000, overagePolicy: 'CHARGE', overagePricePer1k: 20, overageCapTokens: null },
  ] as PlanQuota[],
  overrides: {} as Record<string, TenantOverride>,
})
/** 학원별 예시 사용량 (월·학원마다 고정된 값) */
function fakeUsed(tenantId: string, month: string): number {
  let h = 0
  for (const ch of tenantId + month) h = (h * 31 + ch.charCodeAt(0)) >>> 0
  return h % 5 === 0 ? 0 : (h % 2_400) * 1000
}

function snapshot(): LlmSettings {
  const recent = db.tenants.slice(0, 12).map((t, i) => ({
    at: new Date(Date.now() - i * 3_700_000).toISOString(),
    tenantName: t.name,
    provider: 'CLAUDE' as LlmProvider,
    model: 'claude-opus-5-5',
    purpose: i % 4 === 3 ? 'WORKSHEET_FILE' : 'WORKSHEET_GENERATE',
    ok: i % 7 !== 5,
    inputTokens: 1800 + i * 120,
    outputTokens: i % 7 === 5 ? 0 : 4200 + i * 300,
    message: i % 7 === 5 ? '요청 시간 초과' : null,
    keySource: (i % 5 === 2 ? 'TENANT' : 'PLATFORM') as KeySource,
  }))
  return {
    activeProvider: m.active,
    providers: m.providers,
    usage: { month: new Date().toISOString().slice(0, 7), calls: 412, failures: 9, inputTokens: 1_284_000, outputTokens: 3_912_000 },
    recent,
  }
}
function effective(tenantId: string, planCode: string) {
  const q = m.quotas.find((x) => x.planCode === planCode)!
  const o = m.overrides[tenantId]
  return {
    aiEnabled: o?.aiEnabled ?? q.aiEnabled,
    includedTokens: o?.includedTokens ?? q.includedTokens,
    policy: o?.overagePolicy ?? q.overagePolicy,
    price: o?.overagePricePer1k ?? q.overagePricePer1k,
    cap: o?.overageCapTokens ?? q.overageCapTokens,
  }
}

// =====================================================================
// AI 연동
// =====================================================================
export function getLlmSettings(): Promise<LlmSettings> {
  if (REAL) return get(BASE)
  return respond(snapshot())
}

export function saveLlmProvider(provider: LlmProvider, input: { enabled?: boolean; model?: string; baseUrl?: string | null; apiKey?: string | null }): Promise<LlmSettings> {
  if (REAL) return put(`${BASE}/providers/${provider}`, input)
  const p = m.providers.find((x) => x.provider === provider)!
  if (input.enabled !== undefined) p.enabled = input.enabled
  if (input.model !== undefined) p.model = input.model || p.defaultModel
  if (input.baseUrl !== undefined) p.baseUrl = input.baseUrl || null
  if (input.apiKey) p.apiKey = { configured: true, last4: input.apiKey.slice(-4), updatedAt: new Date().toISOString() }
  p.status = !p.enabled ? 'OFF' : p.apiKey.configured ? (p.status === 'OFF' ? 'NOT_TESTED' : p.status) : 'NOT_TESTED'
  if (!p.enabled && m.active === provider) m.active = null
  return respond(snapshot())
}

export function setActiveLlmProvider(provider: LlmProvider | null): Promise<LlmSettings> {
  if (REAL) return put(`${BASE}/active`, { provider })
  if (provider) {
    const p = m.providers.find((x) => x.provider === provider)!
    if (!p.enabled || !p.apiKey.configured) return Promise.reject(new Error('사용 중이고 API 키가 있는 공급자만 고를 수 있습니다.'))
  }
  m.active = provider
  return respond(snapshot())
}

export function testLlmProvider(provider: LlmProvider): Promise<{ ok: boolean; message: string }> {
  if (REAL) return post(`${BASE}/providers/${provider}/test`)
  const p = m.providers.find((x) => x.provider === provider)!
  const ok = p.apiKey.configured
  p.status = ok ? 'OK' : 'ERROR'
  p.lastTestedAt = new Date().toISOString()
  p.lastTestMessage = ok ? '연결 성공 (예시)' : 'API 키가 없습니다.'
  return respond({ ok, message: p.lastTestMessage }, 700)
}

// =====================================================================
// 사용량 한도·과금
// =====================================================================
export function listPlanQuotas(): Promise<PlanQuota[]> {
  if (REAL) return get(`${BASE}/billing/plans`)
  return respond(m.quotas)
}

export function savePlanQuota(planCode: string, input: Omit<PlanQuota, 'planId' | 'planCode' | 'planName'>): Promise<PlanQuota[]> {
  if (REAL) return put(`${BASE}/billing/plans/${planCode}`, input)
  Object.assign(m.quotas.find((q) => q.planCode === planCode)!, input)
  return respond(m.quotas)
}

export function getTenantUsage(month: string): Promise<TenantUsage> {
  if (REAL) return get(`${BASE}/billing/tenants?month=${month}`)
  const rows = db.tenants
    .filter((t) => t.status !== 'CANCELED')
    .map<TenantUsageRow>((t) => {
      const e = effective(t.id, t.planCode)
      const used = e.aiEnabled ? fakeUsed(t.id, month) : 0
      const over = e.includedTokens === null ? 0 : Math.max(0, used - e.includedTokens)
      const billable = e.policy === 'CHARGE' ? (e.cap === null ? over : Math.min(over, e.cap)) : 0
      const status: QuotaStatus = !e.aiEnabled
        ? 'DISABLED'
        : e.includedTokens === null
          ? 'OK'
          : used >= e.includedTokens
            ? e.policy === 'BLOCK' || (e.cap !== null && used >= e.includedTokens + e.cap)
              ? 'BLOCKED'
              : 'LIMIT'
            : used >= e.includedTokens * 0.8
              ? 'NEAR'
              : 'OK'
      const plan = db.plans.find((p) => p.code === t.planCode)!
      const own = fakeUsed(`own-${t.id}`, month) % 7 === 0 ? fakeUsed(t.id, `${month}-own`) : 0
      return {
        tenantId: t.id,
        tenantName: t.name,
        planCode: t.planCode,
        planName: plan.name,
        calls: Math.round(used / 5200),
        failures: used ? Math.round(used / 180_000) : 0,
        usedTokens: used,
        includedTokens: e.includedTokens,
        overageTokens: over,
        overageCharge: Math.ceil((billable / 1000) * e.price),
        policy: e.policy,
        status,
        hasOverride: !!m.overrides[t.id],
        ownKeyCalls: own ? Math.round(own / 4800) : 0,
        ownKeyTokens: own,
        usesOwnKey: own > 0,
      }
    })
    .sort((a, b) => b.usedTokens - a.usedTokens)
  return respond({
    month,
    totals: { calls: rows.reduce((s, r) => s + r.calls, 0), usedTokens: rows.reduce((s, r) => s + r.usedTokens, 0), overageCharge: rows.reduce((s, r) => s + r.overageCharge, 0) },
    rows,
  })
}

const EMPTY_OVERRIDE: TenantOverride = { aiEnabled: null, includedTokens: null, overagePolicy: null, overagePricePer1k: null, overageCapTokens: null, memo: null }

export function getTenantOverride(tenantId: string): Promise<TenantOverride> {
  if (REAL) return get(`${BASE}/billing/tenants/${tenantId}/override`)
  return respond(m.overrides[tenantId] ?? EMPTY_OVERRIDE)
}

export function saveTenantOverride(tenantId: string, input: TenantOverride): Promise<void> {
  if (REAL) return put(`${BASE}/billing/tenants/${tenantId}/override`, input)
  const empty = Object.values(input).every((v) => v === null || v === '')
  if (empty) delete m.overrides[tenantId]
  else m.overrides[tenantId] = { ...input }
  return respond(undefined)
}

/**
 * 학원 설정 > AI 연동: 학원이 자기 LLM API 키를 등록해 AI 문제 생성에 쓴다 (SETTINGS_WRITE).
 * 키 선택: 학원 키(고른 공급자가 켜져 있고 키가 있으면) → 없으면 운영사 공용 키(useShared일 때, 한도·과금 적용) → 둘 다 없으면 사용 불가.
 * 비밀 값 규칙은 다른 연동 설정과 같다: 조회는 끝 4자리만, 저장 시 apiKey null = 그대로, 문자열 = 교체.
 * 백엔드: /api/v1/academy/settings/llm
 */
import { reactive } from 'vue'
import { get, isReal, post, put, respond } from './client'
import { PROVIDER_LABEL, type KeySource, type LlmProvider, type LlmProviderSetting } from './llmAdmin'
import type { AiUsage } from './aiWorksheet'

const REAL = isReal('settings')
const BASE = '/academy/settings/llm'

export interface AcademyLlmSettings {
  activeProvider: LlmProvider | null
  useShared: boolean
  sharedAvailable: boolean
  sharedProviderLabel: string | null
  /** 지금 호출하면 쓰일 키 (null = AI 사용 불가) */
  keySource: KeySource | null
  providers: LlmProviderSetting[]
  ownUsage: { month: string; calls: number; inputTokens: number; outputTokens: number }
  sharedUsage: AiUsage | null
}

// =====================================================================
// 예시 데이터 (AI 문제 생성 예시의 ai-status도 이 값을 따른다)
// =====================================================================
const DEFAULT_MODEL: Record<LlmProvider, string> = { CLAUDE: 'claude-opus-5-5', OPENAI: 'gpt-4.1', GEMINI: 'gemini-2.5-flash', DEEPSEEK: 'deepseek-chat' }
export const academyLlmMock = reactive({
  active: null as LlmProvider | null,
  useShared: true,
  providers: (Object.keys(PROVIDER_LABEL) as LlmProvider[]).map<LlmProviderSetting>((p) => ({
    provider: p,
    label: PROVIDER_LABEL[p],
    enabled: false,
    model: DEFAULT_MODEL[p],
    defaultModel: DEFAULT_MODEL[p],
    baseUrl: null,
    apiKey: { configured: false, last4: null, updatedAt: null },
    supportsFiles: true,
    supportsImages: p !== 'DEEPSEEK',
    status: 'OFF',
    lastTestedAt: null,
    lastTestMessage: null,
  })),
  ownCalls: 0,
  ownTokens: 0,
})

/** 예시: 지금 쓰일 키 (운영사 공용 키는 예시에서 항상 Claude로 켜져 있다고 본다) */
export function mockKeySource(): KeySource | null {
  const own = academyLlmMock.providers.find((p) => p.provider === academyLlmMock.active)
  if (own && own.enabled && own.apiKey.configured) return 'TENANT'
  return academyLlmMock.useShared ? 'PLATFORM' : null
}

function snapshot(sharedUsage: AiUsage | null): AcademyLlmSettings {
  const month = new Date().toISOString().slice(0, 7)
  return {
    activeProvider: academyLlmMock.active,
    useShared: academyLlmMock.useShared,
    sharedAvailable: true,
    sharedProviderLabel: 'Claude(Anthropic)',
    keySource: mockKeySource(),
    providers: academyLlmMock.providers,
    ownUsage: { month, calls: academyLlmMock.ownCalls, inputTokens: Math.round(academyLlmMock.ownTokens * 0.3), outputTokens: Math.round(academyLlmMock.ownTokens * 0.7) },
    sharedUsage,
  }
}
async function mockSnapshot() {
  const { mockSharedUsage } = await import('./aiWorksheet')
  return snapshot(academyLlmMock.useShared ? mockSharedUsage() : null)
}

// =====================================================================
// API
// =====================================================================
export function getAcademyLlm(): Promise<AcademyLlmSettings> {
  if (REAL) return get(BASE)
  return mockSnapshot().then((s) => respond(s))
}

export function saveAcademyLlmProvider(provider: LlmProvider, input: { enabled?: boolean; model?: string; baseUrl?: string | null; apiKey?: string | null }): Promise<AcademyLlmSettings> {
  if (REAL) return put(`${BASE}/providers/${provider}`, input)
  const p = academyLlmMock.providers.find((x) => x.provider === provider)!
  if (input.enabled !== undefined) p.enabled = input.enabled
  if (input.model !== undefined) p.model = input.model || p.defaultModel
  if (input.baseUrl !== undefined) p.baseUrl = input.baseUrl || null
  if (input.apiKey) p.apiKey = { configured: true, last4: input.apiKey.slice(-4), updatedAt: new Date().toISOString() }
  p.status = !p.enabled ? 'OFF' : p.status === 'OK' ? 'OK' : 'NOT_TESTED'
  if (!p.enabled && academyLlmMock.active === provider) academyLlmMock.active = null
  return mockSnapshot().then((s) => respond(s))
}

export function setAcademyLlmActive(provider: LlmProvider | null): Promise<AcademyLlmSettings> {
  if (REAL) return put(`${BASE}/active`, { provider })
  if (provider) {
    const p = academyLlmMock.providers.find((x) => x.provider === provider)!
    if (!p.enabled || !p.apiKey.configured) return Promise.reject(new Error('사용으로 켜고 API 키를 저장한 공급자만 고를 수 있습니다.'))
  }
  academyLlmMock.active = provider
  return mockSnapshot().then((s) => respond(s))
}

export function setAcademyLlmUseShared(useShared: boolean): Promise<AcademyLlmSettings> {
  if (REAL) return put(`${BASE}/use-shared`, { useShared })
  academyLlmMock.useShared = useShared
  return mockSnapshot().then((s) => respond(s))
}

export function testAcademyLlmProvider(provider: LlmProvider): Promise<{ ok: boolean; message: string }> {
  if (REAL) return post(`${BASE}/providers/${provider}/test`)
  const p = academyLlmMock.providers.find((x) => x.provider === provider)!
  const ok = p.apiKey.configured
  p.status = ok ? 'OK' : 'ERROR'
  p.lastTestedAt = new Date().toISOString()
  p.lastTestMessage = ok ? '연결 성공 (예시)' : 'API 키가 없습니다.'
  return respond({ ok, message: p.lastTestMessage }, 600)
}

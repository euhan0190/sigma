/**
 * AI 에이전트 (통계·학생별 리포트). 학원 설정 > AI 연동에서 학원 자체 키를 등록·선택한 학원만 쓸 수 있고, 아니면 메뉴를 숨긴다.
 * 대화는 서버에 저장하지 않는다 — 화면이 지금까지의 대화를 매번 함께 보낸다.
 * 백엔드: /api/v1/academy/ai-agent (권한 REPORT_OPERATION, 도구별로 학생·출결·학습·상담·수납 권한)
 */
import { del, get, isReal, post, put, respond } from './client'
import { mockKeySource } from './academyLlm'

const REAL = isReal('reports')
const BASE = '/academy/ai-agent'

export interface AgentStatus {
  available: boolean
  provider: string | null
  providerLabel: string | null
  model: string | null
  /** 쓸 수 없을 때 안내 */
  message: string | null
}

export interface AgentMessage {
  role: 'user' | 'assistant'
  content: string
}

/** AI가 부른 조회 도구 (args는 JSON 문자열) */
export interface AgentStep {
  tool: string
  args: string
  ok: boolean
  summary: string
}

export interface AgentReply {
  answer: string
  steps: AgentStep[]
  provider: string
  model: string
  inputTokens: number
  outputTokens: number
}

export const TOOL_LABEL: Record<string, string> = {
  academy_overview: '학원 현황',
  monthly_trend: '월별 추이',
  class_stats: '반별 현황',
  find_students: '학생 찾기',
  student_report: '학생 리포트',
  attendance_alerts: '출결 주의 학생',
  learning_alerts: '학습 주의 학생',
  unpaid_invoices: '미납 현황',
}

export function getAgentStatus(): Promise<AgentStatus> {
  if (REAL) return get(`${BASE}/status`)
  const own = mockKeySource() === 'TENANT'
  return respond({
    available: own,
    provider: own ? 'CLAUDE' : null,
    providerLabel: own ? 'Claude(Anthropic)' : null,
    model: own ? 'claude-opus-5-5' : null,
    message: own ? null : '학원 설정 > AI 연동에서 학원 API 키를 등록하고 사용할 AI로 선택하면 AI 에이전트를 쓸 수 있습니다.',
  })
}

export function chatAgent(messages: AgentMessage[]): Promise<AgentReply> {
  if (REAL) return post(`${BASE}/chat`, { messages })
  const last = messages[messages.length - 1]?.content ?? ''
  return respond(
    {
      answer: `## 예시 답변\n\n**"${last.slice(0, 40)}"** 에 대한 예시 답입니다. 실제 연결 모드에서는 학원 데이터를 조회해 답합니다.\n\n| 항목 | 값 |\n| --- | --- |\n| 재원생 | 128명 |\n| 이번 달 출석률 | 94.2% |\n\n- 결석이 잦은 학생 3명은 상담을 권합니다.`,
      steps: [{ tool: 'academy_overview', args: '{}', ok: true, summary: '완료' }],
      provider: 'CLAUDE',
      model: 'claude-opus-5-5',
      inputTokens: 1200,
      outputTokens: 300,
    },
    900,
  )
}

// =====================================================================
// 빠른 질문 (학원 설정 > AI 에이전트). 학원이 바꾼 적이 없으면 기본 질문
// =====================================================================
export interface AgentPreset {
  /** 버튼 이름 (20자) */
  label: string
  /** 보낼 질문 (1000자) */
  prompt: string
}
export interface AgentPresets {
  customized: boolean
  presets: AgentPreset[]
}
export const MAX_PRESETS = 12

const DEFAULT_PRESETS: AgentPreset[] = [
  { label: '이번 달 운영 요약', prompt: '이번 달 학원 운영 현황을 요약하고, 지난달과 비교해 눈에 띄는 점과 권장 조치를 알려 줘.' },
  { label: '최근 6개월 추이', prompt: '최근 6개월 재원생·등록·퇴원·출석률(가능하면 매출) 추이를 표로 보여 주고 해석해 줘.' },
  { label: '반별 현황 비교', prompt: '운영 중인 반별로 정원 대비 수강생, 출석률, 시험 평균, 과제 완료율을 비교하고 관리가 필요한 반을 짚어 줘.' },
  { label: '관리 필요 학생', prompt: '최근 결석·지각이 잦거나 성적·과제 관리가 필요한 학생을 정리하고 학생별 권장 조치를 알려 줘.' },
  { label: '미납 현황', prompt: '현재 미납 현황을 정리하고 연체된 학생 목록과 우선 연락할 순서를 알려 줘.' },
]
let mockPresets: AgentPresets = { customized: false, presets: DEFAULT_PRESETS }

export function getAgentPresets(): Promise<AgentPresets> {
  if (REAL) return get(`${BASE}/presets`)
  return respond(mockPresets)
}

export function saveAgentPresets(presets: AgentPreset[]): Promise<AgentPresets> {
  if (REAL) return put(`${BASE}/presets`, { presets })
  mockPresets = { customized: true, presets: presets.map((p) => ({ ...p })) }
  return respond(mockPresets)
}

export function resetAgentPresets(): Promise<AgentPresets> {
  if (REAL) return del(`${BASE}/presets`)
  mockPresets = { customized: false, presets: DEFAULT_PRESETS }
  return respond(mockPresets)
}

// =====================================================================
// 학생 리포트 작성 지침 (학원 설정 > AI 에이전트). 응답 형식·도구 규칙은 서버가 고정하고 이 지침만 바꾼다
// =====================================================================
export interface ReportPrompt {
  customized: boolean
  prompt: string
  defaultPrompt: string
}
export const MAX_REPORT_PROMPT = 4000

const DEFAULT_REPORT_PROMPT = `학부모에게 보낼 수 있는 정중한 문체로, 다음 순서의 소제목을 씁니다.
1) 기간·수강 반 2) 종합 의견 3) 출결 4) 학습·성적(시험, 단원평가, 과제, 학습 기록) 5) 잘하고 있는 점 6) 보완할 점 7) 다음 달 지도 계획과 가정 협조 사항
학원 내부 메모, 상담 내용, 미납 정보는 사용자가 직접 요청하지 않는 한 학부모용 리포트에 넣지 않습니다.`
let mockReportPrompt: string | null = null
const mockReport = (): ReportPrompt => ({ customized: mockReportPrompt != null, prompt: mockReportPrompt ?? DEFAULT_REPORT_PROMPT, defaultPrompt: DEFAULT_REPORT_PROMPT })

export function getReportPrompt(): Promise<ReportPrompt> {
  if (REAL) return get(`${BASE}/report-prompt`)
  return respond(mockReport())
}

export function saveReportPrompt(prompt: string): Promise<ReportPrompt> {
  if (REAL) return put(`${BASE}/report-prompt`, { prompt })
  mockReportPrompt = prompt
  return respond(mockReport())
}

export function resetReportPrompt(): Promise<ReportPrompt> {
  if (REAL) return del(`${BASE}/report-prompt`)
  mockReportPrompt = null
  return respond(mockReport())
}

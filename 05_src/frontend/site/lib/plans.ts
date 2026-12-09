import { api } from './site'

/** GET /api/v1/public/site/plans 응답 */
export interface PublicPlan {
  code: string
  name: string
  monthlyPrice: number
  yearlyPrice: number
  sortOrder: number
  features: { code: string; enabled: boolean; limit: number | null }[]
  ai: { enabled: boolean; includedTokens: number | null; overagePolicy: 'BLOCK' | 'CHARGE'; overagePricePer1k: number | null } | null
}

/** 요금제 기능 코드 → 화면 문구 (학원관리 앱의 요금제 기능과 같은 코드) */
export const FEATURE_LABEL: Record<string, { label: string; unit?: string; desc: string }> = {
  STUDENT_LIMIT: { label: '재원생', unit: '명', desc: '등록할 수 있는 재원생 수' },
  STAFF_LIMIT: { label: '직원 계정', unit: '개', desc: '원장 포함 사용 중인 직원 계정 수' },
  CONSULTATION: { label: '상담·입학 관리', desc: '문의 → 상담 → 등록 전환 단계 관리' },
  LEARNING: { label: '학습 관리', desc: '과제·시험·성적, 교과과정, AI 문제 생성' },
  CHECKIN: { label: '등하원 체크', desc: '출결 등록 앱(키오스크), 보호자 등하원 알림' },
  PAYROLL: { label: '근무·급여', desc: '강사 근무·급여 관리' },
  MULTI_BRANCH: { label: '다지점', unit: '개 지점', desc: '여러 지점 운영' },
}

export const FEATURE_ORDER = ['STUDENT_LIMIT', 'STAFF_LIMIT', 'CONSULTATION', 'LEARNING', 'CHECKIN', 'PAYROLL', 'MULTI_BRANCH']

export function featureText(f: { code: string; enabled: boolean; limit: number | null }) {
  const meta = FEATURE_LABEL[f.code]
  if (!meta) return f.code
  if (!f.enabled) return meta.label
  if (meta.unit) return f.limit == null ? `${meta.label} 무제한` : `${meta.label} ${f.limit.toLocaleString('ko-KR')}${meta.unit}`
  return meta.label
}

export function aiText(ai: PublicPlan['ai']) {
  if (!ai || !ai.enabled) return 'AI 문제 생성(공용 AI) 미포함'
  const inc = ai.includedTokens == null ? '무제한' : `월 ${(ai.includedTokens / 1000).toLocaleString('ko-KR')}K 토큰`
  if (ai.includedTokens == null) return `공용 AI ${inc}`
  if (ai.overagePolicy === 'BLOCK') return `공용 AI ${inc} (소진 시 다음 달까지 중지)`
  return `공용 AI ${inc} + 초과 1K 토큰당 ${Number(ai.overagePricePer1k ?? 0).toLocaleString('ko-KR')}원`
}

let cache: Promise<PublicPlan[]> | null = null
export function loadPlans() {
  cache ??= api<PublicPlan[]>('/public/site/plans').then((list) => [...list].sort((a, b) => a.sortOrder - b.sortOrder))
  cache.catch(() => (cache = null))
  return cache
}

import { reactive } from 'vue'
import type { LookupGroup } from '@/api/codes'
import type { AttendanceStatus, InvoiceStatus, LeadStatus, PaymentMethod, StudentStatus, TenantStatus } from '@/api/types'

type Tone = 'good' | 'warning' | 'serious' | 'critical' | 'neutral' | 'info'
const TONES: Tone[] = ['good', 'warning', 'serious', 'critical', 'neutral', 'info']

/*
 * 코드 이름표. 학원 설정 > 공통코드에서 고친 이름·색상이 반영되도록 반응형으로 두고,
 * 로그인 후 applyCodes()로 서버 값을 덮어쓴다. 아래 값은 불러오기 전·실패 시 쓰는 기본값이다.
 */

export const STUDENT_STATUS: Record<StudentStatus, { label: string; tone: Tone }> = reactive({
  ENROLLED: { label: '재원', tone: 'good' },
  PAUSED: { label: '휴원', tone: 'warning' },
  WITHDRAWN: { label: '퇴원', tone: 'neutral' },
})

export const ATTENDANCE: Record<AttendanceStatus | 'UNCHECKED', { label: string; tone: Tone; short: string }> = reactive({
  PRESENT: { label: '출석', tone: 'good', short: '출' },
  LATE: { label: '지각', tone: 'warning', short: '지' },
  EARLY_LEAVE: { label: '조퇴', tone: 'serious', short: '조' },
  ABSENT: { label: '결석', tone: 'critical', short: '결' },
  EXCUSED: { label: '사유결석', tone: 'info', short: '사' },
  UNCHECKED: { label: '미체크', tone: 'neutral', short: '-' },
})

export const INVOICE_STATUS: Record<InvoiceStatus, { label: string; tone: Tone }> = reactive({
  PAID: { label: '완납', tone: 'good' },
  PARTIAL: { label: '부분납', tone: 'warning' },
  UNPAID: { label: '미납', tone: 'critical' },
  CANCELED: { label: '취소', tone: 'neutral' },
  REFUNDED: { label: '환불', tone: 'neutral' },
})

export const PAYMENT_METHOD: Record<PaymentMethod, string> = reactive({
  CARD: '카드',
  EASY_PAY: '간편결제',
  VIRTUAL_ACCOUNT: '가상계좌',
  TRANSFER: '계좌이체',
  CASH: '현금',
})

export const LEAD_STATUS: Record<LeadStatus, { label: string; tone: Tone }> = reactive({
  NEW: { label: '신규 문의', tone: 'info' },
  SCHEDULED: { label: '상담 예약', tone: 'warning' },
  CONSULTED: { label: '상담 완료', tone: 'serious' },
  CONVERTED: { label: '등록 전환', tone: 'good' },
  LOST: { label: '미등록', tone: 'neutral' },
})

export const TENANT_STATUS: Record<TenantStatus, { label: string; tone: Tone }> = {
  ACTIVE: { label: '이용 중', tone: 'good' },
  TRIAL: { label: '체험', tone: 'info' },
  PAST_DUE: { label: '결제 실패', tone: 'serious' },
  SUSPENDED: { label: '정지', tone: 'critical' },
  CANCELED: { label: '해지', tone: 'neutral' },
}

/** 선택 상자 옵션 (label: 코드 이름, value: 코드) */
export interface CodeOption {
  label: string
  value: string
}
const same = (...values: string[]): CodeOption[] => values.map((v) => ({ label: v, value: v }))
export const GRADES = reactive(same('초1', '초2', '초3', '초4', '초5', '초6', '중1', '중2', '중3', '고1', '고2', '고3'))
export const LEAD_SOURCES = reactive(same('지인 소개', '네이버 블로그', '맘카페', '인스타그램', '전단지', '재원생 형제', '네이버 플레이스'))
export const INTEREST_SUBJECTS = reactive(same('수학', '영어', '수학+영어', '국어', '과학'))
export const TEACHER_SUBJECTS = reactive(same('수학', '영어', '국어', '과학'))
export const GUARDIAN_RELATION: Record<string, string> = reactive({ MOTHER: '어머니', FATHER: '아버지', GRANDPARENT: '조부모', OTHER: '기타' })
export const GENDER: Record<string, string> = reactive({ M: '남', F: '여' })

/** 화면 선택 상자용 옵션 */
export const mapOptions = (map: Record<string, string>) => Object.entries(map).map(([value, label]) => ({ label, value }))

/** 공통코드(getCodeLookup) 값을 이름표에 반영한다 */
export function applyCodes(groups: LookupGroup[]) {
  const by = new Map(groups.map((g) => [g.groupCode, g.codes]))
  const list = (target: CodeOption[], group: string) => {
    const codes = by.get(group)
    if (codes) target.splice(0, target.length, ...codes.map((c) => ({ label: c.name, value: c.code })))
  }
  const named = (target: Record<string, string>, group: string) => {
    for (const c of by.get(group) ?? []) target[c.code] = c.name
  }
  const toned = (target: Record<string, { label: string; tone: Tone; short?: string }>, group: string) => {
    for (const c of by.get(group) ?? []) {
      const prev = target[c.code]
      const tone = TONES.includes(c.attr1 as Tone) ? (c.attr1 as Tone) : prev?.tone ?? 'neutral'
      target[c.code] = { ...prev, label: c.name, tone, ...(c.attr2 ? { short: c.attr2 } : {}) }
    }
  }
  list(GRADES, 'GRADE')
  list(LEAD_SOURCES, 'LEAD_SOURCE')
  list(INTEREST_SUBJECTS, 'INTEREST_SUBJECT')
  list(TEACHER_SUBJECTS, 'TEACHER_SUBJECT')
  named(GUARDIAN_RELATION, 'GUARDIAN_RELATION')
  named(GENDER, 'GENDER')
  named(PAYMENT_METHOD, 'PAYMENT_METHOD')
  toned(STUDENT_STATUS, 'STUDENT_STATUS')
  toned(ATTENDANCE, 'ATTENDANCE_STATUS')
  toned(INVOICE_STATUS, 'INVOICE_STATUS')
  toned(LEAD_STATUS, 'LEAD_STATUS')
}

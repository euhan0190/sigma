import { ApiError, del, get, isReal, post, put, respond } from './client'
import { applyCodes } from '@/utils/labels'

/**
 * 공통코드 (학원 설정 > 공통코드). 그룹(header)과 코드(detail).
 * 시스템 그룹은 업무 로직과 묶인 값이라 코드 추가·삭제·사용 중지를 막고 이름·순서·속성만 고친다.
 */
export interface LookupCode {
  code: string
  name: string
  attr1: string | null
  attr2: string | null
}
export interface LookupGroup {
  groupCode: string
  name: string
  codes: LookupCode[]
}
export interface CodeGroup {
  groupCode: string
  name: string
  description: string | null
  system: boolean
  sortOrder: number
  enabled: boolean
  codeCount: number
}
export interface CommonCode {
  code: string
  name: string
  sortOrder: number
  enabled: boolean
  attr1: string | null
  attr2: string | null
  description: string | null
}
export type CodeGroupCreate = Pick<CodeGroup, 'groupCode' | 'name' | 'description'> & { sortOrder?: number; enabled?: boolean }
export type CodeGroupUpdate = Pick<CodeGroup, 'name' | 'description' | 'sortOrder' | 'enabled'>

const REAL = isReal('codes')
const BASE = '/academy/settings/code-groups'

/** 화면용: 사용 중인 그룹·코드만 */
export function getCodeLookup(): Promise<LookupGroup[]> {
  if (REAL) return get<LookupGroup[]>('/academy/codes')
  return respond(
    sortedGroups()
      .filter((g) => g.enabled)
      .map((g) => ({ groupCode: g.groupCode, name: g.name, codes: sortedCodes(g.groupCode).filter((c) => c.enabled).map(({ code, name, attr1, attr2 }) => ({ code, name, attr1, attr2 })) })),
    60,
  )
}

/** 공통코드를 불러와 화면 이름표(utils/labels)에 반영한다. 실패하면 기본값을 그대로 쓴다 */
export function loadCodes(): Promise<void> {
  return getCodeLookup()
    .then(applyCodes)
    .catch(() => undefined)
}

export function listCodeGroups(): Promise<CodeGroup[]> {
  if (REAL) return get<CodeGroup[]>(BASE)
  return respond(sortedGroups().map(withCount))
}

export function createCodeGroup(input: CodeGroupCreate): Promise<CodeGroup> {
  if (REAL) return post<CodeGroup>(BASE, input)
  if (!/^[A-Z][A-Z0-9_]{1,39}$/.test(input.groupCode)) return fail(400, 'VALIDATION_FAILED', '그룹 코드는 영문 대문자로 시작하고 영문 대문자·숫자·밑줄(_)로 2~40자입니다')
  if (mockGroups.some((g) => g.groupCode === input.groupCode)) return fail(409, 'CONFLICT', `이미 있는 그룹 코드입니다: ${input.groupCode}`)
  const group = { groupCode: input.groupCode, name: input.name.trim(), description: input.description?.trim() || null, system: false, sortOrder: input.sortOrder ?? Math.max(0, ...mockGroups.map((g) => g.sortOrder)) + 10, enabled: input.enabled ?? true }
  mockGroups.push(group)
  mockCodes[group.groupCode] = []
  return respond(withCount(group))
}

export function updateCodeGroup(groupCode: string, input: CodeGroupUpdate): Promise<CodeGroup> {
  if (REAL) return put<CodeGroup>(`${BASE}/${groupCode}`, input)
  const group = mockGroups.find((g) => g.groupCode === groupCode)
  if (!group) return fail(404, 'NOT_FOUND', '코드 그룹을 찾을 수 없습니다')
  if (group.system && !input.enabled) return fail(409, 'INVALID_STATE', '시스템 그룹은 사용 중지할 수 없습니다.')
  Object.assign(group, { ...input, name: input.name.trim(), description: input.description?.trim() || null })
  return respond(withCount(group))
}

export function deleteCodeGroup(groupCode: string): Promise<void> {
  if (REAL) return del<void>(`${BASE}/${groupCode}`)
  const i = mockGroups.findIndex((g) => g.groupCode === groupCode)
  if (i < 0) return fail(404, 'NOT_FOUND', '코드 그룹을 찾을 수 없습니다')
  if (mockGroups[i]!.system) return fail(409, 'INVALID_STATE', '시스템 그룹은 삭제할 수 없습니다.')
  mockGroups.splice(i, 1)
  delete mockCodes[groupCode]
  return respond(undefined)
}

export function listCodes(groupCode: string): Promise<CommonCode[]> {
  if (REAL) return get<CommonCode[]>(`${BASE}/${groupCode}/codes`)
  return respond(sortedCodes(groupCode))
}

/** 그룹의 코드 목록을 한 번에 저장한다 (빠진 코드는 삭제) */
export function saveCodes(groupCode: string, codes: CommonCode[]): Promise<CommonCode[]> {
  if (REAL) return put<CommonCode[]>(`${BASE}/${groupCode}/codes`, { codes })
  const group = mockGroups.find((g) => g.groupCode === groupCode)
  if (!group) return fail(404, 'NOT_FOUND', '코드 그룹을 찾을 수 없습니다')
  const keys = codes.map((c) => c.code.trim())
  const dup = keys.find((k, i) => keys.indexOf(k) !== i)
  if (dup) return fail(400, 'VALIDATION_FAILED', `코드가 중복됩니다: ${dup}`)
  if (group.system) {
    const existing = (mockCodes[groupCode] ?? []).map((c) => c.code)
    if (existing.length !== keys.length || existing.some((k) => !keys.includes(k))) return fail(409, 'INVALID_STATE', '시스템 그룹은 코드를 추가하거나 삭제할 수 없습니다. 이름·순서·속성만 고칠 수 있습니다.')
    if (codes.some((c) => !c.enabled)) return fail(409, 'INVALID_STATE', '시스템 그룹의 코드는 사용 중지할 수 없습니다.')
  }
  mockCodes[groupCode] = codes.map((c) => ({ ...c, code: c.code.trim(), name: c.name.trim(), attr1: c.attr1?.trim() || null, attr2: c.attr2?.trim() || null, description: c.description?.trim() || null }))
  return respond(sortedCodes(groupCode))
}

function fail(status: number, code: string, detail: string): Promise<never> {
  return Promise.reject(new ApiError({ code, title: detail, status, detail }))
}

// =====================================================================
// 예시 데이터 (개발 모드). 백엔드 V7__common_code.sql 기본값과 맞춘다.
// =====================================================================
type MockGroup = Omit<CodeGroup, 'codeCount'>
type Row = [code: string, name: string, attr1?: string, attr2?: string]

const mockGroups: MockGroup[] = [
  ['GRADE', '학년', '학생·상담·반의 학년', false],
  ['STUDENT_STATUS', '학생 상태', '재원·휴원·퇴원 (속성1: 색상)', true],
  ['GENDER', '성별', '학생 성별', true],
  ['GUARDIAN_RELATION', '보호자 관계', '학생과 보호자의 관계', true],
  ['LEAD_STATUS', '상담 상태', '상담·입학 단계 (속성1: 색상)', true],
  ['LEAD_SOURCE', '유입 경로', '상담 문의가 들어온 경로', false],
  ['INTEREST_SUBJECT', '관심 과목', '상담 문의의 관심 과목', false],
  ['TEACHER_SUBJECT', '담당 과목', '강사의 담당 과목', false],
  ['ATTENDANCE_STATUS', '출결 상태', '출석·지각·조퇴·결석 (속성1: 색상, 속성2: 약칭)', true],
  ['INVOICE_STATUS', '청구 상태', '청구서 납부 상태 (속성1: 색상)', true],
  ['PAYMENT_METHOD', '결제 수단', '수납 결제 수단', true],
].map(([groupCode, name, description, system], i) => ({ groupCode: groupCode as string, name: name as string, description: description as string, system: system as boolean, sortOrder: (i + 1) * 10, enabled: true }))

const same = (...names: string[]): Row[] => names.map((n) => [n, n])
const DEFAULT_CODES: Record<string, Row[]> = {
  GRADE: same('초1', '초2', '초3', '초4', '초5', '초6', '중1', '중2', '중3', '고1', '고2', '고3'),
  STUDENT_STATUS: [['ENROLLED', '재원', 'good'], ['PAUSED', '휴원', 'warning'], ['WITHDRAWN', '퇴원', 'neutral']],
  GENDER: [['M', '남'], ['F', '여']],
  GUARDIAN_RELATION: [['MOTHER', '어머니'], ['FATHER', '아버지'], ['GRANDPARENT', '조부모'], ['OTHER', '기타']],
  LEAD_STATUS: [['NEW', '신규 문의', 'info'], ['SCHEDULED', '상담 예약', 'warning'], ['CONSULTED', '상담 완료', 'serious'], ['CONVERTED', '등록 전환', 'good'], ['LOST', '미등록', 'neutral']],
  LEAD_SOURCE: same('지인 소개', '네이버 블로그', '맘카페', '인스타그램', '전단지', '재원생 형제', '네이버 플레이스'),
  INTEREST_SUBJECT: same('수학', '영어', '수학+영어', '국어', '과학'),
  TEACHER_SUBJECT: same('수학', '영어', '국어', '과학'),
  ATTENDANCE_STATUS: [['PRESENT', '출석', 'good', '출'], ['LATE', '지각', 'warning', '지'], ['EARLY_LEAVE', '조퇴', 'serious', '조'], ['ABSENT', '결석', 'critical', '결'], ['EXCUSED', '사유결석', 'info', '사']],
  INVOICE_STATUS: [['PAID', '완납', 'good'], ['PARTIAL', '부분납', 'warning'], ['UNPAID', '미납', 'critical'], ['CANCELED', '취소', 'neutral'], ['REFUNDED', '환불', 'neutral'], ['PARTIALLY_REFUNDED', '부분환불', 'neutral']],
  PAYMENT_METHOD: [['CARD', '카드'], ['EASY_PAY', '간편결제'], ['VIRTUAL_ACCOUNT', '가상계좌'], ['TRANSFER', '계좌이체'], ['CASH', '현금']],
}
const mockCodes: Record<string, CommonCode[]> = Object.fromEntries(
  Object.entries(DEFAULT_CODES).map(([group, rows]) => [group, rows.map(([code, name, attr1, attr2], i) => ({ code, name, sortOrder: i + 1, enabled: true, attr1: attr1 ?? null, attr2: attr2 ?? null, description: null }))]),
)

function sortedGroups() {
  return [...mockGroups].sort((a, b) => a.sortOrder - b.sortOrder || a.groupCode.localeCompare(b.groupCode))
}
function sortedCodes(groupCode: string) {
  return [...(mockCodes[groupCode] ?? [])].sort((a, b) => a.sortOrder - b.sortOrder || a.code.localeCompare(b.code))
}
function withCount(g: MockGroup): CodeGroup {
  return { ...g, codeCount: mockCodes[g.groupCode]?.length ?? 0 }
}

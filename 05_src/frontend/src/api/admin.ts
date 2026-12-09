/**
 * 직원·권한, 통계, 학원 설정·구독 API (FR-AC-080~105)
 */
import { isReal, respond } from './client'
import * as lessonReal from './lessonReal'
import * as settingsReal from './settingsReal'
import { academy, db, nextId, today } from './mock/db'
import { classesOf, rosterOf, subjectName } from './lookup'
import type { Member, RoleCode } from './types'
import { attendanceRate } from './academy'

// =====================================================================
// 직원·권한 (FR-AC-080~081, 03_contracts/01_permission-codes.md)
// =====================================================================
export const ROLE_LABEL: Record<RoleCode, string> = { OWNER: '원장', MANAGER: '실장', STAFF: '행정', TEACHER: '강사' }

export function listMembers(): Promise<lessonReal.MemberRow[]> {
  if (isReal('staff')) return lessonReal.listMembers()
  return respond(
    db.members.map((m) => ({
      ...m,
      classCount: db.classGroups.filter((c) => c.teacherId === m.id).length,
      studentCount: db.classGroups.filter((c) => c.teacherId === m.id).reduce((s, c) => s + rosterOf(c.id).length, 0),
      weeklyHours: db.classGroups
        .filter((c) => c.teacherId === m.id)
        .flatMap((c) => c.schedule)
        .reduce((s, slot) => s + (Number(slot.endTime.slice(0, 2)) * 60 + Number(slot.endTime.slice(3)) - Number(slot.startTime.slice(0, 2)) * 60 - Number(slot.startTime.slice(3))) / 60, 0),
    })),
  )
}

export const STAFF_LIMIT = 10

export type { AcademyUserRow, UserKind } from './lessonReal'
export const USER_KIND_LABEL: Record<lessonReal.UserKind, string> = { STAFF: '직원', GUARDIAN: '학부모', STUDENT: '학생' }
export const USER_ROLE_LABEL: Record<string, string> = { ...ROLE_LABEL, GUARDIAN: '학부모', STUDENT: '학생' }

/** 사용자 (강사·직원 > 사용자): 이 학원의 모든 로그인 계정. 예시 데이터는 직원만 보여준다 */
export function listAcademyUsers(): Promise<lessonReal.AcademyUserRow[]> {
  if (isReal('staff')) return lessonReal.listAcademyUsers()
  return respond(
    db.members.map((m) => ({
      id: m.id,
      name: m.name,
      kind: 'STAFF' as const,
      roleCode: m.roleCode,
      loginId: null,
      email: m.email ?? null,
      phone: m.phone,
      related: null,
      status: m.status === 'DISABLED' ? ('DISABLED' as const) : ('ACTIVE' as const),
      accountStatus: 'ACTIVE' as const,
      locked: false,
      failedLoginCount: 0,
      mfaEnabled: m.roleCode === 'OWNER',
      hasPassword: true,
      socialProviders: [],
      lastLoginAt: null,
      joinedOn: m.joinedOn,
      shared: false,
      self: m.roleCode === 'OWNER',
      editable: m.roleCode !== 'OWNER',
    })),
    200,
  )
}
export function resetAcademyUserPassword(id: string, newPassword?: string): Promise<{ loginId: string | null; temporaryPassword: string | null; revokedSessions: number }> {
  if (isReal('staff')) return lessonReal.resetAcademyUserPassword(id, newPassword)
  return respond({ loginId: null, temporaryPassword: newPassword ? null : 'Demo1234ab', revokedSessions: 0 }, 300)
}
export type { GuardianCandidate } from './lessonReal'
export function listGuardianCandidates(): Promise<lessonReal.GuardianCandidate[]> {
  if (isReal('staff')) return lessonReal.listGuardianCandidates()
  return respond([], 100)
}
export function createGuardianUser(input: { guardianId: string; loginId: string; password: string; email: string }): Promise<{ id: string; loginId: string; temporaryPassword: string | null }> {
  if (isReal('staff')) return lessonReal.createGuardianUser(input)
  return Promise.reject(new Error('예시 모드에서는 학부모 계정을 만들 수 없습니다.'))
}
export function updateAcademyUser(id: string, input: { name: string; loginId: string; email: string; phone: string | null; roleCode: RoleCode | null }): Promise<void> {
  if (isReal('staff')) return lessonReal.updateAcademyUser(id, input)
  const m = db.members.find((x) => x.id === id)
  if (m) Object.assign(m, { name: input.name, email: input.email, ...(input.roleCode ? { roleCode: input.roleCode } : {}) })
  return respond(undefined, 200)
}
/** 직원은 업무 기록 확인이 있는 직원 삭제 API를, 학부모·학생은 사용자 삭제 API를 쓴다 */
export function deleteAcademyUser(row: { id: string; kind: lessonReal.UserKind }): Promise<void> {
  if (row.kind === 'STAFF') return deleteMember(row.id)
  if (isReal('staff')) return lessonReal.deleteAcademyUser(row.id)
  return respond(undefined, 200)
}
export function unlockAcademyUser(id: string): Promise<void> {
  if (isReal('staff')) return lessonReal.unlockAcademyUser(id)
  return respond(undefined, 200)
}
/** 사용자의 간편 로그인(카카오·네이버·구글) 연결 해제 */
export function unlinkAcademyUserSocial(id: string, provider: string): Promise<void> {
  if (isReal('staff')) return lessonReal.unlinkAcademyUserSocial(id, provider)
  return respond(undefined, 200)
}
export function setAcademyUserStatus(id: string, status: 'ACTIVE' | 'DISABLED'): Promise<void> {
  if (isReal('staff')) return lessonReal.setAcademyUserStatus(id, status)
  const m = db.members.find((x) => x.id === id)
  if (m) m.status = status
  return respond(undefined, 200)
}

/**
 * 직원 등록. 실제 API는 로그인 아이디와 임시 비밀번호로 계정을 바로 만들고 임시 비밀번호를 한 번만 돌려준다.
 * 예시 데이터는 초대 상태로만 추가한다.
 */
export function inviteMember(input: Pick<Member, 'name' | 'roleCode' | 'phone' | 'email' | 'subject'> & { loginId?: string; address: string; memo: string }): Promise<{ loginId: string; temporaryPassword: string } | void> {
  if (isReal('staff')) return lessonReal.createMember({ ...input, loginId: input.loginId ?? '' })
  const staff = db.members.filter((m) => m.status !== 'DISABLED').length
  if (staff >= STAFF_LIMIT) return Promise.reject(new Error(`현재 요금제의 직원 계정 한도 ${STAFF_LIMIT}명을 초과합니다.`))
  db.members.push({ ...input, id: nextId('m'), status: 'INVITED', joinedOn: today.format('YYYY-MM-DD') })
  return respond(undefined, 300)
}

/** 직원 정보 수정. phone·address·memo가 null이면 그대로 둔다 */
export function updateMember(id: string, input: { name: string; roleCode: Member['roleCode'] | null; phone: string | null; email: string; subject: string | null; address: string | null; memo: string | null }): Promise<void> {
  if (isReal('staff')) return lessonReal.updateMember(id, input)
  const m = db.members.find((x) => x.id === id)!
  Object.assign(m, { name: input.name, roleCode: m.roleCode === 'OWNER' || !input.roleCode ? m.roleCode : input.roleCode, email: input.email, subject: input.subject, ...(input.phone === null ? {} : { phone: input.phone }), ...(input.address === null ? {} : { address: input.address }), ...(input.memo === null ? {} : { memo: input.memo }) })
  return respond(undefined, 150)
}

/** 잘못 등록한 직원 삭제. 수업·출결 등 기록이 있으면 서버가 거부한다 */
export function deleteMember(id: string): Promise<void> {
  if (isReal('staff')) return lessonReal.deleteMember(id)
  if (db.classGroups.some((c) => c.teacherId === id)) return Promise.reject(new Error('담당 반 기록이 있어 삭제할 수 없습니다. 퇴사한 직원은 비활성화하세요.'))
  db.members.splice(db.members.findIndex((m) => m.id === id), 1)
  return respond(undefined, 150)
}

export function setMemberStatus(id: string, status: Member['status']): Promise<void> {
  if (isReal('staff')) return lessonReal.setMemberStatus(id, status === 'ACTIVE' ? 'ACTIVE' : 'DISABLED')
  db.members.find((m) => m.id === id)!.status = status
  return respond(undefined, 150)
}

/**
 * 권한 설정 화면의 묶음. 좌측 메뉴(router/menus.ts academyMenu)와 같은 순서·이름으로 보여 준다.
 * menuId가 있으면 메뉴의 이름·아이콘을 그대로 쓰고, screens는 그 권한이 여는 하위 메뉴(화면)다.
 * 한 권한이 두 메뉴를 함께 열면(예: 운영 통계 → AI 에이전트) 두 묶음에 모두 나오며 체크는 같이 바뀐다.
 */
export interface PermissionGroup {
  group: string
  menuId?: string
  items: { code: string; label: string; screens?: string; feature?: string }[]
}

export const PERMISSIONS: PermissionGroup[] = [
  { group: '대시보드', items: [{ code: 'DASHBOARD_READ', label: '대시보드 조회', screens: '대시보드·바로가기·알림' }] },
  {
    group: '학생 관리',
    menuId: 'M-AC-02',
    items: [
      { code: 'STUDENT_READ', label: '학생 조회' },
      { code: 'STUDENT_WRITE', label: '학생 등록·수정' },
      { code: 'STUDENT_PII_READ', label: '개인정보 원문 조회' },
      { code: 'STUDENT_EXPORT', label: '엑셀 다운로드' },
    ],
  },
  {
    group: '상담·입학',
    menuId: 'M-AC-03',
    items: [
      { code: 'CONSULT_READ', label: '상담 조회', screens: '상담·입학, 커뮤니케이션 > 요청/상담이력', feature: 'CONSULTATION' },
      { code: 'CONSULT_WRITE', label: '상담 등록·전환', feature: 'CONSULTATION' },
    ],
  },
  {
    group: '수업 관리',
    menuId: 'M-AC-04',
    items: [
      { code: 'CLASS_READ', label: '반·시간표 조회', screens: '반 관리·수업관리·시간표·학원 일정' },
      { code: 'CLASS_WRITE', label: '반·시간표 관리', screens: '반·시간표·학원 일정 등록·수정' },
      { code: 'LESSON_WRITE', label: '휴강·보강' },
    ],
  },
  {
    group: '출결 관리',
    menuId: 'M-AC-05',
    items: [
      { code: 'ATTENDANCE_READ', label: '출결 조회', screens: '출결현황(학생)·출결현황(주간)·등하원 현황' },
      { code: 'ATTENDANCE_WRITE', label: '출결 입력', screens: '출결 체크' },
    ],
  },
  {
    group: '학습 관리',
    menuId: 'M-AC-06',
    items: [
      { code: 'LEARNING_READ', label: '과제·성적 조회', screens: '학생별 학습 현황 외 학습 관리 전체 조회', feature: 'LEARNING' },
      { code: 'LEARNING_WRITE', label: '과제·성적 입력', screens: '오늘 수업 기록·과제·학습지·제출·채점·평가·성적·진도표 설정', feature: 'LEARNING' },
    ],
  },
  {
    group: '회계 관리',
    menuId: 'M-AC-07',
    items: [
      { code: 'BILLING_READ', label: '청구·수납·지출 조회', screens: '청구서·미납 관리·수납 내역·지출 관리·연간 합계표 조회' },
      { code: 'BILLING_WRITE', label: '청구서 발행·지출 입력', screens: '교육비 청구(월 일괄·개별)·교육비 관리·지출 입력·카드 내역 가져오기·고정자산·연도 마감' },
      { code: 'PAYMENT_WRITE', label: '수납 등록·취소' },
      { code: 'REFUND_APPROVE', label: '환불 확정' },
    ],
  },
  {
    group: '커뮤니케이션',
    menuId: 'M-AC-08',
    items: [
      { code: 'MESSAGE_SEND', label: '문자·알림톡 발송', screens: '문자·알림톡 발송' },
      { code: 'MESSAGE_READ', label: '발송 이력', screens: '발송 이력·공지사항 조회' },
      { code: 'NOTICE_WRITE', label: '공지 작성', screens: '공지사항' },
    ],
  },
  {
    group: '강사·직원',
    menuId: 'M-AC-09',
    items: [
      { code: 'STAFF_READ', label: '직원 조회', screens: '직원 목록 · 사용자' },
      { code: 'STAFF_WRITE', label: '직원 초대' },
      { code: 'ROLE_WRITE', label: '권한 설정', screens: '권한 설정' },
      { code: 'PAYROLL_READ', label: '근무·급여', feature: 'PAYROLL' },
    ],
  },
  {
    group: '통계·리포트',
    menuId: 'M-AC-10',
    items: [
      { code: 'REPORT_SALES', label: '매출 통계' },
      { code: 'REPORT_OPERATION', label: '운영 통계' },
    ],
  },
  {
    group: 'AI 에이전트',
    menuId: 'M-AC-12',
    items: [{ code: 'REPORT_OPERATION', label: 'AI 에이전트 사용', screens: '운영 통계 권한과 같이 바뀝니다 · 학원 AI 키 등록 시 메뉴 표시' }],
  },
  {
    group: '학원 설정',
    menuId: 'M-AC-11',
    items: [
      { code: 'SETTINGS_WRITE', label: '학원 설정', screens: '학원 정보·알림 설정·UI 관리·공통코드' },
      { code: 'SUBSCRIPTION_MANAGE', label: '구독·결제', screens: '구독·결제' },
      { code: 'BRANCH_WRITE', label: '지점 관리', feature: 'MULTI_BRANCH' },
      { code: 'DATA_EXPORT', label: '데이터 내보내기' },
    ],
  },
]

const ALL = [...new Set(PERMISSIONS.flatMap((g) => g.items.map((i) => i.code)))]
const roleMatrix: Record<RoleCode, Set<string>> = {
  OWNER: new Set(ALL),
  MANAGER: new Set(ALL.filter((c) => !['STAFF_WRITE', 'ROLE_WRITE', 'PAYROLL_READ', 'BRANCH_WRITE', 'SUBSCRIPTION_MANAGE', 'DATA_EXPORT'].includes(c))),
  STAFF: new Set(['DASHBOARD_READ', 'STUDENT_READ', 'STUDENT_WRITE', 'STUDENT_PII_READ', 'CONSULT_READ', 'CONSULT_WRITE', 'CLASS_READ', 'CLASS_WRITE', 'LESSON_WRITE', 'ATTENDANCE_READ', 'ATTENDANCE_WRITE', 'BILLING_READ', 'BILLING_WRITE', 'PAYMENT_WRITE', 'MESSAGE_READ', 'MESSAGE_SEND', 'NOTICE_WRITE', 'REPORT_OPERATION']),
  TEACHER: new Set(['DASHBOARD_READ', 'STUDENT_READ', 'CONSULT_READ', 'CONSULT_WRITE', 'CLASS_READ', 'LESSON_WRITE', 'ATTENDANCE_READ', 'ATTENDANCE_WRITE', 'LEARNING_READ', 'LEARNING_WRITE', 'MESSAGE_READ', 'MESSAGE_SEND']),
}
export const DATA_SCOPE: Record<RoleCode, string> = { OWNER: '전체', MANAGER: '전체', STAFF: '지점', TEACHER: '담당 반' }

export function getRoleMatrix(): Promise<Record<RoleCode, string[]>> {
  if (isReal('staff')) return lessonReal.getRoleMatrix().then((r) => r.permissions)
  return respond(Object.fromEntries(Object.entries(roleMatrix).map(([k, v]) => [k, [...v]])) as Record<RoleCode, string[]>)
}

export function setPermission(role: RoleCode, code: string, granted: boolean): Promise<void> {
  if (role === 'OWNER') return Promise.reject(new Error('원장 역할의 권한은 변경할 수 없습니다.'))
  if (isReal('staff')) return lessonReal.setPermission(role, code, granted)
  if (granted) roleMatrix[role].add(code)
  else roleMatrix[role].delete(code)
  return respond(undefined, 80)
}

// =====================================================================
// 통계 (FR-AC-090~092)
// =====================================================================
export function getReports(): Promise<settingsReal.Reports> {
  if (isReal('reports')) return settingsReal.getReports()
  const month = today.format('YYYY-MM')
  const monthInvoices = db.invoices.filter((i) => i.billingMonth === month && i.status !== 'CANCELED')
  const byGrade = ['초6', '중1', '중2', '중3', '고1'].map((g) => ({ grade: g, count: db.students.filter((s) => s.status === 'ENROLLED' && s.grade === g).length }))
  const reasons = new Map<string, number>()
  for (const s of db.students.filter((st) => st.status === 'WITHDRAWN')) reasons.set(s.statusReason ?? '기타', (reasons.get(s.statusReason ?? '기타') ?? 0) + 1)
  const teacherLoad = db.members
    .filter((m) => m.roleCode === 'TEACHER' && m.status === 'ACTIVE')
    .map((m) => ({ name: m.name, subject: m.subject ?? '', students: db.classGroups.filter((c) => c.teacherId === m.id).reduce((s, c) => s + rosterOf(c.id).length, 0), classes: db.classGroups.filter((c) => c.teacherId === m.id).length }))
  const methods = new Map<string, number>()
  for (const p of db.payments.filter((pp) => pp.paidAt.startsWith(month))) methods.set(p.method, (methods.get(p.method) ?? 0) + p.amount)
  const leadSources = new Map<string, { total: number; converted: number }>()
  for (const l of db.leads) {
    const row = leadSources.get(l.source) ?? { total: 0, converted: 0 }
    row.total++
    if (l.status === 'CONVERTED') row.converted++
    leadSources.set(l.source, row)
  }
  const classAttendance = db.classGroups.map((cg) => {
    const ids = new Set(db.lessons.filter((l) => l.classGroupId === cg.id && l.status === 'DONE').map((l) => l.id))
    const b = { PRESENT: 0, LATE: 0, ABSENT: 0, EXCUSED: 0, EARLY_LEAVE: 0, UNCHECKED: 0 }
    for (const a of db.attendance) if (ids.has(a.lessonId)) b[a.status]++
    return { name: cg.name, rate: attendanceRate(b), fill: (rosterOf(cg.id).length / cg.capacity) * 100, subject: subjectName(cg.subjectId) }
  })
  return respond({
    monthlySales: db.monthlySales,
    monthlyStudents: db.monthlyStudents,
    billed: monthInvoices.reduce((s, i) => s + i.total, 0),
    paid: monthInvoices.reduce((s, i) => s + i.paid, 0),
    discount: monthInvoices.reduce((s, i) => s + i.discount, 0),
    byGrade,
    withdrawReasons: [...reasons.entries()].map(([reason, count]) => ({ reason, count })).sort((a, b) => b.count - a.count),
    teacherLoad,
    paymentMethods: [...methods.entries()].map(([method, amount]) => ({ method, amount })).sort((a, b) => b.amount - a.amount),
    leadSources: [...leadSources.entries()].map(([source, v]) => ({ source, ...v })).sort((a, b) => b.total - a.total),
    classAttendance,
    multiClassStudents: db.students.filter((s) => s.status === 'ENROLLED' && classesOf(s.id).length >= 2).length,
  })
}

// =====================================================================
// 학원 설정·구독 (FR-AC-100~105)
// =====================================================================
export const NOTIFICATION_RULES = [
  { code: 'CHECK_IN', label: '등원 알림', desc: '학생이 등원 체크하면 보호자에게 알림톡 발송', enabled: true, option: '' },
  { code: 'CHECK_OUT', label: '하원 알림', desc: '학생이 하원 체크하면 보호자에게 알림톡 발송', enabled: true, option: '' },
  { code: 'ABSENT', label: '결석 알림', desc: '출결에서 결석 처리하면 즉시 보호자에게 발송', enabled: true, option: '' },
  { code: 'INVOICE_ISSUED', label: '청구서 발행 알림', desc: '청구서 발행 시 결제 링크 발송', enabled: true, option: '' },
  { code: 'INVOICE_OVERDUE', label: '미납 자동 독촉', desc: '납부기한이 지나면 자동으로 독촉 메시지 발송', enabled: true, option: '3' },
  { code: 'LESSON_REMINDER', label: '수업 전 리마인더', desc: '수업 시작 전 학생·보호자에게 알림', enabled: false, option: '60' },
  { code: 'LESSON_CANCELED', label: '휴강 알림', desc: '휴강 등록 시 대상 반 보호자에게 발송', enabled: true, option: '' },
]

export function getAcademyProfile(): Promise<settingsReal.AcademyProfile> {
  if (isReal('settings')) return settingsReal.getAcademyProfile()
  return respond({ ...academy })
}

export function getSubscription(): Promise<settingsReal.SubscriptionView> {
  if (isReal('settings')) return settingsReal.getSubscription()
  const plan = db.plans.find((p) => p.code === academy.planCode)!
  return respond({
    plan,
    plans: db.plans,
    status: 'ACTIVE' as const,
    billingCycle: 'MONTHLY' as const,
    price: plan.monthlyPrice,
    currentPeriodEnd: today.add(18, 'day').format('YYYY-MM-DD'),
    cardDisplay: '신한카드 ****4821',
    usage: {
      students: db.students.filter((s) => s.status === 'ENROLLED').length,
      studentLimit: plan.features.find((f) => f.code === 'STUDENT_LIMIT')!.limit,
      staff: db.members.filter((m) => m.status !== 'DISABLED').length,
      staffLimit: plan.features.find((f) => f.code === 'STAFF_LIMIT')!.limit,
      points: db.messagePoints,
    },
    history: Array.from({ length: 6 }, (_, i) => ({
      id: `sub-inv-${i}`,
      period: today.subtract(i, 'month').format('YYYY.MM'),
      amount: Math.round(plan.monthlyPrice * 1.1),
      status: 'PAID',
      paidAt: today.subtract(i, 'month').date(1).format('YYYY-MM-DD'),
    })),
  })
}

export function changePlan(code: 'BASIC' | 'STANDARD' | 'PREMIUM'): Promise<void> {
  if (isReal('settings')) return settingsReal.changePlan(code).then(() => undefined)
  const plan = db.plans.find((p) => p.code === code)!
  const limit = plan.features.find((f) => f.code === 'STUDENT_LIMIT')!.limit
  const enrolled = db.students.filter((s) => s.status === 'ENROLLED').length
  if (limit !== null && enrolled > limit) return Promise.reject(new Error(`재원생 ${enrolled}명이 ${plan.name} 한도(${limit}명)를 넘어 변경할 수 없습니다.`))
  academy.planCode = code
  return respond(undefined, 600)
}

// 정기결제 상태 (예시 모드: 결제사 연동 전 상태)
const mockBilling: settingsReal.SubscriptionBilling = { gateway: null, billingEnabled: false, status: 'ACTIVE', cardDisplay: null, cancelAtPeriodEnd: false, currentPeriodEnd: null, suspendAt: null, outstanding: null }

export function getSubscriptionBilling(): Promise<settingsReal.SubscriptionBilling> {
  if (isReal('settings')) return settingsReal.getSubscriptionBilling()
  return respond({ ...mockBilling })
}

export function registerPaymentMethod(billingKey: string): Promise<settingsReal.SubscriptionBilling> {
  if (isReal('settings')) return settingsReal.registerPaymentMethod(billingKey)
  return Promise.reject(new Error('결제사 연동 전이라 결제수단을 등록할 수 없습니다.'))
}

export function scheduleCancel(cancel: boolean): Promise<settingsReal.SubscriptionBilling> {
  if (isReal('settings')) return settingsReal.scheduleCancel(cancel)
  mockBilling.cancelAtPeriodEnd = cancel
  return respond({ ...mockBilling })
}

/**
 * 학부모·학생 포털 API (FR-PT-001~008). 로그인한 보호자의 자녀만 조회한다(SELF 범위).
 * 백엔드: PortalController(/portal/**), PortalInvitationController(초대·가입)
 */
import { get, isReal, post, respond } from './client'
import { academy, db, nextId, today } from './mock/db'
import { classesOf, className, memberName, roomName } from './lookup'
import { lessonView } from './academy'

/** 예시 보호자: 형제가 있으면 그 보호자를, 없으면 첫 재원생 보호자를 쓴다. */
function demoGuardianPhone() {
  const counts = new Map<string, number>()
  for (const s of db.students.filter((st) => st.status === 'ENROLLED')) for (const g of s.guardians) counts.set(g.phone, (counts.get(g.phone) ?? 0) + 1)
  const sibling = [...counts.entries()].find(([, c]) => c > 1)?.[0]
  return sibling ?? db.students.find((s) => s.status === 'ENROLLED')!.guardians[0]!.phone
}
const GUARDIAN_PHONE = demoGuardianPhone()

const REAL = isReal('portal')

export { getPortalPreview, setPortalPreview, type PortalPreview } from './portalPreview'
import { getPortalPreview } from './portalPreview'

/** 직원 미리보기면 서버에 학생을 알려 준다 */
const previewQuery = () => {
  const p = getPortalPreview()
  return p ? `?studentId=${p.studentId}` : ''
}

/** @deprecated 예시 데이터 전용. 화면은 getPortalProfile()을 쓴다 */
export function getGuardian() {
  const s = db.students.find((st) => st.guardians.some((g) => g.phone === GUARDIAN_PHONE))!
  const g = s.guardians.find((x) => x.phone === GUARDIAN_PHONE)!
  return { name: g.name, academy: academy.name }
}

/** 포털 머리글: 보호자 이름·학원 이름 */
export function getPortalProfile(): Promise<{ name: string; academy: string }> {
  if (REAL) return get<{ guardianName: string; academyName: string }>(`/portal/me${previewQuery()}`).then((r) => ({ name: r.guardianName, academy: r.academyName }))
  return respond(getGuardian(), 30)
}

export function listChildren(): Promise<{ id: string; name: string; grade: string; school: string; classes: string[] }[]> {
  if (REAL) return get(`/portal/children${previewQuery()}`)
  return respond(
    db.students
      .filter((s) => s.status === 'ENROLLED' && s.guardians.some((g) => g.phone === GUARDIAN_PHONE))
      .map((s) => ({ id: s.id, name: s.name, grade: s.grade, school: s.schoolName, classes: classesOf(s.id).map((c) => c.name) })),
  )
}

function lessonsOf(studentId: string) {
  const ids = new Set(classesOf(studentId).map((c) => c.id))
  return db.lessons.filter((l) => ids.has(l.classGroupId))
}

type PortalHome = Awaited<ReturnType<typeof mockHome>>
export function getPortalHome(studentId: string): Promise<PortalHome> {
  if (REAL) return get<PortalHome>(`/portal/children/${studentId}/home`)
  return mockHome(studentId)
}

function mockHome(studentId: string) {
  const todayIso = today.format('YYYY-MM-DD')
  const unpaid = db.invoices.filter((i) => i.studentId === studentId && (i.status === 'UNPAID' || i.status === 'PARTIAL'))
  const records = db.attendance.filter((a) => a.studentId === studentId)
  return respond({
    todayLessons: lessonsOf(studentId).filter((l) => l.date === todayIso).sort((a, b) => a.startTime.localeCompare(b.startTime)).map(lessonView),
    nextLesson: lessonsOf(studentId)
      .filter((l) => l.date > todayIso)
      .sort((a, b) => (a.date + a.startTime).localeCompare(b.date + b.startTime))
      .map(lessonView)[0] ?? null,
    unpaid: unpaid.map((i) => ({ id: i.id, title: i.title, amount: i.total - i.paid, dueDate: i.dueDate })),
    attendanceRate: records.length ? (records.filter((a) => a.status !== 'ABSENT' && a.status !== 'EXCUSED').length / records.length) * 100 : 100,
    notices: db.notices.slice(0, 3).map((n) => ({ id: n.id, title: n.title, publishedAt: n.publishedAt, pinned: n.pinned })),
    assignments: db.assignments.filter((a) => classesOf(studentId).some((c) => c.id === a.classGroupId) && a.dueAt >= new Date().toISOString()).map((a) => ({ id: a.id, title: a.title, dueAt: a.dueAt, className: className(a.classGroupId) })),
  })
}

export function getPortalTimetable(studentId: string): Promise<{ dayOfWeek: number; startTime: string; endTime: string; className: string; teacher: string; room: string }[]> {
  if (REAL) return get(`/portal/children/${studentId}/timetable`)
  return respond(
    classesOf(studentId).flatMap((c) => c.schedule.map((s) => ({ ...s, className: c.name, teacher: memberName(c.teacherId), room: roomName(s.classroomId) }))),
  )
}

export function getPortalAttendance(studentId: string): Promise<{ date: string; time: string; className: string; status: import('./types').AttendanceStatus }[]> {
  if (REAL) return get(`/portal/children/${studentId}/attendance`)
  return respond(
    db.attendance
      .filter((a) => a.studentId === studentId)
      .map((a) => {
        const l = db.lessons.find((x) => x.id === a.lessonId)!
        return { date: l.date, time: `${l.startTime}-${l.endTime}`, className: className(l.classGroupId), status: a.status }
      })
      .sort((a, b) => b.date.localeCompare(a.date)),
  )
}

export interface PortalInvoice {
  id: string
  title: string
  billingMonth: string | null
  discount: number
  total: number
  paid: number
  status: import('./types').InvoiceStatus
  dueDate: string
  items: { description: string; amount: number; discount: number }[]
}

export function getPortalInvoices(studentId: string): Promise<PortalInvoice[]> {
  if (REAL) return get(`/portal/children/${studentId}/invoices`)
  return respond(db.invoices.filter((i) => i.studentId === studentId).sort((a, b) => b.billingMonth.localeCompare(a.billingMonth)))
}

/** 온라인 결제가 가능한지 (PG 연동 전에는 실제 모드에서 결제 버튼 대신 안내를 보여 준다) */
export const ONLINE_PAYMENT = !REAL

/** 결제 링크 결제 (FR-AC-062). 실제로는 PG 결제창 → confirmPayment */
export function payInvoice(invoiceId: string, method: 'CARD' | 'EASY_PAY' | 'VIRTUAL_ACCOUNT'): Promise<void> {
  const inv = db.invoices.find((i) => i.id === invoiceId)!
  const amount = inv.total - inv.paid
  inv.paid = inv.total
  inv.status = 'PAID'
  db.payments.push({ id: nextId('pay'), invoiceId, studentId: inv.studentId, method, channel: 'ONLINE', amount, paidAt: new Date().toISOString(), status: 'PAID' })
  return respond(undefined, 1200)
}

export function getPortalNotices(): Promise<{ id: string; title: string; content: string; pinned: boolean; publishedAt: string; author: string | null }[]> {
  if (REAL) return get(`/portal/notices${previewQuery()}`)
  return respond(db.notices.map((n) => ({ ...n, author: memberName(n.authorId) })).sort((a, b) => Number(b.pinned) - Number(a.pinned) || b.publishedAt.localeCompare(a.publishedAt)))
}

// =====================================================================
// 포털 초대 (로그인 전, 문자로 받은 링크)
// =====================================================================
export interface PortalInvitation {
  academyName: string
  guardianName: string
  phoneMasked: string | null
  children: string[]
  expiresAt: string
}

export function getPortalInvitation(token: string): Promise<PortalInvitation> {
  if (REAL) return get<PortalInvitation>(`/public/portal-invitations/${encodeURIComponent(token)}`)
  const g = getGuardian()
  return respond({ academyName: g.academy, guardianName: g.name, phoneMasked: '010-****-1234', children: [], expiresAt: today.add(3, 'day').toISOString() })
}

/** 새 아이디로 가입하거나, 이미 있는 아이디면 비밀번호를 확인해 그 계정에 연결한다 */
export function acceptPortalInvitation(token: string, input: { phoneLast4: string; loginId: string; password: string }): Promise<{ loginId: string; existingAccount: boolean }> {
  if (REAL) return post(`/public/portal-invitations/${encodeURIComponent(token)}/accept`, input)
  return respond({ loginId: input.loginId, existingAccount: false }, 400)
}

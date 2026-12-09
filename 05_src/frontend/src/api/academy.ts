/**
 * 학원 백오피스 API: 대시보드, 학생, 상담, 수업, 출결, 학습.
 * OpenAPI operationId: getDashboard, listStudents, createStudent, getStudent, updateStudent, deleteStudent,
 * listStudentClassOptions, changeStudentStatus, listClassGroups, getClassGroup, enrollStudents, getTimetable, listLessons,
 * getLessonAttendance, saveLessonAttendance
 */
import { del, get, isReal, post, put, respond } from './client'
import { db, nextId, now, today } from './mock/db'
import { activeEnrollments, classGroup, classesOf, className, memberName, overdueDays, roomName, rosterOf, student, subjectName, unpaidOf } from './lookup'
import { endAllTuitions } from './billing'
import * as lessonReal from './lessonReal'
import * as learningReal from './learningReal'
import * as invoiceReal from './invoiceReal'
import type { AttendanceStatus, ClassGroup, ConsultNote, InvoiceStatus, Lead, LeadStatus, Lesson, Student, StudentStatus } from './types'
import { dayjs, maskPhone } from '@/utils/format'

const TODAY = () => today.format('YYYY-MM-DD')
const minutes = (hhmm: string) => Number(hhmm.slice(0, 2)) * 60 + Number(hhmm.slice(3, 5))

// =====================================================================
// 대시보드 (FR-AC-001)
// =====================================================================
export type LessonState = 'DONE' | 'ONGOING' | 'UPCOMING' | 'CANCELED'

export interface LessonView {
  id: string
  /** null = 개인 수업 회차 (반 없이 지정한 학생 수업시간을 같은 시각끼리 묶은 회차) */
  classGroupId: string | null
  className: string
  subject: string
  teacher: string
  room: string
  date: string
  startTime: string
  endTime: string
  enrolled: number
  checked: number
  state: LessonState
  conflict: boolean
  /** CLASS 반 회차 / LESSON 개인 본수업 / CLINIC 개인 클리닉 (없으면 CLASS) */
  kind?: 'CLASS' | 'LESSON' | 'CLINIC'
}

export function lessonView(lesson: Lesson): LessonView {
  const cg = classGroup(lesson.classGroupId)!
  const nowMin = now.hour() * 60 + now.minute()
  let state: LessonState = 'UPCOMING'
  if (lesson.status === 'CANCELED') state = 'CANCELED'
  else if (lesson.date < TODAY() || (lesson.date === TODAY() && minutes(lesson.endTime) <= nowMin)) state = 'DONE'
  else if (lesson.date === TODAY() && minutes(lesson.startTime) <= nowMin) state = 'ONGOING'
  const conflict = db.lessons.some(
    (other) =>
      other.id !== lesson.id &&
      other.date === lesson.date &&
      other.status !== 'CANCELED' &&
      (other.classroomId === lesson.classroomId || other.teacherId === lesson.teacherId) &&
      minutes(other.startTime) < minutes(lesson.endTime) &&
      minutes(lesson.startTime) < minutes(other.endTime),
  )
  return {
    id: lesson.id,
    classGroupId: cg.id,
    className: cg.name,
    subject: subjectName(cg.subjectId),
    teacher: memberName(lesson.teacherId),
    room: roomName(lesson.classroomId),
    date: lesson.date,
    startTime: lesson.startTime,
    endTime: lesson.endTime,
    enrolled: rosterOf(cg.id).length,
    checked: db.attendance.filter((a) => a.lessonId === lesson.id).length,
    state,
    conflict,
  }
}

export interface AttendanceBreakdown {
  PRESENT: number
  LATE: number
  ABSENT: number
  EXCUSED: number
  EARLY_LEAVE: number
  UNCHECKED: number
}

function breakdownFor(lessonIds: Set<string>, expected: number): AttendanceBreakdown {
  const result: AttendanceBreakdown = { PRESENT: 0, LATE: 0, ABSENT: 0, EXCUSED: 0, EARLY_LEAVE: 0, UNCHECKED: 0 }
  for (const a of db.attendance) if (lessonIds.has(a.lessonId)) result[a.status]++
  const checked = result.PRESENT + result.LATE + result.ABSENT + result.EXCUSED + result.EARLY_LEAVE
  result.UNCHECKED = Math.max(0, expected - checked)
  return result
}

export function attendanceRate(b: AttendanceBreakdown) {
  const checked = b.PRESENT + b.LATE + b.ABSENT + b.EXCUSED + b.EARLY_LEAVE
  return checked === 0 ? 0 : ((b.PRESENT + b.LATE + b.EARLY_LEAVE) / checked) * 100
}

export interface DashboardData {
  enrolled: number
  enrolledDelta: number
  enrolledTrend: number[]
  attendanceToday: AttendanceBreakdown
  attendanceRateToday: number
  attendanceRateTrend: number[]
  billedThisMonth: number
  paidThisMonth: number
  collectionRate: number
  collectionTrend: number[]
  unpaidAmount: number
  unpaidCount: number
  overdueLongCount: number
  monthlySales: typeof db.monthlySales
  monthlyStudents: typeof db.monthlyStudents
  todayLessons: LessonView[]
  upcomingConsults: (Lead & { assignee: string })[]
  topUnpaid: { studentId: string; name: string; grade: string; amount: number; days: number; reminded: boolean }[]
  classFill: { id: string; name: string; enrolled: number; capacity: number; rate: number; subject: string }[]
  subjectRevenue: { subject: string; amount: number }[]
  activities: typeof db.activities
  messagePoints: number
}

export function getDashboard(): Promise<DashboardData> {
  if (isReal('billing')) return invoiceReal.getDashboard()
  const enrolled = db.students.filter((s) => s.status === 'ENROLLED').length
  const lastStudents = db.monthlyStudents[db.monthlyStudents.length - 1]!
  const todays = db.lessons.filter((l) => l.date === TODAY()).sort((a, b) => a.startTime.localeCompare(b.startTime))
  const todayViews = todays.map(lessonView)
  const startedIds = new Set(todayViews.filter((l) => l.state === 'DONE' || l.state === 'ONGOING').map((l) => l.id))
  const expected = todayViews.filter((l) => startedIds.has(l.id)).reduce((s, l) => s + l.enrolled, 0)
  const attendanceToday = breakdownFor(startedIds, expected)

  // 최근 7 수업일 출석률
  const days = [...new Set(db.lessons.filter((l) => l.date < TODAY() && l.status === 'DONE').map((l) => l.date))].sort().slice(-7)
  const attendanceRateTrend = days.map((d) => {
    const ids = new Set(db.lessons.filter((l) => l.date === d).map((l) => l.id))
    return Number(attendanceRate(breakdownFor(ids, 0)).toFixed(1))
  })

  const month = today.format('YYYY-MM')
  const monthInvoices = db.invoices.filter((i) => i.billingMonth === month && i.status !== 'CANCELED')
  const billed = monthInvoices.reduce((s, i) => s + i.total, 0)
  const paid = monthInvoices.reduce((s, i) => s + i.paid, 0)
  const unpaidInvoices = db.invoices.filter((i) => i.status === 'UNPAID' || i.status === 'PARTIAL')

  const byStudent = new Map<string, { amount: number; days: number; reminded: boolean }>()
  for (const inv of unpaidInvoices) {
    const entry = byStudent.get(inv.studentId) ?? { amount: 0, days: 0, reminded: false }
    entry.amount += inv.total - inv.paid
    entry.days = Math.max(entry.days, overdueDays(inv.dueDate))
    entry.reminded ||= !!inv.lastRemindedAt
    byStudent.set(inv.studentId, entry)
  }
  const topUnpaid = [...byStudent.entries()]
    .map(([studentId, v]) => ({ studentId, name: student(studentId)!.name, grade: student(studentId)!.grade, ...v }))
    .sort((a, b) => b.days - a.days || b.amount - a.amount)
    .slice(0, 6)

  const subjectRevenue = db.subjects.map((sub) => ({
    subject: sub.name,
    amount: monthInvoices.flatMap((i) => i.items).filter((it) => it.classGroupId && classGroup(it.classGroupId)?.subjectId === sub.id).reduce((s, it) => s + it.amount - it.discount, 0),
  }))

  return respond({
    enrolled,
    enrolledDelta: lastStudents.joined - lastStudents.left,
    enrolledTrend: db.monthlyStudents.map((m) => m.enrolled),
    attendanceToday,
    attendanceRateToday: attendanceRate(attendanceToday),
    attendanceRateTrend,
    billedThisMonth: billed,
    paidThisMonth: paid,
    collectionRate: billed ? (paid / billed) * 100 : 0,
    collectionTrend: db.monthlySales.slice(-6).map((m) => Number(((m.paid / m.billed) * 100).toFixed(1))),
    unpaidAmount: unpaidInvoices.reduce((s, i) => s + i.total - i.paid, 0),
    unpaidCount: byStudent.size,
    overdueLongCount: [...byStudent.values()].filter((v) => v.days >= 30).length,
    monthlySales: db.monthlySales,
    monthlyStudents: db.monthlyStudents,
    todayLessons: todayViews,
    upcomingConsults: db.leads
      .filter((l) => l.status === 'SCHEDULED' && l.scheduledAt && dayjs(l.scheduledAt).isAfter(today))
      .sort((a, b) => a.scheduledAt!.localeCompare(b.scheduledAt!))
      .slice(0, 5)
      .map((l) => ({ ...l, assignee: memberName(l.assigneeId) })),
    topUnpaid,
    classFill: db.classGroups
      .map((cg) => {
        const count = rosterOf(cg.id).length
        return { id: cg.id, name: cg.name, enrolled: count, capacity: cg.capacity, rate: (count / cg.capacity) * 100, subject: subjectName(cg.subjectId) }
      })
      .sort((a, b) => b.rate - a.rate),
    subjectRevenue,
    activities: db.activities.slice(0, 8),
    messagePoints: db.messagePoints,
  })
}

// =====================================================================
// 학생 (FR-AC-010~016)
// =====================================================================
export interface StudentRow {
  id: string
  studentNo: string
  name: string
  grade: string
  schoolName: string
  status: StudentStatus
  guardianName: string
  guardianPhone: string
  classNames: string[]
  /** 이번 달 학생 수강료 합계 (개별 할인 반영) */
  monthlyTuition: number
  unpaid: number
  enrolledOn: string
  attendanceRate: number
}

export interface StudentFilter {
  status?: StudentStatus | null
  grade?: string | null
  classGroupId?: string | null
  q?: string
}

function studentAttendanceRate(studentId: string) {
  const records = db.attendance.filter((a) => a.studentId === studentId)
  if (!records.length) return 0
  return (records.filter((a) => a.status === 'PRESENT' || a.status === 'LATE' || a.status === 'EARLY_LEAVE').length / records.length) * 100
}

export function listStudents(filter: StudentFilter = {}): Promise<StudentRow[]> {
  if (isReal('students')) {
    // 실제 API: 이번 단계는 기본 정보만 제공 (수강 반·미납·출석률은 해당 API 연결 후 표시)
    type Real = { id: string; studentNo: string; name: string; grade: string | null; schoolName: string | null; status: StudentStatus; guardianName: string | null; guardianPhone: string | null; enrolledOn: string; classNames: string[]; monthlyTuition: number }
    const q = new URLSearchParams({ q: filter.q?.trim() ?? '' })
    return get<Real[]>(`/academy/students?${q}`).then((rows) =>
      rows
        .filter((r) => !filter.status || r.status === filter.status)
        .filter((r) => !filter.grade || r.grade === filter.grade)
        .map((r) => ({ id: r.id, studentNo: r.studentNo, name: r.name, grade: r.grade ?? '', schoolName: r.schoolName ?? '', status: r.status, guardianName: r.guardianName ?? '-', guardianPhone: r.guardianPhone ?? '', classNames: r.classNames, monthlyTuition: r.monthlyTuition, unpaid: 0, enrolledOn: r.enrolledOn, attendanceRate: 0 })),
    )
  }
  const q = filter.q?.trim()
  const rows = db.students
    .filter((s) => !filter.status || s.status === filter.status)
    .filter((s) => !filter.grade || s.grade === filter.grade)
    .filter((s) => !filter.classGroupId || activeEnrollments(filter.classGroupId).some((e) => e.studentId === s.id))
    .filter((s) => !q || s.name.includes(q) || s.studentNo.includes(q) || s.schoolName.includes(q) || s.guardians.some((g) => g.phone.replace(/\D/g, '').endsWith(q)))
    .map((s) => {
      const primary = s.guardians.find((g) => g.isPrimary) ?? s.guardians[0]!
      return {
        id: s.id,
        studentNo: s.studentNo,
        name: s.name,
        grade: s.grade,
        schoolName: s.schoolName,
        status: s.status,
        guardianName: primary.name,
        guardianPhone: primary.phone,
        classNames: classesOf(s.id).map((c) => c.name),
        monthlyTuition: monthlyTuitionOf(s.id),
        unpaid: unpaidOf(s.id),
        enrolledOn: s.enrolledOn,
        attendanceRate: studentAttendanceRate(s.id),
      }
    })
    .sort((a, b) => Number(b.studentNo) - Number(a.studentNo))
  return respond(rows, 180)
}

export interface StudentDetail {
  student: Student
  /** tuition = 반 기본 수강료, studentTuition = 이 학생에게 매기는 이번 달 수강료(개별 할인 반영, 없으면 null) */
  classes: { id: string; name: string; teacher: string; tuition: number; studentTuition: number | null; schedule?: string | null }[]
  attendance: { date: string; className: string; status: AttendanceStatus }[]
  attendanceRate: number
  invoices: { id: string; invoiceNo: string; billingMonth: string; title: string; total: number; paid: number; status: InvoiceStatus; dueDate: string }[]
  consultNotes: { id: string; counselor: string; channel: 'VISIT' | 'PHONE' | 'MESSAGE' | 'ONLINE'; at: string; content: string }[]
  exams: { name: string; className: string; date: string; score: number | null; average: number }[]
  siblings: { id: string; name: string; grade: string }[]
}

/** 실제 API 응답 (StudentDetailController) → 화면 모델 */
type RealDetail = Omit<StudentDetail, 'student'> & {
  student: Omit<Student, 'birthDate' | 'guardians' | 'gender' | 'grade' | 'schoolName' | 'memo'> & {
    gender: 'M' | 'F' | null
    grade: string | null
    schoolName: string | null
    memo: string | null
    guardians: (Student['guardians'][number] & { phone: string | null })[]
  }
}

export function getStudent(id: string): Promise<StudentDetail> {
  if (isReal('students')) {
    return get<RealDetail>(`/academy/students/${id}/detail`).then((d) => ({
      ...d,
      student: {
        ...d.student,
        birthDate: '',
        gender: d.student.gender ?? 'M',
        grade: d.student.grade ?? '',
        schoolName: d.student.schoolName ?? '',
        memo: d.student.memo ?? '',
        guardians: d.student.guardians.map((g) => ({ ...g, phone: g.phone ?? '' })),
      },
    }))
  }
  const s = student(id)
  if (!s) return Promise.reject(new Error('학생을 찾을 수 없습니다.'))
  const guardianPhones = new Set(s.guardians.map((g) => g.phone))
  return respond({
    student: s,
    classes: classesOf(id).map((c) => {
      const month = today.format('YYYY-MM')
      const t = db.studentTuitions.find((x) => x.studentId === id && x.classGroupId === c.id && x.startMonth <= month && (!x.endMonth || x.endMonth >= month))
      return { id: c.id, name: c.name, tuition: c.tuition, schedule: scheduleText(c), teacher: memberName(c.teacherId), studentTuition: t ? t.amount - t.discount : null }
    }),
    attendance: db.attendance
      .filter((a) => a.studentId === id)
      .map((a) => {
        const lesson = db.lessons.find((l) => l.id === a.lessonId)!
        return { date: lesson.date, className: className(lesson.classGroupId), status: a.status }
      })
      .sort((a, b) => b.date.localeCompare(a.date)),
    attendanceRate: studentAttendanceRate(id),
    invoices: db.invoices
      .filter((i) => i.studentId === id)
      .sort((a, b) => b.billingMonth.localeCompare(a.billingMonth))
      .map((i) => ({ id: i.id, invoiceNo: i.invoiceNo, billingMonth: i.billingMonth, title: i.title, total: i.total, paid: i.paid, status: i.status, dueDate: i.dueDate })),
    consultNotes: db.consultNotes
      .filter((n) => n.studentId === id)
      .map((n) => ({ id: n.id, channel: n.channel, at: n.at, content: n.content, counselor: memberName(n.counselorId) }))
      .sort((a, b) => b.at.localeCompare(a.at)),
    exams: db.exams
      .filter((e) => e.scores.some((sc) => sc.studentId === id))
      .map((e) => {
        const valid = e.scores.filter((sc) => sc.score !== null).map((sc) => sc.score!)
        return {
          name: e.name,
          className: className(e.classGroupId),
          date: e.date,
          score: e.scores.find((sc) => sc.studentId === id)!.score,
          average: valid.reduce((a, b) => a + b, 0) / Math.max(1, valid.length),
        }
      }),
    siblings: db.students.filter((o) => o.id !== id && o.guardians.some((g) => guardianPhones.has(g.phone))).map((o) => ({ id: o.id, name: o.name, grade: o.grade })),
  })
}

export interface StudentInput {
  name: string
  gender: 'M' | 'F'
  birthDate: string
  schoolName: string
  grade: string
  phone: string
  email: string
  /** 주소 (한 줄) */
  address?: string
  memo: string
  guardianName: string
  guardianPhone: string
  guardianRelation: 'MOTHER' | 'FATHER' | 'GRANDPARENT' | 'OTHER'
  /** 등록과 함께 넣는 수강료. 반을 고른 항목은 그 반에 배정된다 */
  tuitions: TuitionDraft[]
  /** 상담 문의에서 등록할 때: 문의를 '등록 전환'하고 학생과 연결한다. 보호자 연락처를 비우면 문의 번호를 쓴다 */
  leadId?: string
  /** 학생 번호(등하원 키패드 번호). 비우면 자동. 등록한 뒤에는 바꿀 수 없다 */
  studentNo?: string
  /** 등록일자 YYYY-MM-DD (비우면 오늘) */
  enrolledOn?: string
  /** 등록상태 (기본 재원). 재원이 아니면 수강 반·수강료 없이 등록 */
  status?: StudentStatus
}

/** 학생 번호 중복 확인. next = 비워 두면 매길 번호 */
export function checkStudentNo(no: string): Promise<{ studentNo: string; available: boolean; next: string }> {
  if (isReal('students')) return get(`/academy/students/student-no-check?no=${encodeURIComponent(no)}`)
  const taken = db.students.some((s) => Number(s.studentNo) === Number(no))
  return respond({ studentNo: no, available: /^[0-9]{1,9}$/.test(no) && !taken, next: String(Math.max(1000, ...db.students.map((s) => Number(s.studentNo) || 0)) + 1) })
}

/** 상담 문의에서 학생 등록 창을 열 때 미리 채울 값 */
export interface StudentPrefill {
  leadId: string
  name: string
  grade: string
  schoolName: string
  guardianName: string
  /** 마스킹된 문의 번호 (보호자 연락처를 비우면 이 번호로 등록) */
  phoneMasked: string
  memo: string
}

/** 학생 등록 시 함께 등록하는 수강료 한 줄 (FR-AC-060) */
export interface TuitionDraft {
  /** null = 반과 무관한 항목 (특강·교재비 등) */
  classGroupId: string | null
  name: string
  /** null이면 반 기본 수강료 */
  amount: number | null
  discount: number
  discountReason: string | null
}

const thisMonth = () => today.format('YYYY-MM')
function monthlyTuitionOf(studentId: string) {
  const m = thisMonth()
  return db.studentTuitions
    .filter((t) => t.studentId === studentId && t.startMonth <= m && (!t.endMonth || t.endMonth >= m))
    .reduce((sum, t) => sum + t.amount - t.discount, 0)
}

/** 학생 등록 화면의 반 선택지 (기본 수강료·정원 포함) */
export interface ClassOption {
  id: string
  name: string
  courseName: string
  tuition: number
  capacity: number | null
  enrolled: number
  /** 예시 데이터에만 있음 (실제 반에는 학년 칸이 없다) */
  grade?: string
}

export function listStudentClassOptions(): Promise<ClassOption[]> {
  if (isReal('students')) return get<ClassOption[]>('/academy/students/class-options')
  return respond(
    db.classGroups.map((c) => ({
      id: c.id,
      name: c.name,
      courseName: db.courses.find((x) => x.id === c.courseId)?.name ?? '',
      tuition: c.tuition,
      capacity: c.capacity,
      enrolled: activeEnrollments(c.id).length,
      grade: c.grade,
    })),
    80,
  )
}

// =====================================================================
// 반 배정·해제 (FR-AC-032) — 학생 수정 화면, 반 화면의 수강생 추가
// =====================================================================
export interface StudentEnrollment {
  id: string
  classGroupId: string
  name: string
  startDate: string
  schedule: string | null
  /** 반 기본 수강료 */
  defaultAmount: number
  /** 이 학생의 이 반 월 수강료 (최종, 개별 할인 전). 수강료 항목이 없으면 null */
  tuitionAmount: number | null
  discount: number
}
/** 배정할 때 수강료: 반 기본 수강료로 추가 / 반 없이 등록한 수강료 항목에 연결 / 두지 않음 */
export type EnrollTuitionMode = 'NEW' | 'LINK' | 'NONE'

export function listStudentEnrollments(studentId: string): Promise<StudentEnrollment[]> {
  if (isReal('students')) return get<StudentEnrollment[]>(`/academy/students/${studentId}/enrollments`)
  return respond(
    db.enrollments
      .filter((e) => e.studentId === studentId && !e.endDate)
      .map((e) => {
        const t = mockClassTuitionRow(studentId, e.classGroupId)
        return { id: e.id, classGroupId: e.classGroupId, name: className(e.classGroupId), startDate: e.startDate, schedule: null, defaultAmount: classGroup(e.classGroupId)?.tuition ?? 0, tuitionAmount: t?.amount ?? null, discount: t?.discount ?? 0 }
      }),
    80,
  )
}

function mockEnroll(studentId: string, classGroupId: string): string | Error {
  const cg = classGroup(classGroupId)
  if (!cg) return new Error('반을 찾을 수 없습니다.')
  if (activeEnrollments(cg.id).some((e) => e.studentId === studentId)) return new Error(`이미 ${cg.name}에 배정되어 있습니다.`)
  if (activeEnrollments(cg.id).length >= cg.capacity) return new Error(`${cg.name} 정원(${cg.capacity}명)이 찼습니다.`)
  const id = nextId('en')
  db.enrollments.push({ id, studentId, classGroupId: cg.id, startDate: TODAY(), endDate: null })
  return id
}
function mockClassTuitionRow(studentId: string, classGroupId: string) {
  return db.studentTuitions.filter((t) => t.studentId === studentId && t.classGroupId === classGroupId && (!t.endMonth || t.endMonth >= thisMonth())).sort((a, b) => b.startMonth.localeCompare(a.startMonth))[0]
}
function mockSetAmount(studentId: string, classGroupId: string, amount: number | null) {
  const cg = classGroup(classGroupId)!
  const value = amount ?? cg.tuition
  const t = mockClassTuitionRow(studentId, classGroupId)
  if (t) Object.assign(t, { amount: value, discount: Math.min(t.discount, value) })
  else db.studentTuitions.push({ id: nextId('tu'), studentId, classGroupId, name: `${cg.name} 수강료`, amount: value, discount: 0, discountReason: null, startMonth: thisMonth(), endMonth: null, memo: null })
}
function mockClassTuition(studentId: string, classGroupId: string) {
  const cg = classGroup(classGroupId)!
  if (db.studentTuitions.some((t) => t.studentId === studentId && t.classGroupId === cg.id && (!t.endMonth || t.endMonth >= thisMonth()))) return
  db.studentTuitions.push({ id: nextId('tu'), studentId, classGroupId: cg.id, name: `${cg.name} 수강료`, amount: cg.tuition, discount: 0, discountReason: null, startMonth: thisMonth(), endMonth: null, memo: null })
}

export function enrollStudent(studentId: string, input: { classGroupId: string; tuition: EnrollTuitionMode; tuitionId?: string | null; amount?: number | null }): Promise<void> {
  if (isReal('students')) return post<string>(`/academy/students/${studentId}/enrollments`, input).then(() => undefined)
  const r = mockEnroll(studentId, input.classGroupId)
  if (r instanceof Error) return Promise.reject(r)
  if (input.tuition === 'NEW') {
    mockClassTuition(studentId, input.classGroupId)
    if (input.amount != null) mockSetAmount(studentId, input.classGroupId, input.amount)
  }
  if (input.tuition === 'LINK') {
    const t = db.studentTuitions.find((x) => x.id === input.tuitionId && x.studentId === studentId && !x.classGroupId)
    if (t) t.classGroupId = input.classGroupId
  }
  return respond(undefined, 150)
}

/** 학생의 이 반 월 수강료(최종 금액). null이면 반 기본 수강료로 되돌린다 */
export function setEnrollmentTuition(studentId: string, enrollmentId: string, amount: number | null): Promise<void> {
  if (isReal('students')) return put<void>(`/academy/students/${studentId}/enrollments/${enrollmentId}/tuition`, { amount })
  const e = db.enrollments.find((x) => x.id === enrollmentId && x.studentId === studentId && !x.endDate)
  if (!e) return Promise.reject(new Error('수강 중인 반 배정을 찾을 수 없습니다.'))
  mockSetAmount(studentId, e.classGroupId, amount)
  return respond(undefined, 120)
}

export function endEnrollment(studentId: string, enrollmentId: string, endTuition: boolean): Promise<void> {
  if (isReal('students')) return post<void>(`/academy/students/${studentId}/enrollments/${enrollmentId}/end`, { endTuition })
  const e = db.enrollments.find((x) => x.id === enrollmentId && x.studentId === studentId && !x.endDate)
  if (!e) return Promise.reject(new Error('수강 중인 반 배정을 찾을 수 없습니다.'))
  e.endDate = TODAY()
  if (endTuition) {
    for (const t of db.studentTuitions) {
      if (t.studentId === studentId && t.classGroupId === e.classGroupId && (!t.endMonth || t.endMonth > thisMonth())) t.endMonth = t.startMonth > thisMonth() ? t.startMonth : thisMonth()
    }
  }
  return respond(undefined, 150)
}

/** 반에 수강생 여러 명을 배정한다. 이미 수강 중이거나 재원생이 아닌 학생은 건너뛴다 */
export function addClassStudents(classGroupId: string, studentIds: string[], withTuition = true, amounts: Record<string, number> = {}): Promise<{ enrolled: number; skipped: string[] }> {
  if (isReal('students')) return post<{ enrolled: number; skipped: string[] }>(`/academy/class-groups/${classGroupId}/students`, { studentIds, withTuition, amounts })
  let enrolled = 0
  const skipped: string[] = []
  for (const id of studentIds) {
    const s = student(id)
    if (!s || s.status !== 'ENROLLED') {
      skipped.push(`${s?.name ?? id} (재원생 아님)`)
      continue
    }
    const r = mockEnroll(id, classGroupId)
    if (r instanceof Error) {
      if (r.message.includes('정원')) return Promise.reject(r)
      skipped.push(`${s.name} (이미 수강 중)`)
      continue
    }
    if (withTuition) {
      mockClassTuition(id, classGroupId)
      if (amounts[id] != null) mockSetAmount(id, classGroupId, amounts[id]!)
    }
    enrolled++
  }
  return respond({ enrolled, skipped }, 200)
}

export const STUDENT_LIMIT = 200

export function createStudent(input: StudentInput): Promise<Student> {
  if (isReal('students')) {
    return post<{ id: string; studentNo: string; name: string }>('/academy/students', {
      name: input.name,
      schoolName: input.schoolName,
      grade: input.grade,
      gender: input.gender,
      phone: input.phone,
      email: input.email,
      address: input.address?.trim() || null,
      memo: input.memo,
      guardian: input.guardianName ? { name: input.guardianName, phone: input.guardianPhone, relation: input.guardianRelation } : null,
      leadId: input.leadId ?? null,
      studentNo: input.studentNo?.trim() || null,
      enrolledOn: input.enrolledOn || null,
      status: input.status ?? 'ENROLLED',
      tuitions: input.tuitions.map((t) => ({
        classGroupId: t.classGroupId,
        name: t.name.trim() || null,
        amount: t.amount,
        discount: t.discount,
        discountReason: t.discount ? t.discountReason : null,
      })),
    }) as unknown as Promise<Student>
  }
  const error = validateDrafts(input.tuitions)
  if (error) return Promise.reject(new Error(error))
  const enrolledCount = db.students.filter((s) => s.status === 'ENROLLED').length
  if (enrolledCount >= STUDENT_LIMIT) {
    return Promise.reject(new Error(`현재 요금제(Standard)의 재원생 한도 ${STUDENT_LIMIT}명을 초과합니다.`))
  }
  const maxNo = Math.max(...db.students.map((s) => Number(s.studentNo)))
  const created: Student = {
    id: nextId('st'),
    studentNo: String(maxNo + 1),
    name: input.name,
    birthDate: input.birthDate,
    gender: input.gender,
    schoolName: input.schoolName,
    grade: input.grade,
    phone: input.phone || null,
    email: input.email || null,
    address: input.address || null,
    status: input.status ?? 'ENROLLED',
    enrolledOn: TODAY(),
    withdrawnOn: null,
    statusReason: null,
    memo: input.memo,
    guardians: [{ id: nextId('g'), name: input.guardianName, phone: input.guardianPhone || (db.leads.find((l) => l.id === input.leadId)?.phone ?? ''), relation: input.guardianRelation, isPrimary: true, portalLinked: false, receiveMarketing: false }],
  }
  db.students.push(created)
  for (const t of input.tuitions) {
    const cg = t.classGroupId ? classGroup(t.classGroupId)! : null
    if (cg) db.enrollments.push({ id: nextId('en'), studentId: created.id, classGroupId: cg.id, startDate: TODAY(), endDate: null })
    db.studentTuitions.push({
      id: nextId('tu'),
      studentId: created.id,
      classGroupId: cg?.id ?? null,
      name: t.name.trim() || `${cg!.name} 수강료`,
      amount: t.amount ?? cg!.tuition,
      discount: t.discount,
      discountReason: t.discount ? t.discountReason : null,
      startMonth: thisMonth(),
      endMonth: null,
      memo: null,
    })
  }
  if (input.leadId) {
    const lead = db.leads.find((l) => l.id === input.leadId)
    if (lead) Object.assign(lead, { status: 'CONVERTED', convertedStudentId: created.id })
  }
  db.activities.unshift({ id: nextId('act'), kind: 'STUDENT', text: `신규 학생 ${created.name}(${created.grade}) 등록`, at: new Date().toISOString() })
  return respond(created, 300)
}

/** 엑셀 일괄 등록 한 행. rowNo는 엑셀 행 번호(오류 안내용) */
export interface StudentImportRow {
  rowNo: number
  name: string
  grade: string
  schoolName: string
  gender: '' | 'M' | 'F'
  phone: string
  email: string
  guardianName: string
  guardianPhone: string
  guardianRelation: '' | 'MOTHER' | 'FATHER' | 'GRANDPARENT' | 'OTHER'
  memo: string
}

/** 엑셀 일괄 등록. 한 행이라도 잘못되면 서버는 아무것도 등록하지 않는다 */
export async function importStudents(rows: StudentImportRow[]): Promise<{ created: number }> {
  if (isReal('students')) return post<{ created: number }>('/academy/students/import', { rows })
  for (const r of rows) {
    await createStudent({
      name: r.name,
      gender: r.gender || 'M',
      birthDate: '',
      schoolName: r.schoolName,
      grade: r.grade,
      phone: r.phone,
      email: r.email,
      memo: r.memo,
      guardianName: r.guardianName,
      guardianPhone: r.guardianPhone,
      guardianRelation: r.guardianRelation || 'MOTHER',
      tuitions: [],
    })
  }
  return { created: rows.length }
}

/** 서버와 같은 규칙으로 등록 전 수강료를 검사한다 (예시 데이터용) */
function validateDrafts(drafts: TuitionDraft[]): string | null {
  const ids = drafts.map((t) => t.classGroupId).filter(Boolean)
  if (new Set(ids).size !== ids.length) return '같은 반을 두 번 선택했습니다.'
  for (const t of drafts) {
    if (!t.classGroupId && !t.name.trim()) return '항목명을 입력하세요.'
    if (!t.classGroupId && t.amount === null) return '수강료를 입력하세요.'
    const amount = t.amount ?? classGroup(t.classGroupId!)!.tuition
    if (t.discount < 0 || t.discount > amount) return '개별 할인은 수강료보다 클 수 없습니다.'
    if (t.discount > 0 && !t.discountReason?.trim()) return '개별 할인 사유를 입력하세요.'
    if (t.classGroupId) {
      const cg = classGroup(t.classGroupId)!
      if (activeEnrollments(cg.id).length >= cg.capacity) return `${cg.name} 정원(${cg.capacity}명)이 찼습니다.`
    }
  }
  return null
}

// =====================================================================
// 학생 수정·삭제 (FR-AC-010~012)
// =====================================================================
export interface StudentEdit {
  id: string
  studentNo: string
  name: string
  gender: 'M' | 'F' | null
  grade: string | null
  schoolName: string | null
  /** 마스킹된 연락처 */
  phone: string | null
  email: string | null
  address: string | null
  hasPhoto: boolean
  status: StudentStatus
  enrolledOn: string
  memo: string | null
  guardian: { name: string; phone: string; relation: StudentInput['guardianRelation'] } | null
  classNames: string[]
  monthlyTuition: number
}

const mask = (phone: string | null | undefined) => (phone ? maskPhone(phone) : null)

export function getStudentEdit(id: string): Promise<StudentEdit> {
  if (isReal('students')) return get<StudentEdit>(`/academy/students/${id}`)
  const s = student(id)
  if (!s) return Promise.reject(new Error('학생을 찾을 수 없습니다.'))
  const g = s.guardians.find((x) => x.isPrimary) ?? s.guardians[0]
  return respond({
    id: s.id,
    studentNo: s.studentNo,
    name: s.name,
    gender: s.gender,
    grade: s.grade,
    schoolName: s.schoolName,
    phone: mask(s.phone),
    email: s.email ?? null,
    address: s.address ?? null,
    hasPhoto: mockPhotos.has(s.id),
    status: s.status,
    enrolledOn: s.enrolledOn,
    memo: s.memo,
    guardian: g ? { name: g.name, phone: mask(g.phone)!, relation: g.relation } : null,
    classNames: classesOf(s.id).map((c) => c.name),
    monthlyTuition: monthlyTuitionOf(s.id),
  })
}

/** 연락처: undefined = 그대로, '' = 지움(학생만), 값 = 변경 */
export interface StudentUpdate {
  name: string
  gender: 'M' | 'F' | null
  grade: string
  schoolName: string
  memo: string
  phone?: string
  /** undefined = 그대로, '' = 지움 */
  email?: string
  /** undefined = 그대로, '' = 지움 */
  address?: string
  /** 등록일자 YYYY-MM-DD (undefined = 그대로) */
  enrolledOn?: string
  guardian: { name: string; relation: StudentInput['guardianRelation']; phone?: string }
}

export function updateStudent(id: string, input: StudentUpdate): Promise<void> {
  if (isReal('students')) {
    return put(`/academy/students/${id}`, { ...input, gender: input.gender ?? '', guardian: { ...input.guardian, phone: input.guardian.phone ?? '' } }).then(() => undefined)
  }
  const s = student(id)!
  Object.assign(s, { name: input.name.trim(), gender: input.gender ?? s.gender, grade: input.grade, schoolName: input.schoolName, memo: input.memo })
  if (input.phone !== undefined) s.phone = input.phone || null
  if (input.email !== undefined) s.email = input.email || null
  if (input.address !== undefined) s.address = input.address || null
  if (input.enrolledOn) s.enrolledOn = input.enrolledOn
  const g = s.guardians.find((x) => x.isPrimary) ?? s.guardians[0]
  if (g) Object.assign(g, { name: input.guardian.name.trim(), relation: input.guardian.relation, phone: input.guardian.phone || g.phone })
  return respond(undefined, 200)
}

// ---------------------------------------------------------------------
// 학생 사진: 2:3으로 잘라 가로 최대 500px JPEG data URL (StudentPhotoController)
// ---------------------------------------------------------------------
const mockPhotos = new Map<string, string>()

export function getStudentPhoto(id: string): Promise<string | null> {
  if (isReal('students')) return get<{ dataUrl: string | null }>(`/academy/students/${id}/photo`).then((r) => r.dataUrl)
  return respond(mockPhotos.get(id) ?? null)
}

export function saveStudentPhoto(id: string, dataUrl: string): Promise<string> {
  if (isReal('students')) return put<{ dataUrl: string }>(`/academy/students/${id}/photo`, { dataUrl }).then((r) => r.dataUrl)
  mockPhotos.set(id, dataUrl)
  return respond(dataUrl, 200)
}

export function deleteStudentPhoto(id: string): Promise<void> {
  if (isReal('students')) return del(`/academy/students/${id}/photo`)
  mockPhotos.delete(id)
  return respond(undefined, 150)
}

/** 학생 삭제. 퇴원 처리된 학생만 가능하며 상담·출결 등 학생의 기록과 개인정보를 지운다. 수납 기록(결제가 있는 청구서)은 남긴다. */
export function deleteStudent(id: string): Promise<void> {
  if (isReal('students')) return del(`/academy/students/${id}`)
  if (db.students.find((x) => x.id === id)?.status !== 'WITHDRAWN') {
    return Promise.reject(new Error('퇴원 처리된 학생만 삭제할 수 있습니다. 먼저 퇴원 처리하세요.'))
  }
  db.students.splice(db.students.findIndex((x) => x.id === id), 1)
  for (let i = db.invoices.length - 1; i >= 0; i--) {
    const inv = db.invoices[i]!
    if (inv.studentId !== id) continue
    if (inv.paid > 0) inv.studentId = ''
    else db.invoices.splice(i, 1)
  }
  for (const list of [db.enrollments, db.studentTuitions, db.attendance, db.consultNotes] as { studentId?: string }[][]) {
    for (let i = list.length - 1; i >= 0; i--) if (list[i]!.studentId === id) list.splice(i, 1)
  }
  return respond(undefined, 200)
}

/** 보호자 학부모 포털 초대: 72시간 유효한 가입 링크·코드를 만든다 (발송은 sendPortalInvite) */
export interface PortalInviteResult {
  link: string
  token: string
  /** 보호자가 '학부모 가입'에서 직접 입력하는 초대 코드 (예: K7QM-3XPA) */
  code: string
  expiresAt: string
  /** 문자를 받을 보호자 휴대폰 (가림) */
  phoneMasked: string
}

export function inviteGuardianToPortal(studentId: string, guardianId: string): Promise<PortalInviteResult> {
  if (isReal('students')) return post<PortalInviteResult>(`/academy/students/${studentId}/guardians/${guardianId}/portal-invite`, {})
  const phone = student(studentId)?.guardians.find((g) => g.id === guardianId)?.phone ?? ''
  const token = `demo-${guardianId}`
  return respond({ code: 'DEMO-2345', token, link: `${location.origin}${location.pathname}#/portal/join?token=${token}`, expiresAt: dayjs().add(72, 'hour').toISOString(), phoneMasked: maskPhone(phone) }, 300)
}

export type PortalInviteChannel = 'SMS' | 'EMAIL'

/** 만든 포털 초대를 문자(1P) 또는 메일로 보낸다. 같은 초대를 여러 번 보낼 수 있다 */
export function sendPortalInvite(
  studentId: string,
  guardianId: string,
  invite: Pick<PortalInviteResult, 'token' | 'code'>,
  channel: PortalInviteChannel,
  email?: string,
): Promise<{ sent: boolean; skipReason: string | null }> {
  if (isReal('students')) {
    return post(`/academy/students/${studentId}/guardians/${guardianId}/portal-invite/send`, { channel, token: invite.token, code: invite.code, email: email || null })
  }
  return respond({ sent: true, skipReason: null }, 300)
}

/** 보호자 학부모 포털 계정 (학생 상세). resettable=false면 reason에 사유 */
export interface GuardianPortalAccount {
  linked: boolean
  loginId: string | null
  email: string | null
  name: string | null
  joinedAt: string | null
  lastLoginAt: string | null
  locked: boolean
  resettable: boolean
  reason: string | null
}

export function getGuardianPortalAccount(studentId: string, guardianId: string): Promise<GuardianPortalAccount> {
  if (isReal('students')) return get(`/academy/students/${studentId}/guardians/${guardianId}/portal-account`)
  const g = student(studentId)?.guardians.find((x) => x.id === guardianId)
  return respond({ linked: true, loginId: `parent${(g?.phone ?? '0000').slice(-4)}`, email: null, name: g?.name ?? '', joinedAt: dayjs().subtract(3, 'day').toISOString(), lastLoginAt: dayjs().subtract(2, 'hour').toISOString(), locked: false, resettable: true, reason: null })
}

/** 보호자 포털 비밀번호 변경. newPassword를 비우면 임시 비밀번호를 만들어 한 번 돌려준다 */
export function resetGuardianPassword(studentId: string, guardianId: string, newPassword?: string): Promise<{ loginId: string; temporaryPassword: string | null }> {
  if (isReal('students')) return post(`/academy/students/${studentId}/guardians/${guardianId}/portal-account/password`, { newPassword: newPassword || null })
  return respond({ loginId: 'parent', temporaryPassword: newPassword ? null : 'TempPass' + String(Math.floor(Math.random() * 90) + 10) }, 200)
}

/** 연락처 원문 조회 (STUDENT_PII_READ, 감사 로그) */
export function getStudentPii(id: string): Promise<{ phone: string | null; guardians: { id: string; phone: string }[] }> {
  if (isReal('students')) return get(`/academy/students/${id}/pii`)
  const s = student(id)!
  return respond({ phone: s.phone, guardians: s.guardians.map((g) => ({ id: g.id, phone: g.phone })) })
}

export interface StatusHistory {
  fromStatus: StudentStatus | null
  toStatus: StudentStatus
  effectiveOn: string
  reason: string | null
  changedBy: string | null
  at: string
}

// 예시 데이터의 상태 이력 (새로고침하면 사라진다)
const mockStatusHistory = new Map<string, StatusHistory[]>()

export function listStatusHistory(id: string): Promise<StatusHistory[]> {
  if (isReal('students')) return get<StatusHistory[]>(`/academy/students/${id}/status-history`)
  return respond(mockStatusHistory.get(id) ?? [])
}

export interface StatusChangeResult {
  status: StudentStatus
  endedEnrollments: number
  endedTuitions: number
}

/** 휴원·복원·퇴원 (FR-AC-014). 휴원·퇴원하면 반 배정과 학생 수강료가 그 달까지로 끝난다. */
export function changeStudentStatus(id: string, toStatus: StudentStatus, effectiveOn: string, reason: string): Promise<StatusChangeResult> {
  if (isReal('students')) return post<StatusChangeResult>(`/academy/students/${id}/status-changes`, { toStatus, effectiveOn, reason: reason || null })
  const s = student(id)!
  if (s.status === toStatus) return Promise.reject(new Error('이미 같은 상태입니다.'))
  mockStatusHistory.set(id, [{ fromStatus: s.status, toStatus, effectiveOn, reason: reason || null, changedBy: '나', at: new Date().toISOString() }, ...(mockStatusHistory.get(id) ?? [])])
  const active = db.enrollments.filter((en) => en.studentId === id && !en.endDate)
  const tuitions = db.studentTuitions.filter((t) => t.studentId === id && (!t.endMonth || t.endMonth > effectiveOn.slice(0, 7))).length
  s.status = toStatus
  s.statusReason = reason || null
  s.withdrawnOn = toStatus === 'WITHDRAWN' ? effectiveOn : null
  if (toStatus !== 'ENROLLED') {
    for (const e of active) e.endDate = effectiveOn
    endAllTuitions(id, effectiveOn)
  }
  return respond({ status: toStatus, endedEnrollments: toStatus === 'ENROLLED' ? 0 : active.length, endedTuitions: toStatus === 'ENROLLED' ? 0 : tuitions }, 250)
}

/** 재원생 상담 기록 등록 (FR-AC-021). consultedAt 생략 시 지금 */
/** 상담 기록 한 건 삭제 */
export function deleteConsultNote(id: string): Promise<void> {
  if (isReal('students')) return learningReal.deleteConsultNote(id)
  db.consultNotes = db.consultNotes.filter((n) => n.id !== id)
  return respond(undefined, 120)
}

export function addStudentConsultNote(id: string, input: { channel: ConsultNote['channel']; content: string; consultedAt?: string }): Promise<void> {
  if (isReal('students')) return post(`/academy/students/${id}/consult-notes`, input).then(() => undefined)
  db.consultNotes.push({ id: nextId('cn'), studentId: id, leadId: null, counselorId: 'm-owner', at: input.consultedAt ?? new Date().toISOString(), channel: input.channel, content: input.content.trim() })
  return respond(undefined, 150)
}

// =====================================================================
// 상담·입학 (FR-AC-020~022)
// =====================================================================
export function listLeads(): Promise<(Lead & { assignee: string })[]> {
  if (isReal('consult')) return learningReal.listLeads()
  return respond(db.leads.map((l) => ({ ...l, assignee: memberName(l.assigneeId) })))
}

export function moveLead(id: string, status: LeadStatus): Promise<void> {
  if (isReal('consult')) return learningReal.moveLead(id, status)
  const lead = db.leads.find((l) => l.id === id)!
  lead.status = status
  return respond(undefined, 80)
}

export function createLead(input: Omit<Lead, 'id' | 'createdAt' | 'status'> & { status?: LeadStatus }): Promise<void> {
  if (isReal('consult')) return learningReal.createLead(input).then(() => undefined)
  db.leads.unshift({ ...input, id: nextId('lead'), createdAt: new Date().toISOString(), status: input.status ?? (input.scheduledAt ? 'SCHEDULED' : 'NEW') })
  return respond(undefined, 200)
}

/** 상담 문의 수정 */
export function updateLead(id: string, input: Omit<Lead, 'id' | 'createdAt' | 'status'>): Promise<void> {
  if (isReal('consult')) return learningReal.updateLead(id, input)
  const lead = db.leads.find((l) => l.id === id)!
  Object.assign(lead, input)
  if (lead.status === 'NEW' && input.scheduledAt) lead.status = 'SCHEDULED'
  return respond(undefined, 150)
}

/** 상담 문의 연락처 원문 (실제 서버는 조회 기록을 감사 로그에 남긴다) */
export function getLeadPhone(id: string): Promise<string> {
  if (isReal('consult')) return learningReal.getLeadPhone(id)
  return respond(db.leads.find((l) => l.id === id)?.phone ?? '', 80)
}

/** 상담 문의 삭제. 등록 전환된 문의는 상담 목록에서만 빠지고 학생·상담 기록은 남는다. 그 밖의 문의는 상담 기록과 함께 지운다 */
export function deleteLead(id: string): Promise<void> {
  if (isReal('consult')) return learningReal.deleteLead(id)
  const converted = db.leads.some((l) => l.id === id && l.convertedStudentId)
  db.leads = db.leads.filter((l) => l.id !== id)
  if (!converted) db.consultNotes = db.consultNotes.filter((n) => n.leadId !== id)
  return respond(undefined, 120)
}

// =====================================================================
// 수업 (FR-AC-030~034)
// =====================================================================
export interface ClassGroupRow extends ClassGroup {
  teacher: string
  subject: string
  enrolled: number
  scheduleText: string
  textbook: string
  /** 수강생 (실제 API만 — 예시 데이터는 비어 있음) */
  students?: { id: string; name: string; grade: string }[]
}

const DAY = ['', '월', '화', '수', '목', '금', '토', '일']
export function scheduleText(cg: ClassGroup) {
  const groups = new Map<string, number[]>()
  for (const s of cg.schedule) {
    const key = `${s.startTime}-${s.endTime}`
    groups.set(key, [...(groups.get(key) ?? []), s.dayOfWeek])
  }
  return [...groups.entries()].map(([time, days]) => `${days.map((d) => DAY[d]).join('·')} ${time}`).join(' / ')
}

export function listClassGroups(): Promise<ClassGroupRow[]> {
  if (isReal('classes')) return lessonReal.listClassGroups()
  return respond(
    db.classGroups.map((cg) => ({
      ...cg,
      teacher: memberName(cg.teacherId),
      subject: subjectName(cg.subjectId),
      enrolled: rosterOf(cg.id).length,
      scheduleText: scheduleText(cg),
      textbook: db.courses.find((c) => c.id === cg.courseId)?.textbook ?? '',
    })),
  )
}

export function getClassRoster(classGroupId: string): Promise<lessonReal.RosterRow[]> {
  if (isReal('classes')) return lessonReal.getClassRoster(classGroupId)
  return respond(
    activeEnrollments(classGroupId)
      .map((e) => ({ e, s: student(e.studentId)! }))
      .filter(({ s }) => s.status === 'ENROLLED')
      .map(({ e, s }) => {
        const t = mockClassTuitionRow(s.id, classGroupId)
        return { id: s.id, name: s.name, grade: s.grade, schoolName: s.schoolName, startDate: e.startDate, attendanceRate: studentAttendanceRate(s.id), enrollmentId: e.id, defaultAmount: classGroup(classGroupId)?.tuition ?? 0, tuitionAmount: t?.amount ?? null, discount: t?.discount ?? 0 }
      }),
  )
}

export function listSubjectsAndRooms(): Promise<lessonReal.LessonSetup> {
  if (isReal('classes')) return lessonReal.getLessonSetup()
  return respond({
    subjects: db.subjects.map((s) => ({ ...s, classCount: db.classGroups.filter((c) => c.subjectId === s.id).length })),
    courses: db.courses.map((c) => ({ ...c, subject: subjectName(c.subjectId), classCount: db.classGroups.filter((cg) => cg.courseId === c.id).length })),
    classrooms: db.classrooms.map((r) => ({ ...r, weeklyHours: db.classGroups.flatMap((c) => c.schedule).filter((s) => s.classroomId === r.id).reduce((sum, s) => sum + (minutes(s.endTime) - minutes(s.startTime)) / 60, 0) })),
    teachers: db.members.filter((m) => m.roleCode === 'TEACHER' && m.status === 'ACTIVE').map((m) => ({ id: m.id, name: m.name, subject: m.subject })),
  })
}

export function createClassGroup(input: { name: string; subjectId: string; grade: string; teacherId: string; capacity: number; tuition: number; textbook?: string; schedule: ClassGroup['schedule'] }): Promise<string> {
  if (isReal('classes')) return lessonReal.createClassGroup(input)
  const courseId = nextId('course')
  db.courses.push({ id: courseId, subjectId: input.subjectId, name: `${input.name} 과정`, textbook: input.textbook ?? '' })
  const id = nextId('class')
  db.classGroups.push({ id, courseId, status: 'ACTIVE', startDate: TODAY(), ...input })
  return respond(id, 250)
}

export function getWeekLessons(weekStart: string): Promise<LessonView[]> {
  const start = dayjs(weekStart)
  const end = start.add(6, 'day').format('YYYY-MM-DD')
  if (isReal('classes')) return lessonReal.lessonsBetween(weekStart, end)
  return respond(db.lessons.filter((l) => l.date >= weekStart && l.date <= end).map(lessonView))
}

// =====================================================================
// 출결 (FR-AC-040~043)
// =====================================================================
export function lessonsOn(date: string): Promise<LessonView[]> {
  if (isReal('classes')) return lessonReal.lessonsOn(date)
  return respond(db.lessons.filter((l) => l.date === date).sort((a, b) => a.startTime.localeCompare(b.startTime)).map(lessonView))
}

export interface AttendanceSheetRow {
  studentId: string
  name: string
  grade: string
  status: AttendanceStatus | null
  memo: string
  rate: number
}

export function getLessonAttendance(lessonId: string): Promise<AttendanceSheetRow[]> {
  if (isReal('classes')) return lessonReal.getLessonAttendance(lessonId)
  const lesson = db.lessons.find((l) => l.id === lessonId)!
  return respond(
    rosterOf(lesson.classGroupId).map((s) => {
      const record = db.attendance.find((a) => a.lessonId === lessonId && a.studentId === s.id)
      return { studentId: s.id, name: s.name, grade: s.grade, status: record?.status ?? null, memo: record?.memo ?? '', rate: studentAttendanceRate(s.id) }
    }),
  )
}

export function saveLessonAttendance(lessonId: string, records: { studentId: string; status: AttendanceStatus; memo: string }[]): Promise<void> {
  if (isReal('classes')) return lessonReal.saveLessonAttendance(lessonId, records)
  for (const r of records) {
    const existing = db.attendance.find((a) => a.lessonId === lessonId && a.studentId === r.studentId)
    if (existing) {
      existing.status = r.status
      existing.memo = r.memo
    } else db.attendance.push({ lessonId, ...r })
  }
  const absent = records.filter((r) => r.status === 'ABSENT').length
  if (absent) db.activities.unshift({ id: nextId('act'), kind: 'ATTENDANCE', text: `${className(db.lessons.find((l) => l.id === lessonId)!.classGroupId)} 결석 ${absent}명 — 보호자 알림 발송`, at: new Date().toISOString() })
  return respond(undefined, 220)
}

export interface AttendanceStats {
  weeks: string[]
  byClass: { className: string; rates: (number | null)[] }[]
  lowStudents: { id: string; name: string; grade: string; className: string; rate: number; absent: number }[]
  breakdown: AttendanceBreakdown
  overallRate: number
}

export function getAttendanceStats(): Promise<AttendanceStats> {
  if (isReal('classes')) return lessonReal.getAttendanceStats()
  const weekStarts = Array.from({ length: 8 }, (_, i) => today.subtract(7 - i, 'week').startOf('week').add(1, 'day'))
  const weeks = weekStarts.map((w) => w.format('M/D'))
  const byClass = db.classGroups.map((cg) => ({
    className: cg.name,
    rates: weekStarts.map((ws) => {
      const from = ws.format('YYYY-MM-DD')
      const to = ws.add(6, 'day').format('YYYY-MM-DD')
      const ids = new Set(db.lessons.filter((l) => l.classGroupId === cg.id && l.date >= from && l.date <= to && l.status === 'DONE').map((l) => l.id))
      if (!ids.size) return null
      return Number(attendanceRate(breakdownFor(ids, 0)).toFixed(1))
    }),
  }))
  const recentIds = new Set(db.lessons.filter((l) => l.date >= today.subtract(30, 'day').format('YYYY-MM-DD')).map((l) => l.id))
  const lowStudents = db.students
    .filter((s) => s.status === 'ENROLLED')
    .map((s) => {
      const records = db.attendance.filter((a) => a.studentId === s.id && recentIds.has(a.lessonId))
      const absent = records.filter((a) => a.status === 'ABSENT').length
      const rate = records.length ? (records.filter((a) => a.status !== 'ABSENT' && a.status !== 'EXCUSED').length / records.length) * 100 : 100
      return { id: s.id, name: s.name, grade: s.grade, className: classesOf(s.id)[0]?.name ?? '-', rate, absent }
    })
    .filter((r) => r.absent > 0)
    .sort((a, b) => a.rate - b.rate)
    .slice(0, 8)
  const breakdown = breakdownFor(recentIds, 0)
  return respond({ weeks, byClass, lowStudents, breakdown, overallRate: attendanceRate(breakdown) })
}

// =====================================================================
// 학습 (FR-AC-050~051)
// =====================================================================
export function listAssignments(): Promise<learningReal.AssignmentRow[]> {
  if (isReal('learning')) return learningReal.listAssignments()
  return respond(
    db.assignments
      .map((a) => ({ ...a, className: className(a.classGroupId), teacher: memberName(classGroup(a.classGroupId)?.teacherId) }))
      .sort((a, b) => b.dueAt.localeCompare(a.dueAt)),
  )
}

export function createAssignment(input: learningReal.CreateAssignmentInput): Promise<void> {
  if (isReal('learning')) return learningReal.createAssignment(input).then(() => undefined)
  const classGroupId = input.classGroupId ?? ''
  const total = input.studentIds?.length || rosterOf(classGroupId).length
  db.assignments.unshift({ id: nextId('as'), classGroupId, title: input.title, dueAt: input.dueAt, submitted: 0, total })
  return respond(undefined, 200)
}

export function listExams(): Promise<learningReal.ExamRow[]> {
  if (isReal('learning')) return learningReal.listExams()
  return respond(
    db.exams
      .map((e) => {
        const valid = e.scores.filter((s) => s.score !== null).map((s) => s.score!)
        const sorted = [...valid].sort((a, b) => b - a)
        return {
          ...e,
          className: className(e.classGroupId),
          average: valid.reduce((a, b) => a + b, 0) / Math.max(1, valid.length),
          max: sorted[0] ?? 0,
          min: sorted[sorted.length - 1] ?? 0,
          taken: valid.length,
          rows: e.scores
            .map((s) => ({ studentId: s.studentId, name: student(s.studentId)?.name ?? '-', score: s.score, rank: s.score === null ? null : sorted.indexOf(s.score) + 1 }))
            .sort((a, b) => (b.score ?? -1) - (a.score ?? -1)),
        }
      })
      .sort((a, b) => b.date.localeCompare(a.date)),
  )
}

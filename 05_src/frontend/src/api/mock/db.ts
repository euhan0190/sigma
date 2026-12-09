/**
 * 예시 데이터 저장소. 고정 시드로 생성하므로 새로고침해도 같은 데이터가 나온다.
 * 화면의 등록·수정 동작은 이 저장소를 바꾸며, 새로고침하면 처음 상태로 돌아간다.
 */
import { reactive } from 'vue'
import { dayjs } from '@/utils/format'
import type {
  Activity,
  Assignment,
  Attendance,
  AttendanceStatus,
  ClassGroup,
  Classroom,
  ConsultNote,
  Course,
  DiscountPolicy,
  Enrollment,
  Exam,
  Guardian,
  Invoice,
  InvoiceItem,
  Lead,
  LeadStatus,
  Lesson,
  Member,
  MessageSend,
  MessageTemplate,
  MonthlySales,
  MonthlyStudents,
  Notice,
  Payment,
  StudentTuition,
  TuitionHistory,
  PaymentMethod,
  Plan,
  Student,
  Subject,
  Tenant,
} from '../types'

// ---------------------------------------------------------------------
// 시드 난수
// ---------------------------------------------------------------------
function mulberry32(seed: number) {
  let a = seed
  return () => {
    a |= 0
    a = (a + 0x6d2b79f5) | 0
    let t = Math.imul(a ^ (a >>> 15), 1 | a)
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296
  }
}
const rand = mulberry32(20261013)
const pick = <T>(list: readonly T[]): T => list[Math.floor(rand() * list.length)]!
const between = (min: number, max: number) => Math.floor(min + rand() * (max - min + 1))
const chance = (p: number) => rand() < p
function weighted<T>(entries: [T, number][]): T {
  const total = entries.reduce((sum, [, w]) => sum + w, 0)
  let r = rand() * total
  for (const [value, w] of entries) {
    r -= w
    if (r <= 0) return value
  }
  return entries[entries.length - 1]![0]
}
function shuffle<T>(list: T[]): T[] {
  const copy = [...list]
  for (let i = copy.length - 1; i > 0; i--) {
    const j = Math.floor(rand() * (i + 1))
    ;[copy[i], copy[j]] = [copy[j]!, copy[i]!]
  }
  return copy
}
let seq = 0
const uid = (prefix: string) => `${prefix}-${(++seq).toString(36).padStart(5, '0')}`

const SURNAMES = ['김', '이', '박', '최', '정', '강', '조', '윤', '장', '임', '한', '오', '서', '신', '권', '황', '안', '송', '류', '홍']
const GIVEN = ['민준', '서준', '도윤', '예준', '시우', '하준', '주원', '지호', '지후', '준우', '서연', '서윤', '지우', '서현', '민서', '하은', '하윤', '윤서', '지민', '채원', '수아', '지아', '다은', '은우', '유준', '건우', '현우', '예린', '소율', '시아', '태윤', '승민', '가은', '나연', '준서', '하린', '연우', '수빈', '지안', '로아']
const PARENT_GIVEN = ['지영', '수진', '미경', '은정', '현주', '정민', '성호', '재훈', '동욱', '상우', '혜진', '영미']
const phone = () => `010-${between(2000, 9899)}-${between(1000, 9999)}`
const personName = () => pick(SURNAMES) + pick(GIVEN)

export const today = dayjs().startOf('day')
export const now = dayjs()
const TODAY = today.format('YYYY-MM-DD')

// ---------------------------------------------------------------------
// 조직
// ---------------------------------------------------------------------
export const academy = {
  id: 'tenant-sigma',
  name: '시그마 수학·영어학원',
  branch: '대치본점',
  owner: '김지훈',
  businessNo: '214-86-12345',
  academyRegNo: '제2019-서울강남-01234호',
  address: '서울특별시 강남구 대치동 945-3 시그마빌딩 3~4층',
  phone: '02-555-1234',
  planCode: 'STANDARD' as Plan['code'],
  status: 'ACTIVE' as const,
}

const members: Member[] = [
  { id: 'm-owner', name: '김지훈', roleCode: 'OWNER', subject: null, phone: '010-5521-0001', email: 'owner@sigma.academy', status: 'ACTIVE', joinedOn: '2019-03-02' },
  { id: 'm-manager', name: '윤미래', roleCode: 'MANAGER', subject: null, phone: '010-4412-3321', email: 'mirae@sigma.academy', status: 'ACTIVE', joinedOn: '2020-02-17' },
  { id: 'm-staff', name: '강하늘', roleCode: 'STAFF', subject: null, phone: '010-7788-1209', email: 'haneul@sigma.academy', status: 'ACTIVE', joinedOn: '2023-08-01' },
  { id: 'm-park', name: '박서연', roleCode: 'TEACHER', subject: '수학', phone: '010-3141-5926', email: 'seoyeon@sigma.academy', status: 'ACTIVE', joinedOn: '2019-09-01' },
  { id: 'm-lee', name: '이도윤', roleCode: 'TEACHER', subject: '수학', phone: '010-2718-2818', email: 'doyun@sigma.academy', status: 'ACTIVE', joinedOn: '2021-03-02' },
  { id: 'm-choi', name: '최유진', roleCode: 'TEACHER', subject: '영어', phone: '010-6021-4410', email: 'yujin@sigma.academy', status: 'ACTIVE', joinedOn: '2020-07-13' },
  { id: 'm-jung', name: '정민호', roleCode: 'TEACHER', subject: '영어', phone: '010-9032-7781', email: 'minho@sigma.academy', status: 'ACTIVE', joinedOn: '2022-01-03' },
  { id: 'm-han', name: '한지우', roleCode: 'TEACHER', subject: '국어', phone: '010-5530-2290', email: 'jiwoo@sigma.academy', status: 'ACTIVE', joinedOn: '2024-03-04' },
  { id: 'm-oh', name: '오세훈', roleCode: 'TEACHER', subject: '과학', phone: '010-8124-6650', email: 'sehun@sigma.academy', status: 'ACTIVE', joinedOn: '2023-02-20' },
  { id: 'm-new', name: '서지아', roleCode: 'TEACHER', subject: '영어', phone: '010-2201-3388', email: 'jia@sigma.academy', status: 'INVITED', joinedOn: today.format('YYYY-MM-DD') },
]

const subjects: Subject[] = [
  { id: 'sub-math', name: '수학' },
  { id: 'sub-eng', name: '영어' },
  { id: 'sub-kor', name: '국어' },
  { id: 'sub-sci', name: '과학' },
]

const classrooms: Classroom[] = [
  { id: 'room-101', name: '101호', capacity: 16 },
  { id: 'room-102', name: '102호', capacity: 12 },
  { id: 'room-201', name: '201호', capacity: 16 },
  { id: 'room-202', name: '202호', capacity: 14 },
  { id: 'room-sem', name: '세미나실', capacity: 24 },
]

type ClassSeed = [name: string, subjectId: string, grade: string, teacherId: string, capacity: number, tuition: number, textbook: string, slots: [number, string, string, string][]]
const CLASS_SEEDS: ClassSeed[] = [
  ['초6 수학 사고력', 'sub-math', '초6', 'm-park', 12, 300000, '팩토 6-A', [[1, '15:30', '17:00', 'room-102'], [3, '15:30', '17:00', 'room-102']]],
  ['중1 수학 기본A', 'sub-math', '중1', 'm-park', 14, 320000, '개념원리 중1-2', [[2, '17:00', '19:00', 'room-101'], [4, '17:00', '19:00', 'room-101']]],
  ['중1 수학 기본B', 'sub-math', '중1', 'm-lee', 14, 320000, '개념원리 중1-2', [[1, '17:00', '19:00', 'room-101'], [3, '17:00', '19:00', 'room-101']]],
  ['중2 수학 심화', 'sub-math', '중2', 'm-lee', 16, 350000, '블랙라벨 중2-2', [[2, '19:00', '21:30', 'room-201'], [4, '19:00', '21:30', 'room-201']]],
  ['중3 수학 선행', 'sub-math', '중3', 'm-park', 16, 380000, '수학의 정석 수학(상)', [[1, '19:30', '22:00', 'room-201'], [3, '19:30', '22:00', 'room-201'], [5, '19:30', '22:00', 'room-201']]],
  ['고1 수학 내신', 'sub-math', '고1', 'm-lee', 12, 420000, '쎈 수학(하)', [[5, '19:30', '22:00', 'room-202'], [6, '13:00', '16:00', 'room-202']]],
  ['초6 영어 리딩', 'sub-eng', '초6', 'm-choi', 12, 280000, 'Bricks Reading 200', [[2, '15:30', '17:00', 'room-102'], [4, '15:30', '17:00', 'room-102']]],
  ['중1 영어 문법', 'sub-eng', '중1', 'm-choi', 14, 300000, '그래머존 기초', [[1, '17:00', '19:00', 'room-201'], [3, '17:00', '19:00', 'room-201']]],
  ['중2 영어 독해', 'sub-eng', '중2', 'm-jung', 14, 320000, '리딩튜터 중급', [[2, '17:00', '19:00', 'room-201'], [4, '17:00', '19:00', 'room-201']]],
  ['중3 영어 내신', 'sub-eng', '중3', 'm-jung', 16, 340000, '천재 교과서 + 기출', [[1, '19:00', '21:30', 'room-101'], [3, '19:00', '21:30', 'room-101']]],
  ['고1 영어 수능기초', 'sub-eng', '고1', 'm-choi', 12, 400000, '수능특강 영어', [[2, '19:30', '22:00', 'room-102'], [4, '19:30', '22:00', 'room-102']]],
  ['중2 국어 독서', 'sub-kor', '중2', 'm-han', 12, 260000, '빠작 중학 국어', [[5, '17:00', '19:30', 'room-102'], [6, '10:00', '12:00', 'room-102']]],
  // 화요일 17:00 201호가 '중2 영어 독해'와 겹친다 → 시간표 충돌 경고 예시
  ['중3 과학 통합', 'sub-sci', '중3', 'm-oh', 14, 300000, '오투 중3', [[2, '17:00', '19:00', 'room-201'], [5, '17:00', '19:00', 'room-202']]],
  ['고1 과학 통합', 'sub-sci', '고1', 'm-oh', 12, 360000, '완자 통합과학', [[4, '19:30', '22:00', 'room-202'], [6, '10:00', '13:00', 'room-202']]],
]

const courses: Course[] = []
const classGroups: ClassGroup[] = CLASS_SEEDS.map(([name, subjectId, grade, teacherId, capacity, tuition, textbook, slots]) => {
  const courseId = uid('course')
  courses.push({ id: courseId, subjectId, name: `${name} 과정`, textbook })
  return {
    id: uid('class'),
    name,
    courseId,
    subjectId,
    grade,
    teacherId,
    capacity,
    tuition,
    startDate: '2026-03-02',
    status: 'ACTIVE',
    schedule: slots.map(([dayOfWeek, startTime, endTime, classroomId]) => ({ dayOfWeek, startTime, endTime, classroomId })),
  }
})

// ---------------------------------------------------------------------
// 학생·보호자·수강
// ---------------------------------------------------------------------
const SCHOOLS: Record<string, string[]> = {
  초6: ['대곡초', '대현초', '대치초', '도성초'],
  중1: ['대명중', '대청중', '역삼중', '휘문중'],
  중2: ['대명중', '대청중', '역삼중', '숙명여중'],
  중3: ['대명중', '대청중', '단대부중', '숙명여중'],
  고1: ['휘문고', '단대부고', '숙명여고', '중대부고'],
}
const BIRTH_YEAR: Record<string, number> = { 초6: 2014, 중1: 2013, 중2: 2012, 중3: 2011, 고1: 2010 }
const GRADE_COUNTS: [string, number][] = [['초6', 20], ['중1', 30], ['중2', 27], ['중3', 30], ['고1', 21]]

const students: Student[] = []
const enrollments: Enrollment[] = []
let studentNo = 1000

function makeGuardians(lastName: string): Guardian[] {
  const mother: Guardian = {
    id: uid('g'),
    name: pick(SURNAMES) + pick(PARENT_GIVEN),
    phone: phone(),
    relation: 'MOTHER',
    isPrimary: true,
    portalLinked: chance(0.72),
    receiveMarketing: chance(0.4),
  }
  const list = [mother]
  if (chance(0.45)) {
    list.push({ id: uid('g'), name: lastName + pick(PARENT_GIVEN), phone: phone(), relation: 'FATHER', isPrimary: false, portalLinked: chance(0.3), receiveMarketing: false })
  }
  return list
}

function makeStudent(grade: string, status: Student['status'], enrolledOn: string): Student {
  const surname = pick(SURNAMES)
  const birth = dayjs(`${BIRTH_YEAR[grade]}-01-01`).add(between(0, 364), 'day')
  return {
    id: uid('st'),
    studentNo: String(++studentNo),
    name: surname + pick(GIVEN),
    birthDate: birth.format('YYYY-MM-DD'),
    gender: chance(0.5) ? 'M' : 'F',
    schoolName: pick(SCHOOLS[grade]!),
    grade,
    phone: grade === '초6' && chance(0.5) ? null : phone(),
    email: chance(0.45) ? 's' + studentNo + '@example.com' : null,
    status,
    enrolledOn,
    withdrawnOn: null,
    statusReason: null,
    memo: chance(0.2) ? pick(['수학 기초 보강 필요', '학부모 상담 희망(진로)', '형제 재원 중', '오답노트 관리 잘함', '숙제 제출 지연 잦음']) : '',
    guardians: makeGuardians(surname),
  }
}

for (const [grade, count] of GRADE_COUNTS) {
  for (let i = 0; i < count; i++) {
    const monthsAgo = weighted<number>([[0, 3], [1, 3], [2, 2], [3, 2], [4, 2], [5, 2], [6, 3], [8, 3], [12, 4], [20, 3]])
    const enrolledOn = today.subtract(monthsAgo, 'month').subtract(between(0, 25), 'day').format('YYYY-MM-DD')
    students.push(makeStudent(grade, 'ENROLLED', enrolledOn))
  }
}
// 휴원·퇴원
for (let i = 0; i < 6; i++) {
  const s = makeStudent(pick(['중1', '중2', '중3', '고1']), 'PAUSED', today.subtract(between(3, 14), 'month').format('YYYY-MM-DD'))
  s.statusReason = pick(['해외 체류(1개월)', '건강 문제', '학교 시험 기간 휴원', '가정 사정'])
  students.push(s)
}
for (let i = 0; i < 9; i++) {
  const s = makeStudent(pick(['중2', '중3', '고1']), 'WITHDRAWN', today.subtract(between(6, 20), 'month').format('YYYY-MM-DD'))
  s.withdrawnOn = today.subtract(between(5, 150), 'day').format('YYYY-MM-DD')
  s.statusReason = pick(['이사', '타 학원 이동', '성적 향상 후 종료', '학습 부담', '수강료 부담'])
  students.push(s)
}

// 형제 예시: 같은 보호자를 공유하는 중2·초6 학생
{
  const older = students.find((st) => st.status === 'ENROLLED' && st.grade === '중2')!
  const younger = students.find((st) => st.status === 'ENROLLED' && st.grade === '초6')!
  younger.name = older.name.slice(0, 1) + younger.name.slice(1)
  younger.guardians = older.guardians.map((g) => ({ ...g, id: uid('g') }))
}

// 반 배정: 반마다 목표 충원율까지 같은 학년 재원생을 배정
for (const cg of classGroups) {
  const fillTarget = Math.min(cg.capacity, Math.round(cg.capacity * (0.58 + rand() * 0.4)))
  const pool = shuffle(students.filter((s) => s.status === 'ENROLLED' && s.grade === cg.grade))
  const already = new Set(enrollments.filter((e) => e.classGroupId === cg.id).map((e) => e.studentId))
  for (const s of pool) {
    if (already.size >= fillTarget) break
    const count = enrollments.filter((e) => e.studentId === s.id && !e.endDate).length
    if (count >= 2) continue
    already.add(s.id)
    enrollments.push({ id: uid('en'), studentId: s.id, classGroupId: cg.id, startDate: s.enrolledOn, endDate: null })
  }
}
// 배정이 안 된 재원생은 같은 학년의 남는 반에 넣는다
for (const s of students.filter((st) => st.status === 'ENROLLED')) {
  if (enrollments.some((e) => e.studentId === s.id)) continue
  const options = classGroups.filter((cg) => cg.grade === s.grade && enrollments.filter((e) => e.classGroupId === cg.id && !e.endDate).length < cg.capacity)
  const target = options.length ? pick(options) : classGroups.find((cg) => cg.grade === s.grade)!
  enrollments.push({ id: uid('en'), studentId: s.id, classGroupId: target.id, startDate: s.enrolledOn, endDate: null })
}

// ---------------------------------------------------------------------
// 학생별 수강료: 반 배정마다 반 기본 수강료로 한 줄을 만들고, 일부 학생은 금액·할인을 따로 정한다.
// (난수를 쓰지 않고 순번으로 고르므로 이후 시드 데이터는 바뀌지 않는다)
// ---------------------------------------------------------------------
const studentTuitions: StudentTuition[] = []
{
  const monthOf = (d: string) => d.slice(0, 7)
  enrollments.forEach((e, i) => {
    const cg = classGroups.find((c) => c.id === e.classGroupId)!
    const personal = i % 13 === 5
    studentTuitions.push({
      id: uid('tu'),
      studentId: e.studentId,
      classGroupId: cg.id,
      name: `${cg.name} 수강료`,
      amount: i % 29 === 7 ? cg.tuition - 20000 : cg.tuition,
      discount: personal ? (i % 2 ? 30000 : 50000) : 0,
      discountReason: personal ? (i % 2 ? '성적 우수 장학' : '교직원 자녀') : null,
      startMonth: monthOf(e.startDate),
      endMonth: e.endDate ? monthOf(e.endDate) : null,
      memo: i % 29 === 7 ? '등록 시 상담으로 2만원 조정' : null,
    })
  })
  const enrolled = students.filter((s) => s.status === 'ENROLLED')
  enrolled.forEach((s, i) => {
    if (i % 17 !== 3) return
    studentTuitions.push({
      id: uid('tu'),
      studentId: s.id,
      classGroupId: null,
      name: i % 2 ? '주말 서술형 특강' : '월 교재비',
      amount: i % 2 ? 80000 : 15000,
      discount: 0,
      discountReason: null,
      startMonth: monthOf(s.enrolledOn),
      endMonth: null,
      memo: null,
    })
  })
}

/** 청구 월(YYYY-MM)에 유효한 학생 수강료 */
export function tuitionsInMonth(studentId: string, month: string) {
  return studentTuitions.filter((t) => t.studentId === studentId && t.startMonth <= month && (!t.endMonth || t.endMonth >= month))
}

// ---------------------------------------------------------------------
// 수업 회차·출결
// ---------------------------------------------------------------------
const lessons: Lesson[] = []
const attendance: Attendance[] = []
const nowMinutes = now.hour() * 60 + now.minute()
const toMinutes = (hhmm: string) => Number(hhmm.slice(0, 2)) * 60 + Number(hhmm.slice(3, 5))

for (let offset = -63; offset <= 21; offset++) {
  const day = today.add(offset, 'day')
  const iso = day.day() === 0 ? 7 : day.day()
  for (const cg of classGroups) {
    for (const slot of cg.schedule) {
      if (slot.dayOfWeek !== iso) continue
      const isPast = offset < 0 || (offset === 0 && toMinutes(slot.endTime) <= nowMinutes)
      const canceled = offset < 0 && chance(0.01)
      lessons.push({
        id: uid('ls'),
        classGroupId: cg.id,
        date: day.format('YYYY-MM-DD'),
        startTime: slot.startTime,
        endTime: slot.endTime,
        classroomId: slot.classroomId,
        teacherId: cg.teacherId,
        status: canceled ? 'CANCELED' : isPast ? 'DONE' : 'SCHEDULED',
        type: 'REGULAR',
      })
    }
  }
}

const ATTENDANCE_WEIGHTS: [AttendanceStatus, number][] = [['PRESENT', 91], ['LATE', 4], ['ABSENT', 2.6], ['EXCUSED', 1.4], ['EARLY_LEAVE', 1]]
for (const lesson of lessons) {
  if (lesson.status === 'CANCELED') continue
  const started = lesson.date < TODAY || (lesson.date === TODAY && toMinutes(lesson.startTime) <= nowMinutes)
  if (!started) continue
  const ongoing = lesson.date === TODAY && toMinutes(lesson.endTime) > nowMinutes
  const roster = enrollments.filter((e) => e.classGroupId === lesson.classGroupId && e.startDate <= lesson.date && (!e.endDate || e.endDate >= lesson.date))
  roster.forEach((e, index) => {
    if (ongoing && index >= Math.ceil(roster.length * 0.6)) return
    attendance.push({ lessonId: lesson.id, studentId: e.studentId, status: weighted(ATTENDANCE_WEIGHTS), memo: '' })
  })
}

// ---------------------------------------------------------------------
// 수납
// ---------------------------------------------------------------------
const discountPolicies: DiscountPolicy[] = [
  { id: 'dc-sibling', name: '형제 할인', kind: 'SIBLING', type: 'RATE', value: 10, active: true, appliedCount: 0 },
  { id: 'dc-long', name: '장기 수강 (1년 이상)', kind: 'LONG_TERM', type: 'RATE', value: 5, active: true, appliedCount: 0 },
  { id: 'dc-multi', name: '2과목 수강 할인', kind: 'MULTI_CLASS', type: 'AMOUNT', value: 20000, active: true, appliedCount: 0 },
  { id: 'dc-event', name: '신규 등록 이벤트', kind: 'MANUAL', type: 'AMOUNT', value: 30000, active: false, appliedCount: 0 },
]

const invoices: Invoice[] = []
const payments: Payment[] = []
const CURRENT_MONTH = today.format('YYYY-MM')
const LAST_MONTH = today.subtract(1, 'month').format('YYYY-MM')
let invoiceSeq = 1

/**
 * 청구 금액 계산: 청구 월에 유효한 학생 수강료(개별 할인 포함) + 켜져 있는 자동 할인 정책.
 * 자동 할인은 항목 금액(수강료 - 개별 할인)을 넘지 않게 적용한다.
 */
export function buildInvoiceItems(studentId: string, month: string) {
  const student = students.find((s) => s.id === studentId)!
  const items: InvoiceItem[] = tuitionsInMonth(studentId, month).map((t) => ({
    studentTuitionId: t.id,
    classGroupId: t.classGroupId,
    description: t.name,
    amount: t.amount,
    discount: t.discount,
  }))
  const active = (id: string) => discountPolicies.find((d) => d.id === id)?.active
  const addDiscount = (item: InvoiceItem | undefined, value: number) => {
    if (item) item.discount = Math.min(item.amount, item.discount + value)
  }
  const classItems = items.filter((i) => i.classGroupId)
  if (classItems.length >= 2 && active('dc-multi')) addDiscount(classItems[1], 20000)
  const gross = items.reduce((sum, i) => sum + i.amount, 0)
  if (items.length && active('dc-long') && dayjs(student.enrolledOn).isBefore(today.subtract(1, 'year'))) {
    addDiscount(items[0], Math.round((gross * 0.05) / 1000) * 1000)
  }
  const discount = items.reduce((sum, i) => sum + i.discount, 0)
  return { items, gross, discount, total: gross - discount }
}

function makeInvoice(studentId: string, month: string, status: Invoice['status']): Invoice {
  const { items, gross, discount, total } = buildInvoiceItems(studentId, month)
  const monthStart = dayjs(`${month}-01`)
  const paid = status === 'PAID' ? total : status === 'PARTIAL' ? Math.round(total / 2 / 1000) * 1000 : 0
  return {
    id: uid('inv'),
    invoiceNo: `${month}-${String(invoiceSeq++).padStart(4, '0')}`,
    studentId,
    billingMonth: month,
    title: `${monthStart.format('M')}월 수강료`,
    gross,
    discount,
    total,
    paid,
    status,
    dueDate: monthStart.date(10).format('YYYY-MM-DD'),
    issuedAt: monthStart.date(1).hour(9).toISOString(),
    sentAt: monthStart.date(1).hour(10).toISOString(),
    lastRemindedAt: status !== 'PAID' && chance(0.5) ? today.subtract(between(1, 4), 'day').hour(10).toISOString() : null,
    items,
  }
}

const METHOD_WEIGHTS: [PaymentMethod, number][] = [['CARD', 54], ['EASY_PAY', 22], ['VIRTUAL_ACCOUNT', 10], ['TRANSFER', 9], ['CASH', 5]]
function payInvoice(invoice: Invoice) {
  if (invoice.paid <= 0) return
  const monthStart = dayjs(`${invoice.billingMonth}-01`)
  const maxDay = invoice.billingMonth === CURRENT_MONTH ? Math.max(1, today.date()) : 14
  const method = weighted(METHOD_WEIGHTS)
  payments.push({
    id: uid('pay'),
    invoiceId: invoice.id,
    studentId: invoice.studentId,
    method,
    channel: method === 'CASH' || method === 'TRANSFER' ? 'OFFLINE' : 'ONLINE',
    amount: invoice.paid,
    paidAt: (() => {
      const at = monthStart.date(between(1, maxDay)).hour(between(9, 22)).minute(between(0, 59))
      return (at.isAfter(now) ? now.subtract(between(5, 600), 'minute') : at).toISOString()
    })(),
    status: 'PAID',
  })
}

const billable = students.filter((s) => s.status === 'ENROLLED')
for (const s of billable) {
  // 지난달: 대부분 완납, 일부 미납(장기 미납 예시)
  if (dayjs(s.enrolledOn).isBefore(dayjs(`${LAST_MONTH}-01`))) {
    const inv = makeInvoice(s.id, LAST_MONTH, weighted([['PAID', 95], ['UNPAID', 3], ['PARTIAL', 2]]))
    invoices.push(inv)
    payInvoice(inv)
  }
  // 1일 발행 → 납부기한(10일)까지 대부분 납부. 기한 이후 약 90%
  const progress = Math.min(1, today.date() / 10)
  const paidShare = 0.45 + 0.45 * progress
  const inv = makeInvoice(s.id, CURRENT_MONTH, weighted([['PAID', paidShare * 100], ['UNPAID', (1 - paidShare) * 88], ['PARTIAL', (1 - paidShare) * 12]]))
  invoices.push(inv)
  payInvoice(inv)
}
discountPolicies[2]!.appliedCount = invoices.filter((i) => i.billingMonth === CURRENT_MONTH && i.items.filter((it) => it.classGroupId).length >= 2).length
discountPolicies[1]!.appliedCount = billable.filter((s) => dayjs(s.enrolledOn).isBefore(today.subtract(1, 'year'))).length
discountPolicies[0]!.appliedCount = 7

// 12개월 매출 추이: 이번 달은 실제 청구서로 계산하고, 과거는 이번 달 규모에 맞춰 완만히 성장한 것으로 만든다
const monthlySales: MonthlySales[] = []
{
  const current = invoices.filter((inv) => inv.billingMonth === CURRENT_MONTH)
  const currentBilled = current.reduce((s, v) => s + v.total, 0)
  const currentPaid = current.reduce((s, v) => s + v.paid, 0)
  for (let i = 11; i >= 1; i--) {
    const month = today.subtract(i, 'month').format('YYYY-MM')
    const seasonal = month.endsWith('-08') || month.endsWith('-01') ? 0.03 : 0
    const billed = Math.round((currentBilled * (0.8 + (11 - i) * 0.018 + seasonal + (rand() - 0.5) * 0.02)) / 10_000) * 10_000
    const paid = Math.round((billed * (0.955 + rand() * 0.035)) / 10_000) * 10_000
    monthlySales.push({ month, billed, paid })
  }
  monthlySales.push({ month: CURRENT_MONTH, billed: currentBilled, paid: currentPaid })
}

// 6개월 재원생 추이
const monthlyStudents: MonthlyStudents[] = []
{
  const enrolledNow = students.filter((s) => s.status === 'ENROLLED').length
  const joinedPattern = [9, 12, 7, 15, 10, 0]
  const leftPattern = [5, 4, 6, 3, 5, 0]
  joinedPattern[5] = students.filter((s) => s.status === 'ENROLLED' && s.enrolledOn >= today.startOf('month').format('YYYY-MM-DD')).length
  leftPattern[5] = students.filter((s) => s.withdrawnOn && s.withdrawnOn >= today.startOf('month').format('YYYY-MM-DD')).length
  let enrolled = enrolledNow
  const rows: MonthlyStudents[] = []
  for (let i = 0; i < 6; i++) {
    const month = today.subtract(i, 'month').format('YYYY-MM')
    const idx = 5 - i
    rows.unshift({ month, enrolled, joined: joinedPattern[idx]!, left: leftPattern[idx]! })
    enrolled = enrolled - joinedPattern[idx]! + leftPattern[idx]!
  }
  monthlyStudents.push(...rows)
}

// ---------------------------------------------------------------------
// 상담
// ---------------------------------------------------------------------
const SOURCES = ['지인 소개', '네이버 블로그', '맘카페', '인스타그램', '전단지', '재원생 형제', '네이버 플레이스']
const INTERESTS = ['수학', '영어', '수학+영어', '국어', '과학']
const leads: Lead[] = []
const LEAD_PLAN: [LeadStatus, number][] = [['NEW', 6], ['SCHEDULED', 7], ['CONSULTED', 5], ['CONVERTED', 6], ['LOST', 3]]
for (const [status, count] of LEAD_PLAN) {
  for (let i = 0; i < count; i++) {
    const grade = pick(['초6', '중1', '중2', '중3', '고1'])
    const surname = pick(SURNAMES)
    let scheduledAt: string | null = null
    if (status === 'SCHEDULED') {
      const dayOffset = i < 3 ? 0 : between(1, 6)
      scheduledAt = today.add(dayOffset, 'day').hour(pick([14, 15, 16, 17, 18])).minute(pick([0, 30])).toISOString()
    } else if (status !== 'NEW') {
      scheduledAt = today.subtract(between(1, 20), 'day').hour(between(14, 18)).toISOString()
    }
    leads.push({
      id: uid('lead'),
      studentName: surname + pick(GIVEN),
      guardianName: pick(SURNAMES) + pick(PARENT_GIVEN),
      phone: phone(),
      school: pick(SCHOOLS[grade]!),
      grade,
      interest: pick(INTERESTS),
      source: pick(SOURCES),
      status,
      scheduledAt,
      assigneeId: pick(['m-manager', 'm-owner', 'm-staff']),
      createdAt: today.subtract(between(0, 25), 'day').hour(between(9, 21)).toISOString(),
      memo: pick(['내신 대비 문의', '선행 진도 문의', '레벨테스트 희망', '수업 시간 조율 필요', '형제 동시 등록 고려', '']),
    })
  }
}

const consultNotes: ConsultNote[] = []
for (const s of shuffle(students).slice(0, 40)) {
  consultNotes.push({
    id: uid('cn'),
    studentId: s.id,
    leadId: null,
    counselorId: pick(['m-manager', 'm-owner', 'm-park', 'm-choi', 'm-lee']),
    at: today.subtract(between(1, 90), 'day').hour(between(13, 21)).toISOString(),
    channel: pick(['VISIT', 'PHONE', 'PHONE', 'MESSAGE'] as const),
    content: pick([
      '중간고사 결과 공유. 서술형 보완을 위해 주 1회 클리닉 추가 권유.',
      '진도 대비 이해도 양호. 심화반 이동 희망하여 다음 달 레벨테스트 예정.',
      '과제 제출이 늦어 학부모님께 가정 지도 협조 요청.',
      '학교 수행평가 일정으로 이번 주 보강 일정 조율.',
      '영어 독해 속도 개선됨. 단어 시험 점수 꾸준히 상승.',
      '진로 상담(이과 희망). 고등 선행 계획 안내.',
    ]),
  })
}

// ---------------------------------------------------------------------
// 학습
// ---------------------------------------------------------------------
const assignments: Assignment[] = []
const exams: Exam[] = []
for (const cg of classGroups) {
  const roster = enrollments.filter((e) => e.classGroupId === cg.id && !e.endDate)
  for (let i = 0; i < 2; i++) {
    const due = today.add(i === 0 ? between(-6, -1) : between(1, 6), 'day').hour(23).minute(59)
    const isPast = due.isBefore(now)
    assignments.push({
      id: uid('as'),
      classGroupId: cg.id,
      title: pick(['단원평가 오답노트', '워크북 p.42~55', '서술형 10문항', '단어 Day 11~15', '독해 지문 요약', '기출 모의고사 1회']),
      dueAt: due.toISOString(),
      submitted: isPast ? Math.round(roster.length * (0.78 + rand() * 0.2)) : Math.round(roster.length * rand() * 0.6),
      total: roster.length,
    })
  }
  if (chance(0.55) || cg.subjectId === 'sub-math') {
    exams.push({
      id: uid('ex'),
      classGroupId: cg.id,
      name: pick(['9월 월말평가', '단원평가 3단원', '중간고사 대비 모의평가', '10월 주간 테스트']),
      date: today.subtract(between(2, 20), 'day').format('YYYY-MM-DD'),
      maxScore: 100,
      scores: roster.map((e) => ({ studentId: e.studentId, score: chance(0.05) ? null : Math.min(100, Math.max(32, Math.round(78 + (rand() + rand() + rand() - 1.5) * 28))) })),
    })
  }
}

// ---------------------------------------------------------------------
// 커뮤니케이션
// ---------------------------------------------------------------------
const messageTemplates: MessageTemplate[] = [
  { id: 'tpl-invoice', channel: 'ALIMTALK', name: '수강료 청구 안내', content: '[시그마학원] #{학생명} 학생의 #{월}월 수강료 #{금액}원이 청구되었습니다.\n납부기한: #{기한}\n▶ 결제하기: #{결제링크}' },
  { id: 'tpl-absent', channel: 'ALIMTALK', name: '결석 안내', content: '[시그마학원] #{학생명} 학생이 오늘 #{수업명} 수업에 출석하지 않았습니다. 확인 부탁드립니다.' },
  { id: 'tpl-reminder', channel: 'ALIMTALK', name: '미납 안내', content: '[시그마학원] #{학생명} 학생의 #{월}월 수강료가 아직 납부되지 않았습니다. 확인 부탁드립니다.\n▶ 결제하기: #{결제링크}' },
  { id: 'tpl-exam', channel: 'LMS', name: '시험 대비 보강 안내', content: '[시그마학원] 중간고사 대비 주말 보강 수업 안내드립니다.\n일시: #{일시}\n장소: 시그마학원 #{강의실}' },
  { id: 'tpl-event', channel: 'LMS', name: '겨울방학 특강 모집(광고)', content: '(광고)[시그마학원] 겨울방학 특강 모집! 수학·영어 집중반 선착순 마감.\n무료수신거부 080-123-4567' },
]

const messageSends: MessageSend[] = []
const MSG_SEEDS: [MessageSend['channel'], string, string, boolean][] = [
  ['ALIMTALK', '10월 수강료 청구 안내', '전체 재원생 보호자', false],
  ['ALIMTALK', '결석 안내 (자동)', '자동 알림', false],
  ['ALIMTALK', '등원 알림 (자동)', '자동 알림', false],
  ['LMS', '중간고사 대비 주말 보강 안내', '중2·중3 수학반', false],
  ['ALIMTALK', '10월 수강료 미납 안내', '미납 보호자', false],
  ['LMS', '추석 연휴 휴강 안내', '전체 재원생 보호자', false],
  ['SMS', '내일 보강 시간 변경', '고1 수학 내신', false],
  ['LMS', '겨울방학 특강 모집(광고)', '수신 동의 보호자', true],
  ['ALIMTALK', '9월 학습 리포트 발송', '전체 재원생 보호자', false],
]
MSG_SEEDS.forEach(([channel, title, targetLabel, isAd], i) => {
  const total = targetLabel.includes('전체') ? billable.length : targetLabel.includes('자동') ? between(30, 80) : between(12, 45)
  const fail = Math.round(total * rand() * 0.03)
  const unit = channel === 'SMS' ? 1 : channel === 'LMS' ? 3 : 1
  messageSends.push({
    id: uid('msg'),
    channel,
    title,
    content: messageTemplates.find((t) => title.includes(t.name.slice(0, 4)))?.content ?? `[시그마학원] ${title}`,
    isAd,
    targetLabel,
    total,
    success: total - fail,
    fail,
    points: total * unit,
    status: 'DONE',
    createdAt: today.subtract(i * 3 + between(0, 2), 'day').hour(between(9, 19)).toISOString(),
    scheduledAt: null,
    requestedBy: pick(['m-manager', 'm-staff', 'm-owner']),
  })
})
messageSends.unshift({
  id: uid('msg'),
  channel: 'ALIMTALK',
  title: '11월 시간표 변경 안내',
  content: '[시그마학원] 11월부터 일부 반 시간표가 변경됩니다. 자세한 내용은 포털 공지를 확인해 주세요.',
  isAd: false,
  targetLabel: '전체 재원생 보호자',
  total: billable.length,
  success: 0,
  fail: 0,
  points: billable.length,
  status: 'QUEUED',
  createdAt: now.toISOString(),
  scheduledAt: today.add(2, 'day').hour(10).toISOString(),
  requestedBy: 'm-manager',
})

const notices: Notice[] = [
  { id: uid('nt'), title: '11월 시간표 변경 안내', content: '11월 3일(월)부터 중2·중3 수학반 시간이 30분씩 앞당겨집니다.', target: 'ALL', classGroupIds: [], pinned: true, publishedAt: today.subtract(1, 'day').toISOString(), authorId: 'm-manager', views: 96 },
  { id: uid('nt'), title: '중간고사 대비 주말 보강', content: '10/18(토) 10:00~13:00 세미나실에서 진행합니다.', target: 'CLASS', classGroupIds: [classGroups[3]!.id, classGroups[4]!.id], pinned: false, publishedAt: today.subtract(4, 'day').toISOString(), authorId: 'm-lee', views: 41 },
  { id: uid('nt'), title: '추석 연휴 휴강 안내', content: '10/5~10/8 휴강합니다. 보강 일정은 반별로 안내드립니다.', target: 'ALL', classGroupIds: [], pinned: false, publishedAt: today.subtract(16, 'day').toISOString(), authorId: 'm-owner', views: 128 },
  { id: uid('nt'), title: '9월 학습 리포트 발송 완료', content: '학부모 포털 > 학습 메뉴에서 확인하실 수 있습니다.', target: 'ALL', classGroupIds: [], pinned: false, publishedAt: today.subtract(10, 'day').toISOString(), authorId: 'm-manager', views: 87 },
  { id: uid('nt'), title: '겨울방학 특강 사전 예약', content: '12월 둘째 주부터 수학·영어 집중반을 운영합니다.', target: 'ALL', classGroupIds: [], pinned: false, publishedAt: today.subtract(2, 'day').toISOString(), authorId: 'm-owner', views: 52 },
]

// ---------------------------------------------------------------------
// 최근 활동
// ---------------------------------------------------------------------
const activities: Activity[] = []
{
  const recentPayments = [...payments].sort((a, b) => b.paidAt.localeCompare(a.paidAt)).slice(0, 5)
  for (const p of recentPayments) {
    const s = students.find((st) => st.id === p.studentId)!
    activities.push({ id: uid('act'), kind: 'PAYMENT', text: `${s.name} 학생 수강료 ${p.amount.toLocaleString('ko-KR')}원 결제`, at: p.paidAt })
  }
  const recentStudents = students.filter((s) => s.status === 'ENROLLED').sort((a, b) => b.enrolledOn.localeCompare(a.enrolledOn)).slice(0, 3)
  for (const s of recentStudents) activities.push({ id: uid('act'), kind: 'STUDENT', text: `신규 학생 ${s.name}(${s.grade}) 등록`, at: dayjs(s.enrolledOn).hour(15).toISOString() })
  activities.push({ id: uid('act'), kind: 'CONSULT', text: `${leads[7]!.studentName} 학부모 방문 상담 예약`, at: now.subtract(2, 'hour').toISOString() })
  activities.push({ id: uid('act'), kind: 'MESSAGE', text: '11월 시간표 변경 안내 예약 발송 등록', at: now.subtract(40, 'minute').toISOString() })
  activities.sort((a, b) => b.at.localeCompare(a.at))
}

// ---------------------------------------------------------------------
// 플랫폼 (운영 콘솔)
// ---------------------------------------------------------------------
const plans: Plan[] = [
  {
    code: 'BASIC', name: 'Basic', monthlyPrice: 49000, yearlyPrice: 490000, subscribers: 0,
    features: [
      { code: 'STUDENT_LIMIT', label: '재원생', enabled: true, limit: 50 },
      { code: 'STAFF_LIMIT', label: '직원 계정', enabled: true, limit: 2 },
      { code: 'CONSULTATION', label: '상담·입학 관리', enabled: false, limit: null },
      { code: 'LEARNING', label: '학습 관리', enabled: false, limit: null },
      { code: 'CHECKIN', label: '등하원 체크', enabled: false, limit: null },
      { code: 'PAYROLL', label: '근무·급여', enabled: false, limit: null },
      { code: 'MULTI_BRANCH', label: '다지점', enabled: false, limit: null },
    ],
  },
  {
    code: 'STANDARD', name: 'Standard', monthlyPrice: 99000, yearlyPrice: 990000, subscribers: 0,
    features: [
      { code: 'STUDENT_LIMIT', label: '재원생', enabled: true, limit: 200 },
      { code: 'STAFF_LIMIT', label: '직원 계정', enabled: true, limit: 10 },
      { code: 'CONSULTATION', label: '상담·입학 관리', enabled: true, limit: null },
      { code: 'LEARNING', label: '학습 관리', enabled: true, limit: null },
      { code: 'CHECKIN', label: '등하원 체크', enabled: true, limit: null },
      { code: 'PAYROLL', label: '근무·급여', enabled: false, limit: null },
      { code: 'MULTI_BRANCH', label: '다지점', enabled: false, limit: null },
    ],
  },
  {
    code: 'PREMIUM', name: 'Premium', monthlyPrice: 199000, yearlyPrice: 1990000, subscribers: 0,
    features: [
      { code: 'STUDENT_LIMIT', label: '재원생', enabled: true, limit: null },
      { code: 'STAFF_LIMIT', label: '직원 계정', enabled: true, limit: null },
      { code: 'CONSULTATION', label: '상담·입학 관리', enabled: true, limit: null },
      { code: 'LEARNING', label: '학습 관리', enabled: true, limit: null },
      { code: 'CHECKIN', label: '등하원 체크', enabled: true, limit: null },
      { code: 'PAYROLL', label: '근무·급여', enabled: true, limit: null },
      { code: 'MULTI_BRANCH', label: '다지점', enabled: true, limit: 5 },
    ],
  },
]

const ACADEMY_WORDS = ['해법', '청솔', '더함', '에듀플러스', '명문', '수학의길', '이룸', '탑클래스', '정상', '바른', '다온', '스마트', '하이브', '메가', '플랜비', '미래인']
const ACADEMY_TYPES = ['수학학원', '영어학원', '입시학원', '보습학원', '국어논술', '과학학원']
const REGIONS = ['서울 강남구', '서울 송파구', '서울 노원구', '경기 성남시', '경기 용인시', '경기 고양시', '부산 해운대구', '대구 수성구', '인천 연수구', '대전 유성구', '광주 남구']
const tenants: Tenant[] = [
  { id: academy.id, name: academy.name, owner: academy.owner, region: '서울 강남구', planCode: 'STANDARD', status: 'ACTIVE', students: billable.length, mrr: 99000, joinedOn: '2025-03-14', lastActiveAt: now.toISOString() },
]
for (let i = 0; i < 63; i++) {
  const planCode = weighted<Plan['code']>([['BASIC', 46], ['STANDARD', 40], ['PREMIUM', 14]])
  const status = weighted<Tenant['status']>([['ACTIVE', 80], ['TRIAL', 11], ['PAST_DUE', 4], ['SUSPENDED', 2], ['CANCELED', 3]])
  const plan = plans.find((p) => p.code === planCode)!
  tenants.push({
    id: uid('tn'),
    name: `${pick(ACADEMY_WORDS)} ${pick(ACADEMY_TYPES)}`,
    owner: personName(),
    region: pick(REGIONS),
    planCode,
    status,
    students: planCode === 'BASIC' ? between(12, 50) : planCode === 'STANDARD' ? between(45, 190) : between(150, 620),
    mrr: status === 'ACTIVE' || status === 'PAST_DUE' ? plan.monthlyPrice : 0,
    joinedOn: today.subtract(between(3, 560), 'day').format('YYYY-MM-DD'),
    lastActiveAt: now.subtract(between(5, 60 * 24 * 9), 'minute').toISOString(),
  })
}
for (const p of plans) p.subscribers = tenants.filter((t) => t.planCode === p.code && (t.status === 'ACTIVE' || t.status === 'PAST_DUE')).length

const mrrSeries: { month: string; mrr: number; newMrr: number; churnedMrr: number }[] = []
{
  // 12개월 전 현재의 약 45%에서 출발해 현재 MRR에 도달하도록 성장 곡선을 만든다
  const currentMrr = tenants.reduce((sum, t) => sum + t.mrr, 0)
  let prev = 0
  for (let i = 11; i >= 0; i--) {
    const month = today.subtract(i, 'month').format('YYYY-MM')
    const progress = (11 - i) / 11
    const mrr = i === 0 ? currentMrr : Math.round((currentMrr * (0.45 + 0.55 * Math.pow(progress, 1.15)) * (1 + (rand() - 0.5) * 0.03)) / 1000) * 1000
    const churnedMrr = between(0, 3) * 49000
    const newMrr = prev ? Math.max(0, mrr - prev + churnedMrr) : between(4, 8) * 99000
    mrrSeries.push({ month, mrr, newMrr, churnedMrr })
    prev = mrr
  }
}

// ---------------------------------------------------------------------
export const db = reactive({
  members,
  subjects,
  courses,
  classrooms,
  classGroups,
  students,
  enrollments,
  studentTuitions,
  tuitionHistory: [] as TuitionHistory[],
  lessons,
  attendance,
  invoices,
  payments,
  discountPolicies,
  monthlySales,
  monthlyStudents,
  leads,
  consultNotes,
  assignments,
  exams,
  messageTemplates,
  messageSends,
  notices,
  activities,
  plans,
  tenants,
  mrrSeries,
  messagePoints: 4820,
})

export const nextId = uid
export const nextInvoiceNo = (month: string) => `${month}-${String(invoiceSeq++).padStart(4, '0')}`

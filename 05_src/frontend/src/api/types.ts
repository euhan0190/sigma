/**
 * 화면에서 쓰는 데이터 형태. 03_design/03_contracts/04_openapi.yaml 스키마를 따른다.
 * 백엔드 API가 생기면 api/*.ts의 구현만 fetch로 바꾸고 이 타입은 그대로 쓴다.
 */
export type Id = string

export type StudentStatus = 'ENROLLED' | 'PAUSED' | 'WITHDRAWN'
export type Relation = 'MOTHER' | 'FATHER' | 'GRANDPARENT' | 'OTHER'
export type RoleCode = 'OWNER' | 'MANAGER' | 'STAFF' | 'TEACHER'
export type AttendanceStatus = 'PRESENT' | 'LATE' | 'ABSENT' | 'EARLY_LEAVE' | 'EXCUSED'
export type InvoiceStatus = 'UNPAID' | 'PARTIAL' | 'PAID' | 'CANCELED' | 'REFUNDED'
export type PaymentMethod = 'CARD' | 'EASY_PAY' | 'VIRTUAL_ACCOUNT' | 'TRANSFER' | 'CASH'
export type LeadStatus = 'NEW' | 'SCHEDULED' | 'CONSULTED' | 'CONVERTED' | 'LOST'
export type MessageChannel = 'SMS' | 'LMS' | 'ALIMTALK'
export type TenantStatus = 'TRIAL' | 'ACTIVE' | 'PAST_DUE' | 'SUSPENDED' | 'CANCELED'

export interface Guardian {
  id: Id
  name: string
  phone: string
  relation: Relation
  isPrimary: boolean
  portalLinked: boolean
  receiveMarketing: boolean
}

export interface Student {
  id: Id
  studentNo: string
  name: string
  birthDate: string
  gender: 'M' | 'F'
  schoolName: string
  grade: string
  phone: string | null
  email: string | null
  /** 주소 (한 줄) */
  address?: string | null
  status: StudentStatus
  enrolledOn: string
  withdrawnOn: string | null
  statusReason: string | null
  memo: string
  guardians: Guardian[]
}

export interface Member {
  id: Id
  name: string
  roleCode: RoleCode
  subject: string | null
  phone: string
  email: string
  /** 주소·비고 (원장·실장과 본인에게만 보임) */
  address?: string | null
  memo?: string | null
  status: 'ACTIVE' | 'INVITED' | 'DISABLED'
  joinedOn: string
}

export interface Subject {
  id: Id
  name: string
}

export interface Course {
  id: Id
  subjectId: Id
  name: string
  textbook: string
}

export interface Classroom {
  id: Id
  name: string
  capacity: number
}

export interface WeeklySlot {
  dayOfWeek: number
  startTime: string
  endTime: string
  classroomId: Id
}

export interface ClassGroup {
  id: Id
  name: string
  courseId: Id
  subjectId: Id
  grade: string
  teacherId: Id
  capacity: number
  /** 반 기본 수강료 — 배정 시 학생 수강료의 초깃값 */
  tuition: number
  startDate: string
  status: 'ACTIVE' | 'CLOSED'
  schedule: WeeklySlot[]
}

export interface Enrollment {
  id: Id
  studentId: Id
  classGroupId: Id
  startDate: string
  endDate: string | null
}

export interface Lesson {
  id: Id
  classGroupId: Id
  date: string
  startTime: string
  endTime: string
  classroomId: Id
  teacherId: Id
  status: 'SCHEDULED' | 'DONE' | 'CANCELED'
  type: 'REGULAR' | 'MAKEUP'
}

export interface Attendance {
  lessonId: Id
  studentId: Id
  status: AttendanceStatus
  memo: string
}

/**
 * 학생별 수강료 (FR-AC-060). 월 일괄 청구의 금액 기준.
 * 반에 배정하면 반 기본 수강료로 한 줄이 생기고, 학생마다 금액·개별 할인·기간을 바꿀 수 있다.
 */
export interface StudentTuition {
  id: Id
  studentId: Id
  /** null = 반과 무관한 항목 (특강·교재비 등) */
  classGroupId: Id | null
  name: string
  amount: number
  /** 학생 개별(임의) 할인 */
  discount: number
  discountReason: string | null
  /** 청구 시작 월 (YYYY-MM) */
  startMonth: string
  /** 청구 마지막 월 (YYYY-MM). null = 계속 청구 */
  endMonth: string | null
  memo: string | null
}

/** 학생 수강료 변경 이력 */
export interface TuitionHistory {
  tuitionId: Id
  studentId: Id
  name: string
  action: 'CREATE' | 'UPDATE' | 'END' | 'DELETE'
  amount: number
  discount: number
  startMonth: string
  endMonth: string | null
  changedBy: string | null
  changedAt: string
}

export interface InvoiceItem {
  studentTuitionId: Id | null
  classGroupId: Id | null
  description: string
  amount: number
  discount: number
}

export interface Invoice {
  id: Id
  invoiceNo: string
  studentId: Id
  billingMonth: string
  title: string
  gross: number
  discount: number
  total: number
  paid: number
  status: InvoiceStatus
  dueDate: string
  issuedAt: string
  sentAt: string | null
  lastRemindedAt: string | null
  items: InvoiceItem[]
}

export interface Payment {
  id: Id
  invoiceId: Id
  studentId: Id
  method: PaymentMethod
  channel: 'ONLINE' | 'OFFLINE'
  amount: number
  paidAt: string
  status: 'PAID' | 'CANCELED'
}

export interface DiscountPolicy {
  id: Id
  name: string
  kind: 'SIBLING' | 'LONG_TERM' | 'MULTI_CLASS' | 'MANUAL'
  type: 'RATE' | 'AMOUNT'
  value: number
  active: boolean
  appliedCount: number
}

export interface Lead {
  id: Id
  studentName: string
  guardianName: string
  phone: string
  school: string
  grade: string
  interest: string
  source: string
  status: LeadStatus
  scheduledAt: string | null
  assigneeId: Id
  createdAt: string
  memo: string
  /** 등록 전환으로 만든 학생 (없으면 아직 학생 등록 전) */
  convertedStudentId?: Id | null
}

export interface ConsultNote {
  id: Id
  studentId: Id | null
  leadId: Id | null
  counselorId: Id
  at: string
  channel: 'VISIT' | 'PHONE' | 'MESSAGE' | 'ONLINE'
  content: string
}

export interface MessageSend {
  id: Id
  channel: MessageChannel
  title: string
  content: string
  isAd: boolean
  targetLabel: string
  total: number
  success: number
  fail: number
  points: number
  status: 'QUEUED' | 'DONE' | 'CANCELED'
  createdAt: string
  scheduledAt: string | null
  requestedBy: Id
}

export interface MessageTemplate {
  id: Id
  channel: MessageChannel
  name: string
  content: string
}

export interface Notice {
  id: Id
  title: string
  content: string
  target: 'ALL' | 'CLASS'
  classGroupIds: Id[]
  pinned: boolean
  publishedAt: string
  authorId: Id
  views: number
}

export interface Assignment {
  id: Id
  classGroupId: Id
  title: string
  dueAt: string
  submitted: number
  total: number
}

export interface ExamScore {
  studentId: Id
  score: number | null
}

export interface Exam {
  id: Id
  classGroupId: Id
  name: string
  date: string
  maxScore: number
  scores: ExamScore[]
}

export interface Activity {
  id: Id
  kind: 'PAYMENT' | 'STUDENT' | 'CONSULT' | 'ATTENDANCE' | 'MESSAGE'
  text: string
  at: string
}

export interface MonthlySales {
  month: string
  billed: number
  paid: number
}

export interface MonthlyStudents {
  month: string
  enrolled: number
  joined: number
  left: number
}

export interface PlanFeature {
  code: string
  label: string
  enabled: boolean
  limit: number | null
}

export interface Plan {
  code: 'BASIC' | 'STANDARD' | 'PREMIUM'
  name: string
  monthlyPrice: number
  yearlyPrice: number
  features: PlanFeature[]
  subscribers: number
}

export interface Tenant {
  id: Id
  name: string
  owner: string
  region: string
  planCode: Plan['code']
  status: TenantStatus
  students: number
  mrr: number
  joinedOn: string
  lastActiveAt: string
}

/**
 * 수납 API (FR-AC-060~066). OpenAPI operationId: listStudentTuitionSummaries, listStudentTuitions,
 * createStudentTuition, updateStudentTuition, endStudentTuition, deleteStudentTuition,
 * previewMonthlyBatch, runMonthlyBatch, listInvoices, getInvoice, sendInvoices, recordOfflinePayment
 *
 * 수강료는 학생별로 관리한다(student_tuition). 반 수강료는 반 배정 시 초깃값으로만 쓴다.
 */
import { del, get, isReal, post, put, respond } from './client'
import { buildInvoiceItems, db, nextId, nextInvoiceNo, today } from './mock/db'
import { className, classesOf, overdueDays, student } from './lookup'
import type { DiscountPolicy, Invoice, InvoiceStatus, PaymentMethod, StudentStatus, StudentTuition, TuitionHistory } from './types'
import { dayjs } from '@/utils/format'
import * as invoiceReal from './invoiceReal'

/** 청구·수납 실제 API 사용 여부 (학생별 수강료는 'students' 영역) */
const REAL_BILLING = () => isReal('billing')

export interface InvoiceRow extends Invoice {
  studentName: string
  grade: string
  guardianPhone: string
  overdueDays: number
  /** 결제선생 청구서 상태: W 미결제, F 결제완료, C 결제취소, D 파기 (보내지 않았으면 null) */
  payssamState?: 'W' | 'F' | 'C' | 'D' | null
  payssamUrl?: string | null
  payssamSentAt?: string | null
}

function toRow(inv: Invoice): InvoiceRow {
  const s = student(inv.studentId)!
  const unpaid = inv.status === 'UNPAID' || inv.status === 'PARTIAL'
  return {
    ...inv,
    studentName: s.name,
    grade: s.grade,
    guardianPhone: (s.guardians.find((g) => g.isPrimary) ?? s.guardians[0]!).phone,
    overdueDays: unpaid ? overdueDays(inv.dueDate) : 0,
  }
}

export function listInvoices(filter: { month?: string; status?: InvoiceStatus | null; q?: string } = {}): Promise<InvoiceRow[]> {
  if (REAL_BILLING()) return invoiceReal.listInvoices(filter)
  return respond(
    db.invoices
      .filter((i) => !filter.month || i.billingMonth === filter.month)
      .filter((i) => !filter.status || i.status === filter.status)
      .map(toRow)
      .filter((r) => !filter.q || r.studentName.includes(filter.q) || r.invoiceNo.includes(filter.q))
      .sort((a, b) => b.invoiceNo.localeCompare(a.invoiceNo)),
    180,
  )
}

export function billingMonths(): string[] {
  return [...new Set(db.invoices.map((i) => i.billingMonth))].sort().reverse()
}

/** 청구서가 있는 월 (최근 순, 이번 달 포함) */
export function listBillingMonths(): Promise<string[]> {
  if (REAL_BILLING()) return invoiceReal.listBillingMonths()
  return respond(billingMonths())
}

export interface BatchPreviewRow {
  studentId: string
  name: string
  grade: string
  /** 청구될 학생 수강료 항목명 */
  items: string
  gross: number
  discount: number
  total: number
  result: 'CREATE' | 'ALREADY_ISSUED' | 'NO_TUITION'
}

export function previewMonthlyBatch(month: string): Promise<BatchPreviewRow[]> {
  if (REAL_BILLING()) return invoiceReal.previewMonthlyBatch(month)
  const rows = db.students
    .filter((s) => s.status === 'ENROLLED')
    .map((s) => {
      const exists = db.invoices.some((i) => i.studentId === s.id && i.billingMonth === month && i.status !== 'CANCELED')
      const { items, gross, discount, total } = buildInvoiceItems(s.id, month)
      return {
        studentId: s.id,
        name: s.name,
        grade: s.grade,
        items: items.map((i) => i.description).join(', '),
        gross,
        discount,
        total,
        result: (items.length === 0 ? 'NO_TUITION' : exists ? 'ALREADY_ISSUED' : 'CREATE') as BatchPreviewRow['result'],
      }
    })
  return respond(rows, 450)
}

/** studentIds를 주면 그 학생만 청구한다 (개별 청구) */
export function runMonthlyBatch(month: string, dueDate: string, sendNow: boolean, studentIds?: string[]): Promise<{ created: number; skipped: number; total: number }> {
  if (REAL_BILLING()) return invoiceReal.runMonthlyBatch(month, dueDate, sendNow, studentIds)
  let created = 0
  let skipped = 0
  let total = 0
  for (const s of db.students.filter((st) => st.status === 'ENROLLED' && (!studentIds || studentIds.includes(st.id)))) {
    const exists = db.invoices.some((i) => i.studentId === s.id && i.billingMonth === month && i.status !== 'CANCELED')
    const b = buildInvoiceItems(s.id, month)
    if (exists || b.items.length === 0) {
      skipped++
      continue
    }
    db.invoices.push({
      id: nextId('inv'),
      invoiceNo: nextInvoiceNo(month),
      studentId: s.id,
      billingMonth: month,
      title: `${dayjs(`${month}-01`).format('M')}월 수강료`,
      gross: b.gross,
      discount: b.discount,
      total: b.total,
      paid: 0,
      status: 'UNPAID',
      dueDate,
      issuedAt: new Date().toISOString(),
      sentAt: sendNow ? new Date().toISOString() : null,
      lastRemindedAt: null,
      items: b.items,
    })
    created++
    total += b.total
  }
  if (sendNow) db.messagePoints -= created
  return respond({ created, skipped, total }, 900)
}

export function sendInvoices(ids: string[]): Promise<number> {
  if (REAL_BILLING()) return invoiceReal.sendInvoices(ids)
  for (const inv of db.invoices.filter((i) => ids.includes(i.id))) inv.sentAt = new Date().toISOString()
  db.messagePoints -= ids.length
  return respond(ids.length, 400)
}

export function remindInvoices(studentIds: string[]): Promise<number> {
  if (REAL_BILLING()) return invoiceReal.remindInvoices(studentIds)
  const targets = db.invoices.filter((i) => studentIds.includes(i.studentId) && (i.status === 'UNPAID' || i.status === 'PARTIAL'))
  for (const inv of targets) inv.lastRemindedAt = new Date().toISOString()
  db.messagePoints -= studentIds.length
  return respond(studentIds.length, 400)
}

// =====================================================================
// 수납 알림 (학원 설정 > 수납 알림): 발송 방법(문자/알림톡)·기본 문구, 발송 전 확인
// =====================================================================
export type BillingMessageKind = 'INVOICE_SEND' | 'INVOICE_REMIND'
export type MessageChannel = 'SMS' | 'ALIMTALK'

export interface BillingMessageSetting {
  kind: BillingMessageKind
  channel: MessageChannel
  smsContent: string
  alimtalkTemplateCode: string | null
  alimtalkContent: string | null
  /** false면 기본 문구 사용 중 */
  customized: boolean
}

export interface BillingMessageSettings {
  settings: BillingMessageSetting[]
  variables: Record<BillingMessageKind, string[]>
  defaults: Record<BillingMessageKind, string>
  pointBalance: number
}

export interface MessagePreview {
  kind: BillingMessageKind
  /** PAYSSAM = 결제선생이 모바일 청구서 알림톡을 보낸다 (학원 설정 > 결제선생, 쌤포인트 차감) */
  channel: MessageChannel | 'PAYSSAM'
  templateCode: string | null
  template: string
  items: { refId: string; studentName: string; guardianName: string | null; phone: string | null; content: string; sendable: boolean; reason: string | null }[]
  sendable: number
  pointBalance: number
  /** 보낼 건 × 1건 단가 (운영 콘솔 > 메시지 포인트). 결제선생·학원 휴대폰 문자는 0 */
  pointsRequired?: number
}

const MOCK_DEFAULTS: Record<BillingMessageKind, string> = {
  INVOICE_SEND: '[#{학원명}] #{학생명} 학생 #{제목} #{금액}원 청구서를 보내드립니다. 납부기한: #{기한}\n학부모 포털에서 확인: #{포털링크}',
  INVOICE_REMIND: '[#{학원명}] #{학생명} 학생 수강료 #{금액}원이 아직 납부되지 않았습니다. 납부기한: #{기한}. 확인 부탁드립니다.\n#{포털링크}',
}
const MOCK_VARIABLES: Record<BillingMessageKind, string[]> = {
  INVOICE_SEND: ['학원명', '학생명', '보호자명', '제목', '청구번호', '금액', '기한', '포털링크', '결제링크'],
  INVOICE_REMIND: ['학원명', '학생명', '보호자명', '금액', '건수', '기한', '포털링크'],
}
// 예시 데이터: 새로고침하면 기본값으로 돌아간다
const mockMessageSettings: Record<BillingMessageKind, BillingMessageSetting> = {
  INVOICE_SEND: { kind: 'INVOICE_SEND', channel: 'SMS', smsContent: MOCK_DEFAULTS.INVOICE_SEND, alimtalkTemplateCode: null, alimtalkContent: null, customized: false },
  INVOICE_REMIND: { kind: 'INVOICE_REMIND', channel: 'SMS', smsContent: MOCK_DEFAULTS.INVOICE_REMIND, alimtalkTemplateCode: null, alimtalkContent: null, customized: false },
}

export function getBillingMessages(): Promise<BillingMessageSettings> {
  if (REAL_BILLING()) return get<BillingMessageSettings>('/academy/settings/billing-messages')
  return respond({ settings: [mockMessageSettings.INVOICE_SEND, mockMessageSettings.INVOICE_REMIND], variables: MOCK_VARIABLES, defaults: MOCK_DEFAULTS, pointBalance: db.messagePoints })
}

export function saveBillingMessage(kind: BillingMessageKind, input: Pick<BillingMessageSetting, 'channel' | 'smsContent' | 'alimtalkTemplateCode' | 'alimtalkContent'>): Promise<BillingMessageSettings> {
  if (REAL_BILLING()) return put<BillingMessageSettings>(`/academy/settings/billing-messages/${kind}`, input)
  const unknown = [...`${input.smsContent} ${input.alimtalkContent ?? ''}`.matchAll(/#\{([^}]+)\}/g)].map((m) => m[1]!).filter((v) => !MOCK_VARIABLES[kind].includes(v))
  if (unknown.length) return Promise.reject(new Error(`쓸 수 없는 변수입니다: ${unknown.map((v) => `#{${v}}`).join(', ')}`))
  if (input.channel === 'ALIMTALK' && (!input.alimtalkTemplateCode?.trim() || !input.alimtalkContent?.trim())) return Promise.reject(new Error('카카오 알림톡은 승인받은 템플릿 코드와 본문을 모두 입력해야 합니다.'))
  mockMessageSettings[kind] = { kind, ...input, customized: true }
  return getBillingMessages()
}

// ---------------------------------------------------------------------
// 자동 청구·자동 미납 안내 (FR-AC-061, 064)
// ---------------------------------------------------------------------
export interface BillingAutomationSettings {
  autoInvoice: boolean
  /** 매월 청구일 (1~28) */
  invoiceDay: number
  /** 그 달(CURRENT) 또는 다음 달(NEXT, 선납) 청구서 */
  targetMonth: 'CURRENT' | 'NEXT'
  /** 납부기한 = 청구일 + N일 */
  dueDays: number
  /** 만들자마자 청구서 발송 */
  sendOnCreate: boolean
  autoRemind: boolean
  /** 납부기한이 N일 지나면 */
  remindAfterDays: number
  /** 마지막 안내 후 M일마다 */
  remindEveryDays: number
}
export interface BillingAutomationView {
  settings: BillingAutomationSettings
  lastInvoiceRun: string | null
  lastRemindRun: string | null
}
let mockAutomation: BillingAutomationSettings = { autoInvoice: false, invoiceDay: 1, targetMonth: 'CURRENT', dueDays: 7, sendOnCreate: true, autoRemind: false, remindAfterDays: 3, remindEveryDays: 7 }

export function getBillingAutomation(): Promise<BillingAutomationView> {
  if (REAL_BILLING()) return get<BillingAutomationView>('/academy/settings/billing-automation')
  return respond({ settings: { ...mockAutomation }, lastInvoiceRun: null, lastRemindRun: null })
}

export function saveBillingAutomation(input: BillingAutomationSettings): Promise<BillingAutomationView> {
  if (REAL_BILLING()) return put<BillingAutomationView>('/academy/settings/billing-automation', input)
  mockAutomation = { ...input }
  return getBillingAutomation()
}

/** 문구의 #{변수}를 값으로 바꾼다 (화면 미리보기·예시 데이터용) */
export function renderMessage(template: string, values: Record<string, string>) {
  return template.replace(/#\{([^}]+)\}/g, (_, name: string) => values[name] ?? '')
}

function mockPreview(kind: BillingMessageKind, rows: { refId: string; studentId: string; reason: string | null; values: Record<string, string> }[]): MessagePreview {
  const st = mockMessageSettings[kind]
  const template = st.channel === 'ALIMTALK' ? (st.alimtalkContent ?? '') : st.smsContent
  const items = rows.map((r) => {
    const s = student(r.studentId)!
    const g = s.guardians.find((x) => x.isPrimary) ?? s.guardians[0]
    const values = { 학원명: '시그마 수학·영어학원', 학생명: s.name, 보호자명: g?.name ?? '', 포털링크: `${location.origin}${location.pathname}#/portal/invoices`, ...r.values }
    const reason = r.reason ?? (g ? null : '보호자 연락처가 없습니다')
    return { refId: r.refId, studentName: s.name, guardianName: g?.name ?? null, phone: g ? g.phone.replace(/^(\d{3})-?(\d{3,4})-?(\d{4})$/, '$1-****-$3') : null, content: renderMessage(template, values), sendable: !reason, reason }
  })
  return { kind, channel: st.channel, templateCode: st.alimtalkTemplateCode, template, items, sendable: items.filter((i) => i.sendable).length, pointBalance: db.messagePoints, pointsRequired: items.filter((i) => i.sendable).length }
}

/** 청구서 발송 전 확인 (보내지 않음) */
export function previewSendInvoices(ids: string[]): Promise<MessagePreview> {
  if (REAL_BILLING()) return post<MessagePreview>('/academy/invoices/send/preview', { ids })
  return respond(
    mockPreview(
      'INVOICE_SEND',
      db.invoices
        .filter((i) => ids.includes(i.id))
        .map((i) => ({
          refId: i.id,
          studentId: i.studentId,
          reason: i.status === 'CANCELED' ? '취소된 청구서' : i.status === 'PAID' ? '이미 완납된 청구서' : null,
          values: { 제목: i.title, 청구번호: i.invoiceNo, 금액: `${(i.total - i.paid).toLocaleString('ko-KR')}`, 기한: i.dueDate },
        })),
    ),
    200,
  )
}

/** 미납 안내 발송 전 확인 (보내지 않음) */
export function previewReminders(studentIds: string[]): Promise<MessagePreview> {
  if (REAL_BILLING()) return post<MessagePreview>('/academy/invoices/remind/preview', { studentIds })
  return respond(
    mockPreview(
      'INVOICE_REMIND',
      studentIds.map((sid) => {
        const unpaid = db.invoices.filter((i) => i.studentId === sid && (i.status === 'UNPAID' || i.status === 'PARTIAL'))
        return {
          refId: sid,
          studentId: sid,
          reason: unpaid.length ? null : '미납 청구서가 없습니다',
          values: { 금액: unpaid.reduce((s, i) => s + i.total - i.paid, 0).toLocaleString('ko-KR'), 건수: String(unpaid.length), 기한: unpaid.map((i) => i.dueDate).sort()[0] ?? '' },
        }
      }),
    ),
    200,
  )
}

export function recordOfflinePayment(invoiceId: string, method: PaymentMethod, amount: number, paidAt: string): Promise<void> {
  if (REAL_BILLING()) return invoiceReal.recordOfflinePayment(invoiceId, method, amount, paidAt)
  const inv = db.invoices.find((i) => i.id === invoiceId)!
  if (amount > inv.total - inv.paid) return Promise.reject(new Error('남은 청구 금액보다 많이 수납할 수 없습니다.'))
  inv.paid += amount
  inv.status = inv.paid >= inv.total ? 'PAID' : 'PARTIAL'
  db.payments.push({ id: nextId('pay'), invoiceId, studentId: inv.studentId, method, channel: method === 'CASH' || method === 'TRANSFER' ? 'OFFLINE' : 'ONLINE', amount, paidAt, status: 'PAID' })
  db.activities.unshift({ id: nextId('act'), kind: 'PAYMENT', text: `${student(inv.studentId)!.name} 학생 수강료 ${amount.toLocaleString('ko-KR')}원 수납`, at: new Date().toISOString() })
  return respond(undefined, 300)
}

export function cancelInvoice(invoiceId: string): Promise<void> {
  if (REAL_BILLING()) return invoiceReal.cancelInvoice(invoiceId)
  const inv = db.invoices.find((i) => i.id === invoiceId)!
  if (inv.paid > 0) return Promise.reject(new Error('결제된 청구서는 취소할 수 없습니다. 결제 취소 후 진행하세요.'))
  inv.status = 'CANCELED'
  return respond(undefined, 200)
}

export interface OverdueRow {
  studentId: string
  name: string
  grade: string
  guardianName: string
  guardianPhone: string
  invoices: number
  amount: number
  days: number
  lastRemindedAt: string | null
  classes: string
}

export function listOverdue(): Promise<OverdueRow[]> {
  if (REAL_BILLING()) return invoiceReal.listOverdue()
  const map = new Map<string, OverdueRow>()
  for (const inv of db.invoices.filter((i) => i.status === 'UNPAID' || i.status === 'PARTIAL')) {
    const s = student(inv.studentId)!
    const g = s.guardians.find((x) => x.isPrimary) ?? s.guardians[0]!
    const row = map.get(s.id) ?? { studentId: s.id, name: s.name, grade: s.grade, guardianName: g.name, guardianPhone: g.phone, invoices: 0, amount: 0, days: 0, lastRemindedAt: null, classes: classesOf(s.id).map((c) => c.name).join(', ') }
    row.invoices++
    row.amount += inv.total - inv.paid
    row.days = Math.max(row.days, overdueDays(inv.dueDate))
    if (inv.lastRemindedAt && (!row.lastRemindedAt || inv.lastRemindedAt > row.lastRemindedAt)) row.lastRemindedAt = inv.lastRemindedAt
    map.set(s.id, row)
  }
  return respond([...map.values()].sort((a, b) => b.days - a.days || b.amount - a.amount))
}

export function listPayments(month?: string): Promise<invoiceReal.PaymentRow[]> {
  if (REAL_BILLING()) return invoiceReal.listPayments(month)
  return respond(
    db.payments
      .filter((p) => !month || p.paidAt.startsWith(month))
      .map((p) => {
        const inv = db.invoices.find((i) => i.id === p.invoiceId)!
        return { ...p, studentName: student(p.studentId)!.name, invoiceNo: inv.invoiceNo, title: inv.title }
      })
      .sort((a, b) => b.paidAt.localeCompare(a.paidAt)),
  )
}

// =====================================================================
// 학생별 수강료 (FR-AC-060)
// =====================================================================
const monthOf = (date: string) => date.slice(0, 7)
const isActiveIn = (t: StudentTuition, month: string) => t.startMonth <= month && (!t.endMonth || t.endMonth >= month)
const OPEN_END = '9999-12'
/** 학생 수강료 API는 학생 API와 함께 실제 백엔드로 연결된다 */
const REAL = () => isReal('students')
const tuitionPath = (studentId: string, id?: string) => `/academy/students/${studentId}/tuitions${id ? `/${id}` : ''}`

function recordHistory(t: StudentTuition, action: TuitionHistory['action']) {
  db.tuitionHistory.unshift({ tuitionId: t.id, studentId: t.studentId, name: t.name, action, amount: t.amount, discount: t.discount, startMonth: t.startMonth, endMonth: t.endMonth, changedBy: '나', changedAt: new Date().toISOString() })
}

export interface StudentTuitionSummary {
  studentId: string
  name: string
  grade: string
  status: StudentStatus
  classes: string
  /** 이번 달 유효한 항목 수 */
  itemCount: number
  amount: number
  /** 학생 개별 할인 합계 (자동 할인 정책은 청구 시 추가로 적용) */
  discount: number
  net: number
  /** 반 기본 수강료와 다르게 정한 항목이 있는지 */
  customized: boolean
  /** 수강 중인 반인데 수강료가 없는 반 */
  missingClasses: string[]
}

/** 학생별 수강료 현황 (이번 달 기준) */
export function listStudentTuitionSummaries(filter: { q?: string; grade?: string | null; includeInactive?: boolean } = {}): Promise<StudentTuitionSummary[]> {
  if (REAL()) {
    const q = new URLSearchParams({ q: filter.q?.trim() ?? '', grade: filter.grade ?? '', includeInactive: String(!!filter.includeInactive) })
    return get<StudentTuitionSummary[]>(`/academy/student-tuitions?${q}`)
  }
  const month = currentMonth()
  const rows = db.students
    .filter((s) => filter.includeInactive || s.status === 'ENROLLED')
    .filter((s) => !filter.grade || s.grade === filter.grade)
    .filter((s) => !filter.q || s.name.includes(filter.q) || s.studentNo.includes(filter.q))
    .map((s) => {
      const active = db.studentTuitions.filter((t) => t.studentId === s.id && isActiveIn(t, month))
      const classes = classesOf(s.id)
      const amount = active.reduce((sum, t) => sum + t.amount, 0)
      const discount = active.reduce((sum, t) => sum + t.discount, 0)
      return {
        studentId: s.id,
        name: s.name,
        grade: s.grade,
        status: s.status,
        classes: classes.map((c) => c.name).join(', '),
        itemCount: active.length,
        amount,
        discount,
        net: amount - discount,
        customized: active.some((t) => t.discount > 0 || !t.classGroupId || t.amount !== db.classGroups.find((c) => c.id === t.classGroupId)?.tuition),
        missingClasses: classes.filter((c) => !active.some((t) => t.classGroupId === c.id)).map((c) => c.name),
      }
    })
  return respond(rows, 160)
}

export interface StudentTuitionRow extends StudentTuition {
  className: string | null
  /** 반 기본 수강료 (반과 연결된 항목만) */
  defaultAmount: number | null
  state: 'ACTIVE' | 'SCHEDULED' | 'ENDED'
}

export interface StudentTuitionList {
  items: StudentTuitionRow[]
  /** 수강 중인 반 (수강료가 없는 반을 찾는 데 씀) */
  enrolledClasses: { id: string; name: string; tuition: number }[]
}

/** 한 학생의 수강료 항목 전체 (진행 중 → 예정 → 종료 순) */
export function listStudentTuitions(studentId: string): Promise<StudentTuitionList> {
  if (REAL()) return get<StudentTuitionList>(tuitionPath(studentId))
  const month = currentMonth()
  const order = { ACTIVE: 0, SCHEDULED: 1, ENDED: 2 }
  const rows = db.studentTuitions
    .filter((t) => t.studentId === studentId)
    .map((t) => {
      const cg = t.classGroupId ? db.classGroups.find((c) => c.id === t.classGroupId) : undefined
      const state: StudentTuitionRow['state'] = t.endMonth && t.endMonth < month ? 'ENDED' : t.startMonth > month ? 'SCHEDULED' : 'ACTIVE'
      return { ...t, className: cg?.name ?? null, defaultAmount: cg?.tuition ?? null, state }
    })
    .sort((a, b) => order[a.state] - order[b.state] || a.startMonth.localeCompare(b.startMonth))
  return respond({ items: rows, enrolledClasses: classesOf(studentId).map((c) => ({ id: c.id, name: c.name, tuition: c.tuition })) }, 120)
}

/** 학생 수강료 변경 이력 (최근 순) */
export function listTuitionHistory(studentId: string): Promise<TuitionHistory[]> {
  if (REAL()) return get<TuitionHistory[]>(`${tuitionPath(studentId)}/history`)
  return respond(db.tuitionHistory.filter((h) => h.studentId === studentId))
}

export type StudentTuitionInput = Pick<StudentTuition, 'classGroupId' | 'name' | 'amount' | 'discount' | 'discountReason' | 'startMonth' | 'endMonth' | 'memo'>

function validateTuition(studentId: string, input: StudentTuitionInput, selfId?: string): string | null {
  if (!input.name.trim()) return '항목명을 입력하세요.'
  if (input.amount < 0) return '수강료는 0원 이상이어야 합니다.'
  if (input.discount < 0 || input.discount > input.amount) return '개별 할인은 수강료보다 클 수 없습니다.'
  if (input.discount > 0 && !input.discountReason?.trim()) return '개별 할인 사유를 입력하세요.'
  if (input.endMonth && input.endMonth < input.startMonth) return '종료 월이 시작 월보다 빠릅니다.'
  if (input.classGroupId) {
    const overlap = db.studentTuitions.some(
      (t) =>
        t.id !== selfId &&
        t.studentId === studentId &&
        t.classGroupId === input.classGroupId &&
        t.startMonth <= (input.endMonth ?? OPEN_END) &&
        (t.endMonth ?? OPEN_END) >= input.startMonth,
    )
    if (overlap) return '같은 반 수강료가 이미 같은 기간에 등록되어 있습니다.'
  }
  return null
}

const normalize = (input: StudentTuitionInput) => ({ ...input, name: input.name.trim(), discountReason: input.discount ? (input.discountReason?.trim() ?? null) : null, memo: input.memo?.trim() || null })

export function createStudentTuition(studentId: string, input: StudentTuitionInput): Promise<void> {
  if (REAL()) return post(tuitionPath(studentId), input).then(() => undefined)
  const error = validateTuition(studentId, input)
  if (error) return Promise.reject(new Error(error))
  const created: StudentTuition = { ...normalize(input), id: nextId('tu'), studentId }
  db.studentTuitions.push(created)
  recordHistory(created, 'CREATE')
  return respond(undefined, 200)
}

export function updateStudentTuition(studentId: string, id: string, input: StudentTuitionInput): Promise<void> {
  if (REAL()) return put(tuitionPath(studentId, id), input).then(() => undefined)
  const t = db.studentTuitions.find((x) => x.id === id)!
  const error = validateTuition(t.studentId, input, id)
  if (error) return Promise.reject(new Error(error))
  Object.assign(t, normalize(input))
  recordHistory(t, 'UPDATE')
  return respond(undefined, 180)
}

/** 청구 종료: 지정한 월까지만 청구한다 (이미 발행된 청구서는 바뀌지 않음) */
export function endStudentTuition(studentId: string, id: string, endMonth: string): Promise<void> {
  if (REAL()) return post(`${tuitionPath(studentId, id)}/end`, { endMonth }).then(() => undefined)
  const t = db.studentTuitions.find((x) => x.id === id)!
  if (endMonth < t.startMonth) return Promise.reject(new Error('종료 월이 시작 월보다 빠릅니다.'))
  t.endMonth = endMonth
  recordHistory(t, 'END')
  return respond(undefined, 150)
}

/** 한 번도 청구되지 않은 항목만 지울 수 있다. 청구된 항목은 청구 종료로 처리한다. */
export function deleteStudentTuition(studentId: string, id: string): Promise<void> {
  if (REAL()) return del(tuitionPath(studentId, id))
  if (db.invoices.some((i) => i.items.some((it) => it.studentTuitionId === id))) {
    return Promise.reject(new Error('이미 청구된 수강료는 삭제할 수 없습니다. 청구 종료로 처리하세요.'))
  }
  const index = db.studentTuitions.findIndex((x) => x.id === id)
  recordHistory(db.studentTuitions[index]!, 'DELETE')
  db.studentTuitions.splice(index, 1)
  return respond(undefined, 150)
}

/** 학생의 청구 월 예상 금액 (자동 할인 정책 포함). 청구 계산 API가 아직 없는 실제 API 모드에서는 null */
export function estimateStudentInvoice(studentId: string, month = nextMonth()) {
  if (REAL()) return Promise.resolve(null)
  return respond({ month, ...buildInvoiceItems(studentId, month) }, 100)
}

/** 휴원·퇴원 시 그 달까지만 청구하도록 진행 중인 학생 수강료를 끝낸다 */
export function endAllTuitions(studentId: string, effectiveOn: string) {
  const month = monthOf(effectiveOn)
  for (const t of db.studentTuitions.filter((x) => x.studentId === studentId && (x.endMonth ?? OPEN_END) > month)) {
    t.endMonth = t.startMonth > month ? t.startMonth : month
    recordHistory(t, 'END')
  }
}

// =====================================================================
// 반 기본 수강료·할인 정책
// =====================================================================
export interface ClassTuitionRow {
  id: string
  name: string
  /** 예시 데이터에만 있음 */
  grade?: string
  tuition: number
  billingType: string
  students: number
  differs: number
}

export function getTuitionSettings(): Promise<{ classes: ClassTuitionRow[]; discounts: DiscountPolicy[] }> {
  if (REAL()) {
    return Promise.all([get<ClassTuitionRow[]>('/academy/tuition/class-groups'), listDiscountPolicies()]).then(([classes, discounts]) => ({
      classes: classes.map((c) => ({ ...c, billingType: c.billingType === 'MONTHLY' ? '월정액' : c.billingType })),
      discounts,
    }))
  }
  const month = currentMonth()
  return respond({
    classes: db.classGroups.map((c) => {
      const active = db.studentTuitions.filter((t) => t.classGroupId === c.id && isActiveIn(t, month))
      return { id: c.id, name: c.name, grade: c.grade, tuition: c.tuition, billingType: '월정액', students: active.length, differs: active.filter((t) => t.amount !== c.tuition).length }
    }),
    discounts: db.discountPolicies,
  })
}

/** 반 기본 수강료 변경. applyToStudents면 기본값 그대로 쓰던 학생 수강료도 함께 바꾼다. */
export function updateTuition(classGroupId: string, tuition: number, applyToStudents = false): Promise<number> {
  if (REAL()) return put<{ changed: number }>(`/academy/class-groups/${classGroupId}/tuition`, { amount: tuition, applyToStudents }).then((r) => r.changed)
  const cg = db.classGroups.find((c) => c.id === classGroupId)!
  let changed = 0
  if (applyToStudents) {
    for (const t of db.studentTuitions.filter((x) => x.classGroupId === classGroupId && x.amount === cg.tuition && (x.endMonth ?? OPEN_END) >= currentMonth())) {
      t.amount = tuition
      t.discount = Math.min(t.discount, tuition)
      recordHistory(t, 'UPDATE')
      changed++
    }
  }
  cg.tuition = tuition
  return respond(changed, 150)
}

// =====================================================================
// 할인 정책 (FR-AC-060): 자동 할인(형제·장기·다과목)은 월 일괄 청구 때 적용, 임의 할인(MANUAL)은 학생 개별 할인의 기준
// =====================================================================
export type DiscountPolicyInput = Pick<DiscountPolicy, 'name' | 'kind' | 'type' | 'value'>

export const DISCOUNT_KIND: Record<DiscountPolicy['kind'], { label: string; auto: boolean; rule: string }> = {
  SIBLING: { label: '형제 할인', auto: true, rule: '같은 보호자에 연결된 다른 재원생이 있으면 첫 항목에 적용' },
  LONG_TERM: { label: '장기 수강', auto: true, rule: '등록 1년 이상이면 첫 항목에 적용 (정률은 청구 합계 기준)' },
  MULTI_CLASS: { label: '다과목 수강', auto: true, rule: '반 수강료가 2개 이상이면 두 번째 반 항목에 적용' },
  MANUAL: { label: '임의 할인', auto: false, rule: '자동 적용되지 않음 · 학생별 수강료의 개별 할인을 정할 때 선택' },
}

export function listDiscountPolicies(): Promise<DiscountPolicy[]> {
  if (REAL()) return get<DiscountPolicy[]>('/academy/discount-policies')
  return respond(db.discountPolicies)
}

function validateDiscount(input: DiscountPolicyInput): string | null {
  if (!input.name.trim()) return '할인 이름을 입력하세요.'
  if (input.value <= 0) return '할인 값은 0보다 커야 합니다.'
  if (input.type === 'RATE' && input.value > 100) return '정률 할인은 100% 이하입니다.'
  return null
}

export function createDiscountPolicy(input: DiscountPolicyInput): Promise<void> {
  if (REAL()) return post('/academy/discount-policies', input).then(() => undefined)
  const error = validateDiscount(input)
  if (error) return Promise.reject(new Error(error))
  db.discountPolicies.push({ ...input, name: input.name.trim(), id: nextId('dc'), active: true, appliedCount: 0 })
  return respond(undefined, 150)
}

export function updateDiscountPolicy(id: string, input: DiscountPolicyInput): Promise<void> {
  if (REAL()) return put(`/academy/discount-policies/${id}`, input).then(() => undefined)
  const error = validateDiscount(input)
  if (error) return Promise.reject(new Error(error))
  Object.assign(db.discountPolicies.find((d) => d.id === id)!, { ...input, name: input.name.trim() })
  return respond(undefined, 150)
}

export function deleteDiscountPolicy(id: string): Promise<void> {
  if (REAL()) return del(`/academy/discount-policies/${id}`)
  db.discountPolicies.splice(db.discountPolicies.findIndex((d) => d.id === id), 1)
  return respond(undefined, 120)
}

/** 켜기·끄기. 다음 월 일괄 청구부터 반영된다 */
export function toggleDiscount(id: string, active: boolean): Promise<void> {
  if (REAL()) return put(`/academy/discount-policies/${id}/active`, { active }).then(() => undefined)
  db.discountPolicies.find((d) => d.id === id)!.active = active
  return respond(undefined, 120)
}

/** 임의 할인 정책을 학생 수강료 금액에 적용했을 때의 할인액 (정률은 1,000원 단위 반올림, 수강료를 넘지 않음) */
export function discountAmountOf(policy: Pick<DiscountPolicy, 'type' | 'value'>, amount: number) {
  const raw = policy.type === 'RATE' ? Math.round((amount * policy.value) / 100 / 1000) * 1000 : policy.value
  return Math.min(amount, raw)
}

export function invoiceItemsText(inv: Invoice) {
  return inv.items.map((i) => i.description || className(i.classGroupId)).join(', ')
}

export const currentMonth = () => today.format('YYYY-MM')
export const nextMonth = () => today.add(1, 'month').format('YYYY-MM')

// =====================================================================
// 월별 수납: 해당 월 학생별 받아야 할 수강료 → 납부금액(기본 = 수강료, 수정 가능)으로 납부완료 처리
// 백엔드: InvoiceController /billing/collections
// =====================================================================
export type CollectState = 'NO_TUITION' | 'NOT_ISSUED' | 'UNPAID' | 'PARTIAL' | 'PAID'
export interface CollectRow {
  studentId: string
  studentNo: string
  name: string
  grade: string
  items: string
  /** 받아야 할 수강료 */
  tuition: number
  /** 받은 금액 */
  paid: number
  /** 납부완료 때 감액한 금액 (수납 조정) */
  adjusted: number
  state: CollectState
  invoiceId: string | null
  paidAt: string | null
  /** 현금영수증 발행 여부 */
  cashReceipt: boolean
  /** 현금영수증을 발행한 수납 금액 */
  cashReceiptAmount: number
}

export function listCollections(month: string): Promise<CollectRow[]> {
  if (REAL_BILLING()) return get<CollectRow[]>(`/academy/billing/collections?month=${month}`)
  return respond([])
}

export function collectPayment(input: { month: string; studentId: string; amount: number; method: PaymentMethod; paidAt?: string; cashReceipt?: boolean }): Promise<CollectRow> {
  if (REAL_BILLING()) return post<CollectRow>('/academy/billing/collections', input)
  return Promise.reject(new Error('예시 데이터에서는 월별 수납을 처리할 수 없습니다.'))
}

/** 납부완료 취소 (잘못 입력했을 때): 현장 수납·수납 조정을 되돌려 미납으로 */
export function cancelCollection(invoiceId: string): Promise<CollectRow> {
  if (REAL_BILLING()) return post<CollectRow>('/academy/billing/collections/cancel', { invoiceId })
  return Promise.reject(new Error('예시 데이터에서는 처리할 수 없습니다.'))
}

/** 납부완료된 달의 현금영수증 발행 여부 체크·해제 */
export function setCashReceipt(invoiceId: string, issued: boolean): Promise<CollectRow> {
  if (REAL_BILLING()) return put<CollectRow>('/academy/billing/collections/cash-receipt', { invoiceId, issued })
  return Promise.reject(new Error('예시 데이터에서는 처리할 수 없습니다.'))
}

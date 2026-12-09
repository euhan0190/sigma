/**
 * 상단 알림(종 아이콘). 백엔드: NotificationController — 실제 데이터로 "지금 확인할 일"을 만들고 직원별 읽음만 저장한다.
 * 알림 키에 상황(건수·날짜)이 들어가므로 상황이 바뀌면 새 알림으로 다시 보인다.
 */
import { get, isReal, post, respond } from './client'
import { db, today } from './mock/db'
import { overdueDays } from './lookup'

const REAL = isReal('dashboard')

export type NotificationSeverity = 'CRITICAL' | 'WARNING' | 'INFO'

export interface AppNotification {
  key: string
  code: string
  severity: NotificationSeverity
  title: string
  body: string
  /** 눌렀을 때 이동할 화면 */
  link: string
  at: string | null
  read: boolean
}

export interface NotificationInbox {
  unread: number
  items: AppNotification[]
}

// 예시 데이터: 읽음 표시는 새로고침하면 사라진다
const mockRead = new Set<string>()

function mockInbox(): NotificationInbox {
  const items: Omit<AppNotification, 'read'>[] = []
  const month = today.format('YYYY-MM')

  const overdue = db.invoices.filter((i) => (i.status === 'UNPAID' || i.status === 'PARTIAL') && overdueDays(i.dueDate) > 0)
  const overdueStudents = new Set(overdue.map((i) => i.studentId)).size
  if (overdueStudents) {
    const amount = overdue.reduce((s, i) => s + i.total - i.paid, 0)
    items.push({ key: `INVOICE_OVERDUE:${today.format('YYYY-MM-DD')}:${overdueStudents}`, code: 'INVOICE_OVERDUE', severity: 'WARNING', title: `미납 학생 ${overdueStudents}명`, body: `납부기한이 지난 수강료가 ${amount.toLocaleString('ko-KR')}원 있습니다. 미납 관리에서 독촉 알림을 보낼 수 있습니다.`, link: '/billing/collect?tab=overdue', at: null })
  }

  const noTuition = db.students.filter(
    (s) => s.status === 'ENROLLED' && !db.studentTuitions.some((t) => t.studentId === s.id && t.startMonth <= month && (!t.endMonth || t.endMonth >= month)),
  ).length
  if (noTuition) {
    items.push({ key: `TUITION_MISSING:${month}:${noTuition}`, code: 'TUITION_MISSING', severity: 'WARNING', title: `수강료 미등록 재원생 ${noTuition}명`, body: '수강료가 없는 학생은 월 일괄 청구에서 빠집니다. 학생별 수강료를 등록하세요.', link: '/billing/tuition', at: null })
  }

  const failed = db.messageSends.filter((m) => m.fail > 0 && today.diff(m.createdAt, 'day') <= 7)
  const failedCount = failed.reduce((s, m) => s + m.fail, 0)
  if (failedCount) {
    items.push({ key: `MESSAGE_FAILED:${failed[0]!.id}`, code: 'MESSAGE_FAILED', severity: 'CRITICAL', title: `메시지 발송 실패 ${failedCount}건`, body: '최근 7일 동안 보호자에게 가지 못한 문자·알림톡이 있습니다. 번호와 발송 결과를 확인하세요.', link: '/messages/history', at: failed[0]!.createdAt })
  }

  if (db.messagePoints < 300) {
    items.push({ key: `POINTS_LOW:${db.messagePoints <= 0 ? 'EMPTY' : 'LOW'}`, code: 'POINTS_LOW', severity: db.messagePoints <= 0 ? 'CRITICAL' : 'WARNING', title: `메시지 포인트 ${db.messagePoints}P 남음`, body: '포인트가 부족하면 자동 알림이 발송되지 않습니다.', link: '/messages/send', at: null })
  }

  const consults = db.leads.filter((l) => l.status === 'SCHEDULED' && l.scheduledAt && today.isSame(l.scheduledAt, 'day')).length
  if (consults) {
    items.push({ key: `CONSULT_TODAY:${today.format('YYYY-MM-DD')}:${consults}`, code: 'CONSULT_TODAY', severity: 'INFO', title: `오늘 상담 예약 ${consults}건`, body: '상담 보드에서 예약 시간과 담당자를 확인하세요.', link: '/consultations', at: null })
  }

  const order = { CRITICAL: 0, WARNING: 1, INFO: 2 }
  const withRead = items.sort((a, b) => order[a.severity] - order[b.severity]).map((n) => ({ ...n, read: mockRead.has(n.key) }))
  return { unread: withRead.filter((n) => !n.read).length, items: withRead }
}

export function getNotifications(): Promise<NotificationInbox> {
  if (REAL) return get<NotificationInbox>('/academy/notifications')
  return respond(mockInbox(), 80)
}

/** 읽음 표시. 바뀐 알림함을 돌려준다 */
export function markNotificationsRead(keys: string[]): Promise<NotificationInbox> {
  if (REAL) return post<NotificationInbox>('/academy/notifications/read', { keys })
  keys.forEach((k) => mockRead.add(k))
  return respond(mockInbox(), 60)
}

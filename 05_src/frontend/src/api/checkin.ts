/**
 * 등하원 — 출결 등록 앱(키패드), 출결 관리 > 등하원 현황, 학원 설정 > 등하원 알림.
 * 백엔드: CheckinController, CheckinNotifySettings (FR-AC-041, 042, 102)
 * 개발 모드(VITE_REAL_APIS에 attendance 없음)에서는 예시 데이터로 동작한다.
 */
import { del, get, isReal, post, put, respond, ApiError } from './client'
import { db } from './mock/db'

const REAL = isReal('attendance')

export type Direction = 'IN' | 'OUT'
export type NotifyChannel = 'NONE' | 'SMS' | 'ALIMTALK'
/** 알림 표시: 꺼짐 / 건너뜀 / 발송 중 / 발송 완료 / 발송 실패 */
export type NotifyState = 'OFF' | 'SKIPPED' | 'SENDING' | 'SENT' | 'FAILED'

export interface CheckinLookup {
  studentId: string
  studentNo: string
  name: string
  grade: string | null
  lastDirection: Direction | null
  lastCheckedAt: string | null
  suggested: Direction
  /** 하원 시 오늘 학습 등록 (학원 설정 > 출결 설정) */
  studyOnCheckout: StudyOnCheckout
}

/** 하원 시 오늘 학습 등록: 필수 / 선택 / 사용 안 함 */
export type StudyOnCheckout = 'REQUIRED' | 'OPTIONAL' | 'OFF'
export interface CheckinSetting {
  studyOnCheckout: StudyOnCheckout
}

export interface CheckinResult {
  id: string
  studentId: string
  studentName: string
  direction: Direction
  checkedAt: string
  duplicate: boolean
  notifyStatus: 'OFF' | 'QUEUED' | 'SKIPPED'
  notifyMessage: string | null
  lessons: { className: string; status: string }[]
  /** 하원 시: '출결화면 표기'를 켠 진행 중 포인트 이벤트 (학습 관리 > 이벤트관리) */
  points?: CheckoutPoint[]
}

export interface CheckoutPoint {
  eventId: string
  eventName: string
  endDate: string
  /** 현재 포인트 */
  points: number
  /** 기준 포인트: 다음 선물 구간의 시작 점수 (모두 넘었으면 받은 구간) */
  basisPoints: number | null
  gift: string | null
  nextGift: string | null
  /** 이벤트 기간 누적 출결 포인트 */
  attendancePoints: number
  assignmentPoints: number
  specialPoints: number
  todayAttendancePoints: number
}

export interface RecentCheckin {
  id: string
  name: string
  studentNo: string
  direction: Direction
  checkedAt: string
  notifyState: NotifyState
}

export interface BoardStudent {
  studentId: string
  studentNo: string
  name: string
  grade: string | null
  state: 'NOT_ARRIVED' | 'IN' | 'OUT'
  checkInAt: string | null
  checkOutAt: string | null
}

export interface BoardEvent {
  id: string
  studentId: string
  studentNo: string
  name: string
  grade: string | null
  direction: Direction
  method: 'KEYPAD' | 'MANUAL' | 'QR'
  checkedAt: string
  notifyStatus: 'OFF' | 'QUEUED' | 'SKIPPED'
  notifyMessage: string | null
  messageStatus: string | null
  messageError: string | null
  checkedBy: string | null
  /** 보호자 알림 발송 ID */
  messageSendId?: string | null
  /** 알림이 실패했고 아직 다시 보내지 않았으면 true */
  resendable?: boolean
  /** 실패한 알림을 다시 보냈음 (상태는 재발송 결과) */
  resent?: boolean
}

export interface CheckinBoard {
  date: string
  enrolled: number
  arrived: number
  present: number
  left: number
  notifyChannel: NotifyChannel
  students: BoardStudent[]
  events: BoardEvent[]
}

export interface CheckinNotifySetting {
  channel: NotifyChannel
  checkInContent: string
  checkOutContent: string
  checkInTemplateCode: string | null
  checkOutTemplateCode: string | null
  variables: string[]
  pointBalance: number
}

/** 이벤트의 최종 알림 상태 */
export function notifyStateOf(e: Pick<BoardEvent, 'notifyStatus' | 'messageStatus'>): NotifyState {
  if (e.notifyStatus === 'OFF') return 'OFF'
  if (e.notifyStatus === 'SKIPPED' || !e.messageStatus) return 'SKIPPED'
  if (e.messageStatus === 'DONE') return 'SENT'
  if (e.messageStatus === 'FAILED' || e.messageStatus === 'CANCELED') return 'FAILED'
  return 'SENDING'
}

export const NOTIFY_LABEL: Record<NotifyState, { label: string; tone: 'good' | 'warning' | 'critical' | 'neutral' | 'info' }> = {
  OFF: { label: '알림 꺼짐', tone: 'neutral' },
  SKIPPED: { label: '알림 안 보냄', tone: 'warning' },
  SENDING: { label: '알림 발송 중', tone: 'info' },
  SENT: { label: '알림 발송', tone: 'good' },
  FAILED: { label: '알림 실패', tone: 'critical' },
}

// =====================================================================
// 실제 API
// =====================================================================
export function lookupStudent(studentNo: string): Promise<CheckinLookup> {
  if (REAL) return get<CheckinLookup>(`/academy/checkin/lookup?studentNo=${encodeURIComponent(studentNo)}`)
  return mockLookup(studentNo)
}

/** 출결 등록 앱 'Event' 화면: 표시하는 이벤트(기간)와, 그 이벤트들 포인트를 합친 전체 순위 (이름은 가림, 선물은 보이지 않음) */
export interface KioskEvent {
  id: string
  name: string
  startDate: string
  endDate: string
  targetCount: number
}
export interface KioskBoard {
  events: KioskEvent[]
  ranking: { rank: number; name: string; points: number }[]
}

export function kioskEvents(): Promise<KioskBoard> {
  if (REAL) return get<KioskBoard>('/academy/checkin/events')
  return Promise.resolve({ events: [], ranking: [] })
}

export function checkin(studentNo: string, direction: Direction, method: 'KEYPAD' | 'MANUAL' = 'KEYPAD'): Promise<CheckinResult> {
  if (REAL) return post<CheckinResult>('/academy/checkins', { studentNo, direction, method })
  return mockCheckin(studentNo, direction, method)
}

export function recentCheckins(): Promise<RecentCheckin[]> {
  if (REAL) return get<RecentCheckin[]>('/academy/checkins/recent')
  return respond(
    mockLogs.slice(0, 15).map((l) => ({ id: l.id, name: maskName(l.name), studentNo: l.studentNo, direction: l.direction, checkedAt: l.checkedAt, notifyState: notifyStateOf(l) })),
  )
}

export function getCheckinBoard(date?: string): Promise<CheckinBoard> {
  if (REAL) return get<CheckinBoard>(`/academy/checkins${date ? `?date=${date}` : ''}`)
  return mockBoard(date)
}

export function deleteCheckin(id: string): Promise<void> {
  if (REAL) return del<void>(`/academy/checkins/${id}`)
  const i = mockLogs.findIndex((l) => l.id === id)
  if (i >= 0) mockLogs.splice(i, 1)
  return respond(undefined)
}

export function getCheckinNotifySetting(): Promise<CheckinNotifySetting> {
  if (REAL) return get<CheckinNotifySetting>('/academy/settings/checkin-notify')
  return respond({ ...mockSetting, pointBalance: db.messagePoints })
}

export function saveCheckinNotifySetting(input: Omit<CheckinNotifySetting, 'variables' | 'pointBalance'>): Promise<CheckinNotifySetting> {
  if (REAL) return put<CheckinNotifySetting>('/academy/settings/checkin-notify', input)
  const unknown = [...`${input.checkInContent} ${input.checkOutContent}`.matchAll(/#\{([^{}]{1,30})}/g)].map((m) => m[1]!).filter((v) => !VARIABLES.includes(v))
  if (unknown.length) return Promise.reject(new Error(`쓸 수 없는 변수입니다: ${unknown.map((v) => `#{${v}}`).join(', ')}`))
  if (input.channel === 'ALIMTALK' && (!input.checkInTemplateCode || !input.checkOutTemplateCode)) return Promise.reject(new Error('카카오 알림톡은 등원·하원 템플릿 코드를 모두 입력해야 합니다.'))
  Object.assign(mockSetting, input)
  return respond({ ...mockSetting, pointBalance: db.messagePoints })
}

export function getCheckinSetting(): Promise<CheckinSetting> {
  if (REAL) return get<CheckinSetting>('/academy/settings/checkin')
  return respond({ ...mockCheckinSetting })
}

export function saveCheckinSetting(input: CheckinSetting): Promise<CheckinSetting> {
  if (REAL) return put<CheckinSetting>('/academy/settings/checkin', input)
  Object.assign(mockCheckinSetting, input)
  return respond({ ...mockCheckinSetting })
}

/** 문구 미리보기 */
export function renderPreview(content: string, values: Record<string, string>) {
  return content.replace(/#\{([^{}]{1,30})}/g, (_, name: string) => values[name] ?? '')
}

// =====================================================================
// 예시 데이터 (개발 모드)
// =====================================================================
const VARIABLES = ['학생명', '학원명', '시각', '날짜', '구분']
const mockCheckinSetting: CheckinSetting = { studyOnCheckout: 'REQUIRED' }
const mockSetting = {
  channel: 'SMS' as NotifyChannel,
  checkInContent: '[#{학원명}] #{학생명} 학생이 #{시각}에 등원했습니다.',
  checkOutContent: '[#{학원명}] #{학생명} 학생이 #{시각}에 하원했습니다.',
  checkInTemplateCode: null as string | null,
  checkOutTemplateCode: null as string | null,
  variables: VARIABLES,
}

type MockLog = BoardEvent
const mockLogs: MockLog[] = []

function maskName(name: string) {
  if (name.length <= 1) return '*'
  if (name.length === 2) return `${name[0]}*`
  return `${name[0]}${'*'.repeat(name.length - 2)}${name[name.length - 1]}`
}

function enrolled() {
  return db.students.filter((s) => s.status === 'ENROLLED')
}

function findStudent(no: string) {
  const s = db.students.find((st) => st.studentNo === no.trim())
  if (!s) return Promise.reject(new ApiError({ code: 'NOT_FOUND', title: '찾을 수 없음', status: 404, detail: `학생 번호 ${no}번을 찾을 수 없습니다.` }))
  if (s.status !== 'ENROLLED') return Promise.reject(new ApiError({ code: 'INVALID_STATE', title: '처리할 수 없음', status: 409, detail: `${s.name} 학생은 재원 중이 아닙니다. 데스크에 문의하세요.` }))
  return Promise.resolve(s)
}

function todayStart() {
  const d = new Date()
  d.setHours(0, 0, 0, 0)
  return d.getTime()
}

async function mockLookup(no: string): Promise<CheckinLookup> {
  const s = await findStudent(no)
  const last = mockLogs.find((l) => l.studentId === s.id && Date.parse(l.checkedAt) >= todayStart())
  return respond({ studentId: s.id, studentNo: s.studentNo, name: s.name, grade: s.grade, lastDirection: last?.direction ?? null, lastCheckedAt: last?.checkedAt ?? null, suggested: last?.direction === 'IN' ? 'OUT' : 'IN', studyOnCheckout: mockCheckinSetting.studyOnCheckout }, 250)
}

async function mockCheckin(no: string, direction: Direction, method: 'KEYPAD' | 'MANUAL'): Promise<CheckinResult> {
  const s = await findStudent(no)
  const dup = mockLogs.find((l) => l.studentId === s.id && l.direction === direction && Date.now() - Date.parse(l.checkedAt) < 120_000)
  if (dup) return respond({ id: dup.id, studentId: s.id, studentName: s.name, direction, checkedAt: dup.checkedAt, duplicate: true, notifyStatus: dup.notifyStatus, notifyMessage: dup.notifyMessage, lessons: [] })
  const on = mockSetting.channel !== 'NONE'
  const log: MockLog = {
    id: `ck-${Date.now()}`,
    studentId: s.id,
    studentNo: s.studentNo,
    name: s.name,
    grade: s.grade,
    direction,
    method,
    checkedAt: new Date().toISOString(),
    notifyStatus: on ? 'QUEUED' : 'OFF',
    notifyMessage: null,
    messageStatus: on ? 'DONE' : null,
    messageError: null,
    checkedBy: '데스크',
  }
  mockLogs.unshift(log)
  if (on) db.messagePoints -= 1
  return respond({ id: log.id, studentId: s.id, studentName: s.name, direction, checkedAt: log.checkedAt, duplicate: false, notifyStatus: log.notifyStatus, notifyMessage: null, lessons: [] }, 350)
}

function mockBoard(date?: string): Promise<CheckinBoard> {
  const start = date ? new Date(`${date}T00:00:00`).getTime() : todayStart()
  const end = start + 86_400_000
  const events = mockLogs.filter((l) => {
    const t = Date.parse(l.checkedAt)
    return t >= start && t < end
  })
  const students: BoardStudent[] = enrolled().map((s) => {
    const mine = events.filter((e) => e.studentId === s.id)
    const ins = mine.filter((e) => e.direction === 'IN').map((e) => e.checkedAt).sort()
    const outs = mine.filter((e) => e.direction === 'OUT').map((e) => e.checkedAt).sort()
    return {
      studentId: s.id,
      studentNo: s.studentNo,
      name: s.name,
      grade: s.grade,
      state: mine.length ? mine[0]!.direction : 'NOT_ARRIVED',
      checkInAt: ins[0] ?? null,
      checkOutAt: outs[outs.length - 1] ?? null,
    }
  })
  students.sort((a, b) => (b.checkInAt ?? '').localeCompare(a.checkInAt ?? '') || a.studentNo.localeCompare(b.studentNo))
  return respond({
    date: new Date(start).toISOString().slice(0, 10),
    enrolled: students.length,
    arrived: students.filter((s) => s.checkInAt).length,
    present: students.filter((s) => s.state === 'IN').length,
    left: students.filter((s) => s.state === 'OUT').length,
    notifyChannel: mockSetting.channel,
    students,
    events,
  })
}

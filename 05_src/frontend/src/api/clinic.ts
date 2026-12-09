/**
 * 수업 관리 > 클리닉 (com.sigma.clinic.ClinicController) · 학부모 포털 클리닉 신청 (PortalClinicController)
 */
import { del, get, post, put } from './client'

export type ClinicStatus = 'REQUESTED' | 'CONFIRMED' | 'CANCELED'
/** UPCOMING 예정 / WAITING 시작했지만 등원 기록 없음 / ATTENDED 참석 / ABSENT 불참 */
export type ClinicAttendance = 'UPCOMING' | 'WAITING' | 'ATTENDED' | 'ABSENT'
export type NotifyTarget = 'GUARDIAN' | 'STUDENT' | 'BOTH'

export const CLINIC_STATUS: Record<ClinicStatus, { label: string; tone: 'good' | 'warning' | 'neutral' }> = {
  REQUESTED: { label: '신청', tone: 'warning' },
  CONFIRMED: { label: '확정', tone: 'good' },
  CANCELED: { label: '취소', tone: 'neutral' },
}

export const CLINIC_ATTENDANCE: Record<ClinicAttendance, { label: string; tone: 'good' | 'critical' | 'info' | 'neutral' }> = {
  UPCOMING: { label: '예정', tone: 'neutral' },
  WAITING: { label: '미등원', tone: 'info' },
  ATTENDED: { label: '참석', tone: 'good' },
  ABSENT: { label: '불참', tone: 'critical' },
}

export interface ClinicSetting {
  portalOpen: boolean
  gridRows: number
  gridCols: number
  notifyOnConfirm: boolean
  notifyTarget: NotifyTarget
  confirmContent: string
  notice: string | null
  /** 학부모가 신청할 수 있는 요일 (ISO 1=월 ~ 7=일). 시간은 그 요일 수업시간표 범위에서 30분 단위 */
  openDays: number[]
}

/** DESK 신청 가능한 책상 / LABEL 배치 안내 텍스트 (선생님 책상·칠판·출입문 등, 신청 불가) */
export type DeskKind = 'DESK' | 'LABEL'

export interface ClinicDesk {
  id: string | null
  kind: DeskKind
  /** 책상 번호 (텍스트 칸은 null) */
  deskNo: number | null
  /** 텍스트 칸 글자 (책상은 null) */
  label: string | null
  row: number
  col: number
}

/** 텍스트 칸 자주 쓰는 글자 */
export const LABEL_PRESETS = ['선생님 책상', '칠판', '출입문', '창문', '사물함', '정수기']

/** 신청 단위 30분 (요일만 지정하면 서버가 그 요일 수업시간표 범위로 만든다) */
export interface ClinicSlot {
  date: string
  startTime: string
  endTime: string
}

export interface ClinicBooking {
  id: string
  studentId: string
  studentName: string
  studentNo: string
  grade: string | null
  deskId: string | null
  deskNo: number | null
  date: string
  startTime: string
  endTime: string
  status: ClinicStatus
  source: 'PORTAL' | 'STAFF'
  memo: string | null
  confirmedAt: string | null
  createdAt: string
  attendance: ClinicAttendance | null
  checkins: string | null
}

export interface ClinicBoard {
  setting: ClinicSetting
  desks: ClinicDesk[]
  slots: ClinicSlot[]
  bookings: ClinicBooking[]
}

/** 요일별 신청 가능 시간 (ISO 1=월 ~ 7=일, from ~ to, 30분 단위) */
export interface ClinicOpenHour {
  dayOfWeek: number
  startTime: string
  endTime: string
}

/** 요일별 수업시간표 범위 (그 요일 첫 시작 ~ 마지막 끝) — 요일을 켤 때 기본 시간 */
export interface ClinicDayHours {
  date: string
  dayOfWeek: number
  startTime: string
  endTime: string
}

export interface ClinicOpenHours {
  /** 신청을 받는 요일만 */
  open: ClinicOpenHour[]
  suggested: ClinicDayHours[]
}

export const CLINIC_UNIT_MINUTES = 30

export interface ClinicLayout {
  gridRows: number
  gridCols: number
  desks: ClinicDesk[]
}

export interface BookingInput {
  studentId?: string
  date: string
  startTime: string
  endTime?: string
  deskId: string | null
  memo?: string | null
  confirm?: boolean
  sendMessage?: boolean
}

export interface ConfirmResult {
  confirmed: number
  messagesQueued: number
  skipped: string[]
}

const BASE = '/academy/clinic'

export const getClinicSettings = () => get<ClinicSetting>(`${BASE}/settings`)
export const saveClinicSettings = (s: Omit<ClinicSetting, 'gridRows' | 'gridCols' | 'openDays'>) => put<ClinicSetting>(`${BASE}/settings`, s)
export const getClinicLayout = () => get<ClinicLayout>(`${BASE}/layout`)
export const saveClinicLayout = (l: ClinicLayout) => put<ClinicLayout>(`${BASE}/layout`, l)
export const getClinicOpenHours = () => get<ClinicOpenHours>(`${BASE}/open-hours`)
export const saveClinicOpenHours = (hours: ClinicOpenHour[]) => put<ClinicOpenHours>(`${BASE}/open-hours`, { hours })
export const getClinicBoard = (from: string, to: string, withCanceled = false) =>
  get<ClinicBoard>(`${BASE}/board?from=${from}&to=${to}&withCanceled=${withCanceled}`)
export const createClinicBooking = (b: BookingInput) => post<{ id: string; messagesQueued?: number; skipped?: string[] }>(`${BASE}/bookings`, b)
export const updateClinicBooking = (id: string, b: BookingInput) => put<ClinicBooking>(`${BASE}/bookings/${id}`, b)
export const confirmClinicBookings = (ids: string[], sendMessage: boolean, content?: string) =>
  post<ConfirmResult>(`${BASE}/bookings/confirm`, { ids, sendMessage, content })
export const unconfirmClinicBooking = (id: string) => post<ClinicBooking>(`${BASE}/bookings/${id}/unconfirm`, {})
export const cancelClinicBooking = (id: string) => post<ClinicBooking>(`${BASE}/bookings/${id}/cancel`, {})
export const deleteClinicBooking = (id: string) => del<void>(`${BASE}/bookings/${id}`)

/** 확정 문자 미리보기 (서버와 같은 변수) */
export function renderClinicMessage(template: string, academy: string, list: ClinicBooking[]): string {
  const sorted = [...list].sort((a, b) => (a.date + a.startTime).localeCompare(b.date + b.startTime))
  const first = sorted[0]
  if (!first) return template
  const day = (d: string) => {
    const x = new Date(`${d}T00:00:00`)
    return `${x.getMonth() + 1}/${x.getDate()}(${'일월화수목금토'[x.getDay()]})`
  }
  const vars: Record<string, string> = {
    학생명: first.studentName,
    학원명: academy,
    일정: sorted.map((b) => `${day(b.date)} ${b.startTime}~${b.endTime}${b.deskNo != null ? ` · ${b.deskNo}번 책상` : ''}`).join('\n'),
    날짜: day(first.date),
    시간: `${first.startTime}~${first.endTime}`,
    책상: first.deskNo != null ? `${first.deskNo}번` : '',
  }
  return template.replace(/#\{([^{}]{1,30})}/g, (_, k: string) => vars[k] ?? '')
}

// ---------------------------------------------------------------------
// 학부모 포털
// ---------------------------------------------------------------------

export interface PortalClinicSlot {
  date: string
  startTime: string
  endTime: string
  takenDeskIds: string[]
}

export interface PortalClinicBooking {
  id: string
  date: string
  startTime: string
  endTime: string
  deskId: string | null
  deskNo: number | null
  status: ClinicStatus
  attendance: ClinicAttendance | null
  editable: boolean
}

export interface PortalClinic {
  open: boolean
  notice: string | null
  gridRows: number
  gridCols: number
  desks: ClinicDesk[]
  slots: PortalClinicSlot[]
  bookings: PortalClinicBooking[]
}

export interface PortalClinicItem {
  date: string
  startTime: string
  /** 비우면 30분. 30분 단위로 이어서 신청 */
  endTime?: string
  deskId: string
}

const portalBase = (studentId: string) => `/portal/children/${studentId}/clinic`

export const getPortalClinic = (studentId: string) => get<PortalClinic>(portalBase(studentId))
export const applyPortalClinic = (studentId: string, items: PortalClinicItem[]) => post<{ ids: string[] }>(`${portalBase(studentId)}/bookings`, { items })
export const changePortalClinic = (studentId: string, id: string, item: PortalClinicItem) => put<{ id: string }>(`${portalBase(studentId)}/bookings/${id}`, item)
export const cancelPortalClinic = (studentId: string, id: string) => del<void>(`${portalBase(studentId)}/bookings/${id}`)

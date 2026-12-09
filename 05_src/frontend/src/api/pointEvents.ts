/**
 * 학습 관리 > 이벤트관리 — 포인트 이벤트 (com.sigma.learning.PointEventController)
 */
import { del, get, post, put } from './client'

export type PointKind = 'ATTENDANCE' | 'ASSIGNMENT' | 'SPECIAL'
export type PointTarget = 'ALL' | 'SELECTED'

export interface PointEventRow {
  id: string
  name: string
  startDate: string
  endDate: string
  target: PointTarget
  showOnCheckout: boolean
  /** 출결 등록 앱 'Event' 화면(기간·선물·포인트 순위)에 표시 */
  showOnKiosk: boolean
  targetCount: number
  rewardCount: number
}

export interface PointRule {
  id: string | null
  kind: PointKind
  /** ATTENDANCE: CHECKIN(등원 하루 1회)/PRESENT/LATE/EARLY_LEAVE/ABSENT/EXCUSED, ASSIGNMENT: ASSIGNMENT_SUBMITTED/WORKSHEET_SUBMITTED, SPECIAL: null */
  code: string | null
  /** 수업 출결 기준(등원 제외)이 붙는 수업: LESSON 본수업(반 수업 포함) / CLINIC 클리닉. 등원·과제·특별은 null */
  lessonKind?: 'LESSON' | 'CLINIC' | null
  label: string
  /** 시간(분) 기준(STAY_MINUTES)이면 1분당 포인트 */
  points: number
  /** 시간(분) 기준: 등원·하원 중 하나만 있는 날의 포인트 */
  minPoints?: number | null
  /** 시간(분) 기준: 하루 최대 포인트 */
  maxPoints?: number | null
}

export interface PointReward {
  id?: string | null
  minPoints: number
  maxPoints: number | null
  gift: string
}

export interface PointEventDetail {
  id: string
  name: string
  startDate: string
  endDate: string
  target: PointTarget
  showOnCheckout: boolean
  /** 출결 등록 앱 'Event' 화면(기간·선물·포인트 순위)에 표시 */
  showOnKiosk: boolean
  memo: string | null
  studentIds: string[]
  rules: PointRule[]
  rewards: PointReward[]
}

export type PointEventSave = Omit<PointEventDetail, 'id'>

export interface PointReportRow {
  studentId: string
  studentNo: string
  name: string
  grade: string | null
  classNames: string | null
  attendancePoints: number
  assignmentPoints: number
  specialPoints: number
  total: number
  gift: string | null
  nextGift: string | null
  nextPoints: number | null
}

export interface PointReport {
  id: string
  name: string
  startDate: string
  endDate: string
  rewards: PointReward[]
  students: PointReportRow[]
}

export interface PointStudentDetail {
  studentId: string
  name: string
  total: number
  lines: { kind: PointKind; label: string; count: number; points: number }[]
  grants: { id: string; points: number; reason: string; ruleLabel: string | null; grantedBy: string | null; grantedAt: string }[]
  daily: PointDayRow[]
}

/** 일별 적립현황: 하루 합계 */
export interface PointDayRow {
  day: string
  attendancePoints: number
  assignmentPoints: number
  specialPoints: number
  total: number
  /** 그날 적립한 학생 수 */
  students: number
}
export interface PointDayStudentRow {
  studentId: string
  studentNo: string
  name: string
  attendancePoints: number
  assignmentPoints: number
  specialPoints: number
  total: number
}
export interface PointDaily {
  days: PointDayRow[]
  /** 날짜(YYYY-MM-DD)별 학생 내역 */
  students: Record<string, PointDayStudentRow[]>
}

export const ATTENDANCE_CODES = [
  { value: 'CHECKIN', label: '등원 (하루 1회)' },
  { value: 'STAY_MINUTES', label: '등원~하원 시간(분)' },
  { value: 'PRESENT', label: '출석' },
  { value: 'LATE', label: '지각' },
  { value: 'EARLY_LEAVE', label: '조퇴' },
  { value: 'ABSENT', label: '결석' },
  { value: 'EXCUSED', label: '공결' },
]
export const ASSIGNMENT_CODES = [
  { value: 'ASSIGNMENT_SUBMITTED', label: '과제 제출 (1건당)' },
  { value: 'WORKSHEET_SUBMITTED', label: 'AI 학습지 제출 (1건당)' },
]
export const KIND_LABEL: Record<PointKind, string> = { ATTENDANCE: '출결 포인트', ASSIGNMENT: '과제 포인트', SPECIAL: '특별 포인트' }

const BASE = '/academy/point-events'
export const listPointEvents = () => get<PointEventRow[]>(BASE)
export const defaultPointRules = () => get<PointRule[]>(`${BASE}/default-rules`)
export const getPointEvent = (id: string) => get<PointEventDetail>(`${BASE}/${id}`)
export const createPointEvent = (body: PointEventSave) => post<string>(BASE, body)
export const updatePointEvent = (id: string, body: PointEventSave) => put<PointEventDetail>(`${BASE}/${id}`, body)
export const deletePointEvent = (id: string) => del<void>(`${BASE}/${id}`)
export const getPointReport = (id: string) => get<PointReport>(`${BASE}/${id}/report`)
export const getPointStudent = (id: string, studentId: string) => get<PointStudentDetail>(`${BASE}/${id}/students/${studentId}`)
export const getPointDaily = (id: string) => get<PointDaily>(`${BASE}/${id}/daily`)
export const grantPoints = (id: string, body: { studentIds: string[]; ruleId: string | null; points: number; reason: string | null }) =>
  post<{ granted: number }>(`${BASE}/${id}/grants`, body)
export const deletePointGrant = (id: string, grantId: string) => del<void>(`${BASE}/${id}/grants/${grantId}`)

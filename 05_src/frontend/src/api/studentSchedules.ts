/**
 * 수업 관리 > 수업관리 — 학생 개인별 주간 수업시간 (com.sigma.lesson.StudentScheduleController)
 *
 * 반 없이 학생에게 요일·시간을 바로 지정한다. 반에 배정된 학생은 반 시간표(classes)도 함께 내려온다(읽기 전용).
 * 수업일이 바뀌면 적용 시작일부터 새 수업시간을 넣고(applyStudentSchedule), 기존 수업시간은 유효기간이 잘려 이력으로 남는다.
 */
import { del, get, post, put } from './client'

export const DAY_LABEL = ['', '월', '화', '수', '목', '금', '토', '일']

/** LESSON 수업(본수업) / CLINIC 클리닉 — 반 시간표는 본수업만, 클리닉은 여기서 학생별로 지정한다 */
export type ScheduleKind = 'LESSON' | 'CLINIC'
export const KIND_LABEL: Record<ScheduleKind, string> = { LESSON: '수업', CLINIC: '클리닉' }

export interface ScheduleSlot {
  /** ISO 요일: 1=월 ~ 7=일 */
  dayOfWeek: number
  startTime: string
  endTime: string
}

export interface PersonalSchedule extends ScheduleSlot {
  id: string
  kind: ScheduleKind
  validFrom: string
  validTo: string | null
  memo: string | null
}

export interface ClassSchedule extends ScheduleSlot {
  classGroupId: string
  className: string
  validFrom: string
  validTo: string | null
}

export interface StudentScheduleRow {
  id: string
  studentNo: string
  name: string
  grade: string | null
  schoolName: string | null
  personal: PersonalSchedule[]
  classes: ClassSchedule[]
  /** 기준일 이후에 시작하는 개인 수업시간이 있음 */
  upcoming: boolean
}

export interface StudentScheduleDetail {
  id: string
  studentNo: string
  name: string
  grade: string | null
  personal: PersonalSchedule[]
  classes: ClassSchedule[]
}

/** 신규 기입: 종료일은 없다. 이전 수업시간은 validFrom 전날로 자동 종료된다 */
export interface ApplyScheduleInput {
  validFrom: string
  slots: (ScheduleSlot & { kind: ScheduleKind })[]
  memo: string | null
}

export interface UpdateScheduleInput extends ScheduleSlot {
  kind: ScheduleKind
  validFrom: string
  memo: string | null
}

export const listStudentSchedules = (date?: string) =>
  get<StudentScheduleRow[]>(`/academy/student-schedules${date ? `?date=${date}` : ''}`)

export const getStudentSchedule = (studentId: string) => get<StudentScheduleDetail>(`/academy/students/${studentId}/schedules`)

export const applyStudentSchedule = (studentId: string, input: ApplyScheduleInput) =>
  post<StudentScheduleDetail>(`/academy/students/${studentId}/schedules`, input)

export const updateStudentSchedule = (rowId: string, input: UpdateScheduleInput) =>
  put<StudentScheduleDetail>(`/academy/student-schedules/${rowId}`, input)

export const deleteStudentSchedule = (rowId: string) => del<void>(`/academy/student-schedules/${rowId}`)

/** 'HH:mm' 차이를 분으로 */
export const minutes = (s: ScheduleSlot) =>
  Number(s.endTime.slice(0, 2)) * 60 + Number(s.endTime.slice(3)) - Number(s.startTime.slice(0, 2)) * 60 - Number(s.startTime.slice(3))

/** 예: 월·수 13:00-15:00 / 금 15:00-17:00 */
export function slotText(slots: ScheduleSlot[]): string {
  const groups = new Map<string, number[]>()
  for (const s of [...slots].sort((a, b) => a.dayOfWeek - b.dayOfWeek || a.startTime.localeCompare(b.startTime))) {
    const key = `${s.startTime}-${s.endTime}`
    groups.set(key, [...(groups.get(key) ?? []), s.dayOfWeek])
  }
  return [...groups.entries()].map(([t, ds]) => `${ds.map((d) => DAY_LABEL[d]).join('·')} ${t}`).join(' / ')
}

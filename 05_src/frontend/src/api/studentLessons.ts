/**
 * 출결 관리 > 출결현황(학생) — 기간 동안 한 학생이 받은 수업 횟수, 기본 스케줄, 회차별 출결, 등하원 기록.
 * 백엔드: StudentLessonReportController (com.sigma.lesson)
 */
import { get } from './client'
import type { AttendanceStatus } from './types'

export interface StudentLessonSlot {
  /** ISO 요일: 1=월 ~ 7=일 */
  dayOfWeek: number
  startTime: string
  endTime: string
  room: string
}

export interface StudentLessonSchedule {
  classGroupId: string | null
  className: string
  subject: string
  teacher: string
  startDate: string
  endDate: string | null
  slots: StudentLessonSlot[]
}

export interface StudentLessonRow {
  lessonId: string
  className: string
  subject: string
  startTime: string
  endTime: string
  type: 'REGULAR' | 'MAKEUP' | 'EXTRA'
  state: 'DONE' | 'ONGOING' | 'UPCOMING' | 'CANCELED'
  attendance: AttendanceStatus | null
  memo: string | null
}

export interface StudentCheckinRow {
  id: string
  direction: 'IN' | 'OUT'
  method: string
  checkedAt: string
}

export interface StudentLessonDay {
  date: string
  lessons: StudentLessonRow[]
  checkins: StudentCheckinRow[]
}

export interface StudentLessonSummary {
  scheduled: number
  attended: number
  present: number
  late: number
  earlyLeave: number
  absent: number
  excused: number
  unchecked: number
  upcoming: number
  canceled: number
  checkinDays: number
  offScheduleDays: number
  rate: number
}

export interface StudentLessonReport {
  student: { id: string; studentNo: string; name: string; grade: string | null; status: string }
  from: string
  to: string
  schedules: StudentLessonSchedule[]
  summary: StudentLessonSummary
  days: StudentLessonDay[]
}

export const getStudentLessonReport = (studentId: string, from: string, to: string) =>
  get<StudentLessonReport>(`/academy/attendance/students/${studentId}?from=${from}&to=${to}`)

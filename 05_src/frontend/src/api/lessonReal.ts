/**
 * 수업·출결·직원 — 실제 백엔드 API (com.sigma.lesson, com.sigma.staff).
 * 응답은 예시 데이터 함수(api/academy.ts, api/admin.ts)와 같은 형태다. 설계: 03_design/04_screens/01_real-data-connection.md
 */
import { get, post, put, del } from './client'
import type { AttendanceSheetRow, AttendanceStats, ClassGroupRow, LessonView } from './academy'
import type { AttendanceStatus, ClassGroup, RoleCode } from './types'

// ---------------------------------------------------------------- 수업
export interface LessonSetup {
  subjects: { id: string; name: string; classCount: number }[]
  courses: { id: string; subjectId: string; name: string; textbook: string; subject: string; classCount: number }[]
  classrooms: { id: string; name: string; capacity: number; weeklyHours: number }[]
  teachers: { id: string; name: string; subject: string | null; roleCode?: string }[]
}

export const getLessonSetup = () => get<LessonSetup>('/academy/lesson-setup')
export const createSubject = (name: string) => post<{ id: string }>('/academy/subjects', { name })
export const renameSubject = (id: string, name: string) => put<void>(`/academy/subjects/${id}`, { name })
export const deleteSubject = (id: string) => del<void>(`/academy/subjects/${id}`)
export const createClassroom = (name: string, capacity: number) => post<{ id: string }>('/academy/classrooms', { name, capacity })
export const updateClassroom = (id: string, name: string, capacity: number) => put<void>(`/academy/classrooms/${id}`, { name, capacity })
export const deleteClassroom = (id: string) => del<void>(`/academy/classrooms/${id}`)

export const listClassGroups = () => get<ClassGroupRow[]>('/academy/class-groups')
export interface RosterRow {
  id: string
  name: string
  grade: string
  schoolName: string
  startDate: string
  attendanceRate: number
  enrollmentId?: string
  /** 반 기본 수강료 */
  defaultAmount?: number
  /** 이 학생의 이 반 월 수강료 (최종). 수강료 항목이 없으면 null */
  tuitionAmount?: number | null
  discount?: number
}
export const getClassRoster = (id: string) => get<RosterRow[]>(`/academy/class-groups/${id}/roster`)
export const createClassGroup = (input: { name: string; subjectId: string; grade: string; teacherId: string | null; capacity: number; tuition: number; textbook?: string; schedule: ClassGroup['schedule'] }) =>
  post<string>('/academy/class-groups', {
    ...input,
    // 선택하지 않은 값('')은 비움으로 보낸다
    teacherId: input.teacherId || null,
    schedule: input.schedule.map((x) => ({ ...x, classroomId: x.classroomId || null })),
  })
/** 반 정보 수정. capacity가 null이면 정원 제한 없음. 시간표를 바꾸면 오늘부터 새 시간표로 회차가 다시 만들어진다 */
export const updateClassGroup = (id: string, input: { name: string; subjectId: string; grade: string; teacherId: string | null; capacity: number | null; textbook?: string; schedule: ClassGroup['schedule'] }) =>
  put<void>(`/academy/class-groups/${id}`, {
    ...input,
    teacherId: input.teacherId || null,
    schedule: input.schedule.map((x) => ({ ...x, classroomId: x.classroomId || null })),
  })
export const changeClassTeacher =(id: string, teacherId: string | null) => put<void>(`/academy/class-groups/${id}/teacher`, { teacherId })
export const closeClassGroup = (id: string) => post<void>(`/academy/class-groups/${id}/close`)

export const lessonsBetween = (from: string, to: string) => get<LessonView[]>(`/academy/lessons?from=${from}&to=${to}`)
export const lessonsOn = (date: string) => get<LessonView[]>(`/academy/lessons?date=${date}`)

/** 대시보드 '시간대별 수업·출석 현황': 하루의 회차 + 회차별 학생·출결 상태 (status null = 미체크) */
export interface LessonBoardStudent {
  studentId: string
  name: string
  grade: string | null
  status: AttendanceStatus | null
}
export interface LessonBoard {
  date: string
  lessons: { lesson: LessonView; students: LessonBoardStudent[] }[]
}
export const getLessonBoard = (date: string) => get<LessonBoard>(`/academy/lessons/board?date=${date}`)

// ---------------------------------------------------------------- 출결
export const getLessonAttendance = (lessonId: string) => get<AttendanceSheetRow[]>(`/academy/lessons/${lessonId}/attendance`)
export const saveLessonAttendance = (lessonId: string, records: { studentId: string; status: AttendanceStatus; memo: string }[]) =>
  put<void>(`/academy/lessons/${lessonId}/attendance`, { records })
export const getAttendanceStats = () => get<AttendanceStats>('/academy/attendance/stats')

// ---------------------------------------------------------------- 직원·권한
export interface MemberRow {
  id: string
  name: string
  roleCode: RoleCode
  subject: string | null
  phone: string
  email: string
  /** 주소·비고 (원장·실장과 본인에게만 보임, 아니면 null) */
  address?: string | null
  memo?: string | null
  loginId?: string | null
  status: 'ACTIVE' | 'INVITED' | 'DISABLED'
  joinedOn: string
  classCount: number
  studentCount: number
  weeklyHours: number
}

export const listMembers = () => get<MemberRow[]>('/academy/staff')
export const createMember = (input: { name: string; roleCode: RoleCode; loginId: string; phone: string; email: string; subject: string | null; address: string; memo: string }) =>
  post<{ id: string; loginId: string; temporaryPassword: string }>('/academy/staff', input)
export const setMemberStatus = (id: string, status: 'ACTIVE' | 'DISABLED') => put<void>(`/academy/staff/${id}/status`, { status })
/** 직원 정보 수정. phone·address·memo가 null이면 그대로 둔다 */
export const updateMember = (id: string, input: { name: string; roleCode: RoleCode | null; phone: string | null; email: string; subject: string | null; address: string | null; memo: string | null }) =>
  put<void>(`/academy/staff/${id}`, input)
export const deleteMember = (id: string) => del<void>(`/academy/staff/${id}`)
// ---------------------------------------------------------------- 사용자 (로그인 계정: 직원·학부모·학생)
export type UserKind = 'STAFF' | 'GUARDIAN' | 'STUDENT'
export interface AcademyUserRow {
  id: string
  name: string
  kind: UserKind
  roleCode: string
  loginId: string | null
  email: string | null
  phone: string | null
  /** 학부모: 자녀 이름, 학생: 학년 */
  related: string | null
  /** 이 학원 소속 상태 */
  status: 'ACTIVE' | 'DISABLED'
  accountStatus: 'ACTIVE' | 'LOCKED' | 'DORMANT' | 'WITHDRAWN'
  locked: boolean
  failedLoginCount: number
  mfaEnabled: boolean
  hasPassword: boolean
  socialProviders: string[]
  lastLoginAt: string | null
  joinedOn: string
  /** 다른 학원에도 속하거나 운영자인 계정 */
  shared: boolean
  self: boolean
  editable: boolean
}
export const listAcademyUsers = () => get<AcademyUserRow[]>('/academy/users')
/** newPassword를 주지 않으면 임시 비밀번호를 만들어 돌려준다 */
export const resetAcademyUserPassword = (id: string, newPassword?: string) =>
  post<{ loginId: string | null; temporaryPassword: string | null; revokedSessions: number }>(`/academy/users/${id}/password`, { newPassword: newPassword ?? '' })
export interface GuardianCandidate {
  id: string
  name: string
  phone: string
  children: string | null
}
export const listGuardianCandidates = () => get<GuardianCandidate[]>('/academy/users/guardian-candidates')
export const createGuardianUser = (input: { guardianId: string; loginId: string; password: string; email: string }) =>
  post<{ id: string; loginId: string; temporaryPassword: string | null }>('/academy/users/guardians', input)
/** phone이 null이면 그대로 둔다. roleCode는 직원만 */
export const updateAcademyUser = (id: string, input: { name: string; loginId: string; email: string; phone: string | null; roleCode: RoleCode | null }) =>
  put<void>(`/academy/users/${id}`, input)
export const deleteAcademyUser = (id: string) => del<void>(`/academy/users/${id}`)
export const unlockAcademyUser = (id: string) => post<void>(`/academy/users/${id}/unlock`, {})
export const unlinkAcademyUserSocial = (id: string, provider: string) => del<void>(`/academy/users/${id}/social/${provider.toLowerCase()}`)
export const setAcademyUserStatus = (id: string, status: 'ACTIVE' | 'DISABLED') => put<void>(`/academy/users/${id}/status`, { status })
export const getRoleMatrix = () => get<{ permissions: Record<RoleCode, string[]>; dataScope: Record<RoleCode, string> }>('/academy/roles')
export const setPermission = (role: RoleCode, code: string, granted: boolean) => put<void>(`/academy/roles/${role}/permissions/${code}`, { granted })

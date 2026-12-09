/** 예시 데이터에서 이름·관계를 찾는 도우미 (API 응답의 조인 필드 역할). */
import { db, today } from './mock/db'
import type { ClassGroup, Student } from './types'

export const memberName = (id: string | null | undefined) => db.members.find((m) => m.id === id)?.name ?? '-'
export const roomName = (id: string | null | undefined) => db.classrooms.find((r) => r.id === id)?.name ?? '-'
export const subjectName = (id: string) => db.subjects.find((s) => s.id === id)?.name ?? '-'
export const classGroup = (id: string) => db.classGroups.find((c) => c.id === id)
export const className = (id: string | null | undefined) => db.classGroups.find((c) => c.id === id)?.name ?? '-'
export const student = (id: string) => db.students.find((s) => s.id === id)

export function activeEnrollments(classGroupId: string) {
  return db.enrollments.filter((e) => e.classGroupId === classGroupId && !e.endDate)
}

export function rosterOf(classGroupId: string): Student[] {
  return activeEnrollments(classGroupId)
    .map((e) => student(e.studentId))
    .filter((s): s is Student => !!s && s.status === 'ENROLLED')
}

export function classesOf(studentId: string): ClassGroup[] {
  return db.enrollments
    .filter((e) => e.studentId === studentId && !e.endDate)
    .map((e) => classGroup(e.classGroupId))
    .filter((c): c is ClassGroup => !!c)
}

export function unpaidOf(studentId: string) {
  return db.invoices
    .filter((i) => i.studentId === studentId && (i.status === 'UNPAID' || i.status === 'PARTIAL'))
    .reduce((sum, i) => sum + (i.total - i.paid), 0)
}

export function overdueDays(dueDate: string) {
  return Math.max(0, today.diff(dueDate, 'day'))
}

export const SUBJECT_ORDER = ['sub-math', 'sub-eng', 'sub-kor', 'sub-sci']

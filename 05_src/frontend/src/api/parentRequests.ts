/**
 * 학부모 요청사항(상담 요청·문의 등)과 학부모 포털 알림.
 * 백엔드: 학원 /academy/parent-requests (CONSULT_READ·CONSULT_WRITE), 포털 /portal/children/{id}/requests, /portal/notifications
 * 요청 상태: REQUESTED(답변 대기) → ANSWERED(답변함) → DONE(완료). 학부모가 추가 글을 달면 다시 REQUESTED, 학부모 취소는 CANCELED.
 */
import { get, isReal, post, put, respond } from './client'
import { db, nextId, today } from './mock/db'
import { getPortalPreview } from './portalPreview'
import { listChildren } from './portal'

const REAL_ACADEMY = isReal('consult')
const REAL_PORTAL = isReal('portal')

export type RequestStatus = 'REQUESTED' | 'ANSWERED' | 'DONE' | 'CANCELED'
export type RequestCategory = 'CONSULT' | 'QUESTION' | 'ABSENCE' | 'ETC'
export type AuthorType = 'STAFF' | 'GUARDIAN'

export const REQUEST_CATEGORY: Record<RequestCategory, string> = {
  CONSULT: '상담 요청',
  QUESTION: '문의',
  ABSENCE: '결석·조퇴',
  ETC: '기타',
}
export const REQUEST_STATUS: Record<RequestStatus, { label: string; tone: 'warning' | 'info' | 'good' | 'neutral' }> = {
  REQUESTED: { label: '답변 대기', tone: 'warning' },
  ANSWERED: { label: '답변함', tone: 'info' },
  DONE: { label: '완료', tone: 'good' },
  CANCELED: { label: '취소', tone: 'neutral' },
}

export interface RequestReply {
  id: string
  authorType: AuthorType
  authorName: string
  content: string
  createdAt: string
}

export interface RequestRow {
  id: string
  studentId: string
  studentName: string
  grade: string | null
  guardianName: string | null
  category: RequestCategory
  title: string | null
  content: string
  preferredAt: string | null
  status: RequestStatus
  createdAt: string
  lastActivityAt: string
  replyCount: number
  lastReplyBy: AuthorType | null
}

export interface RequestDetail extends RequestRow {
  replies: RequestReply[]
}

export interface RequestSummary {
  requested: number
  answered: number
  done: number
}

export interface PortalRequest {
  id: string
  category: RequestCategory
  title: string | null
  content: string
  preferredAt: string | null
  status: RequestStatus
  createdAt: string
  lastActivityAt: string
  replies: RequestReply[]
}

export type PortalNotificationType = 'REQUEST_REPLY' | 'WORKSHEET_NEW' | 'WORKSHEET_GRADED' | 'NOTICE' | 'INVOICE_DUE'

export interface PortalNotification {
  key: string
  type: PortalNotificationType
  title: string
  body: string
  link: string
  at: string | null
  read: boolean
}

export interface PortalInbox {
  unread: number
  items: PortalNotification[]
}

// =====================================================================
// 예시 데이터 (새로고침하면 처음 상태로 돌아간다)
// =====================================================================
interface MockReply {
  id: string
  authorType: AuthorType
  /** 직원 글이면 직원 ID */
  memberId: string | null
  content: string
  createdAt: string
}
interface MockRequest {
  id: string
  studentId: string
  guardianName: string | null
  category: RequestCategory
  title: string | null
  content: string
  preferredAt: string | null
  status: RequestStatus
  createdAt: string
  lastActivityAt: string
  replies: MockReply[]
}

const mockRequests: MockRequest[] = []
const STAFF_ME = 'm-owner'

function staffTitle(memberId: string | null) {
  const m = db.members.find((x) => x.id === memberId)
  if (!m) return '학원'
  const role = { OWNER: '원장님', MANAGER: '실장님', STAFF: '선생님', TEACHER: '선생님' }[m.roleCode as 'OWNER' | 'MANAGER' | 'STAFF' | 'TEACHER'] ?? '선생님'
  return `${m.name} ${role}`
}

function seedRequest(studentId: string, input: Omit<MockRequest, 'id' | 'studentId' | 'guardianName' | 'lastActivityAt' | 'replies'> & { replies?: Omit<MockReply, 'id'>[] }) {
  const s = db.students.find((x) => x.id === studentId)
  const replies = (input.replies ?? []).map((r) => ({ ...r, id: nextId('rr') }))
  const last = replies.length ? replies[replies.length - 1]!.createdAt : input.createdAt
  mockRequests.push({
    ...input,
    id: nextId('req'),
    studentId,
    guardianName: s?.guardians.find((g) => g.isPrimary)?.name ?? s?.guardians[0]?.name ?? null,
    lastActivityAt: last,
    replies,
  })
}

let seeded = false
async function ensureSeed() {
  if (seeded) return
  seeded = true
  const at = (days: number, hour: number) => today.subtract(days, 'day').hour(hour).minute(12).toISOString()
  // 포털 예시 보호자의 자녀: 답변 받은 요청 + 답변 대기 요청
  const kids = await listChildren().catch(() => [])
  const kid = kids[0]?.id
  if (kid) {
    seedRequest(kid, {
      category: 'CONSULT',
      title: null,
      content: '요즘 수학 숙제를 어려워합니다. 진도와 이해도에 대해 상담받고 싶어요. 평일 저녁 7시 이후가 편합니다.',
      preferredAt: today.add(2, 'day').hour(19).toISOString(),
      status: 'ANSWERED',
      createdAt: at(3, 20),
      replies: [{ authorType: 'STAFF', memberId: 'm-park', content: '안녕하세요, 담당 박서연입니다. 최근 함수 단원에서 조금 어려워하고 있어 주 1회 클리닉을 권해 드립니다. 목요일 저녁 7시에 전화 드릴게요.', createdAt: at(2, 14) }],
    })
    seedRequest(kid, { category: 'ABSENCE', title: null, content: '내일 병원 진료로 수업에 30분 늦을 예정입니다.', preferredAt: null, status: 'REQUESTED', createdAt: at(0, 9) })
  }
  // 그 밖의 재원생: 답변 대기·완료 요청 몇 건
  const others = db.students.filter((s) => s.status === 'ENROLLED' && !kids.some((k) => k.id === s.id)).slice(0, 4)
  const samples: { category: RequestCategory; content: string }[] = [
    { category: 'QUESTION', content: '다음 달 수업 시간표가 바뀌나요? 학교 방과후와 겹칠까 걱정입니다.' },
    { category: 'CONSULT', content: '중간고사 대비 보충 수업이 있는지 상담받고 싶습니다.' },
    { category: 'ETC', content: '교재비 영수증을 받을 수 있을까요?' },
    { category: 'CONSULT', content: '선행 진도를 조금 더 빠르게 나가고 싶은데 가능할까요?' },
  ]
  others.forEach((s, i) => {
    const sample = samples[i]!
    const done = i === 2
    seedRequest(s.id, {
      ...sample,
      title: null,
      preferredAt: null,
      status: done ? 'DONE' : 'REQUESTED',
      createdAt: at(i + 1, 10 + i),
      replies: done ? [{ authorType: 'STAFF', memberId: 'm-manager', content: '네, 수납 내역에서 영수증을 출력하실 수 있고 원하시면 문자로도 보내 드릴게요.', createdAt: at(i, 11) }] : [],
    })
  })
}

function toReply(r: MockReply, forPortal: boolean): RequestReply {
  return {
    id: r.id,
    authorType: r.authorType,
    authorName: r.authorType === 'STAFF' ? staffTitle(r.memberId) : forPortal ? '나' : '보호자',
    content: r.content,
    createdAt: r.createdAt,
  }
}

function toRow(r: MockRequest): RequestRow {
  const s = db.students.find((x) => x.id === r.studentId)
  return {
    id: r.id,
    studentId: r.studentId,
    studentName: s?.name ?? '-',
    grade: s?.grade ?? null,
    guardianName: r.guardianName,
    category: r.category,
    title: r.title,
    content: r.content,
    preferredAt: r.preferredAt,
    status: r.status,
    createdAt: r.createdAt,
    lastActivityAt: r.lastActivityAt,
    replyCount: r.replies.length,
    lastReplyBy: r.replies.length ? r.replies[r.replies.length - 1]!.authorType : null,
  }
}
const toDetail = (r: MockRequest): RequestDetail => ({ ...toRow(r), replies: r.replies.map((x) => toReply(x, false)) })
const toPortal = (r: MockRequest): PortalRequest => ({
  id: r.id,
  category: r.category,
  title: r.title,
  content: r.content,
  preferredAt: r.preferredAt,
  status: r.status,
  createdAt: r.createdAt,
  lastActivityAt: r.lastActivityAt,
  replies: r.replies.map((x) => toReply(x, true)),
})

function findMock(id: string) {
  const r = mockRequests.find((x) => x.id === id)
  if (!r) throw new Error('요청사항을 찾을 수 없습니다.')
  return r
}

/** 답변 대기 먼저, 그다음 최근 활동 순 */
function sortRows<T extends { status: RequestStatus; lastActivityAt: string }>(rows: T[]) {
  return rows.sort((a, b) => Number(b.status === 'REQUESTED') - Number(a.status === 'REQUESTED') || b.lastActivityAt.localeCompare(a.lastActivityAt))
}

// =====================================================================
// 학원(직원)
// =====================================================================
export interface RequestFilter {
  status?: RequestStatus | null
  studentId?: string | null
  q?: string | null
}

export async function listParentRequests(filter: RequestFilter = {}): Promise<RequestRow[]> {
  if (REAL_ACADEMY) {
    const params = new URLSearchParams()
    if (filter.status) params.set('status', filter.status)
    if (filter.studentId) params.set('studentId', filter.studentId)
    if (filter.q?.trim()) params.set('q', filter.q.trim())
    const qs = params.toString()
    return get<RequestRow[]>(`/academy/parent-requests${qs ? `?${qs}` : ''}`)
  }
  await ensureSeed()
  const q = filter.q?.trim()
  const rows = mockRequests
    .filter((r) => (!filter.status || r.status === filter.status) && (!filter.studentId || r.studentId === filter.studentId))
    .map(toRow)
    .filter((r) => !q || r.studentName.includes(q))
  return respond(sortRows(rows))
}

export async function getParentRequestSummary(): Promise<RequestSummary> {
  if (REAL_ACADEMY) return get<RequestSummary>('/academy/parent-requests/summary')
  await ensureSeed()
  const count = (s: RequestStatus) => mockRequests.filter((r) => r.status === s).length
  return respond({ requested: count('REQUESTED'), answered: count('ANSWERED'), done: count('DONE') }, 40)
}

export async function getParentRequest(id: string): Promise<RequestDetail> {
  if (REAL_ACADEMY) return get<RequestDetail>(`/academy/parent-requests/${id}`)
  await ensureSeed()
  return respond(toDetail(findMock(id)))
}

export async function replyParentRequest(id: string, content: string): Promise<RequestDetail> {
  if (REAL_ACADEMY) return post<RequestDetail>(`/academy/parent-requests/${id}/replies`, { content })
  const r = findMock(id)
  const at = new Date().toISOString()
  r.replies.push({ id: nextId('rr'), authorType: 'STAFF', memberId: STAFF_ME, content: content.trim(), createdAt: at })
  r.status = 'ANSWERED'
  r.lastActivityAt = at
  notifySummaryChanged()
  return respond(toDetail(r), 200)
}

export async function changeParentRequestStatus(id: string, status: Exclude<RequestStatus, 'CANCELED'>): Promise<RequestDetail> {
  if (REAL_ACADEMY) return put<RequestDetail>(`/academy/parent-requests/${id}/status`, { status })
  const r = findMock(id)
  r.status = status
  notifySummaryChanged()
  return respond(toDetail(r), 120)
}

/** 학생 상세: 이 학생의 학부모 요청사항 (최신순) */
export async function listStudentParentRequests(studentId: string): Promise<RequestDetail[]> {
  if (REAL_ACADEMY) return get<RequestDetail[]>(`/academy/students/${studentId}/parent-requests`)
  await ensureSeed()
  return respond(
    mockRequests
      .filter((r) => r.studentId === studentId)
      .sort((a, b) => b.createdAt.localeCompare(a.createdAt))
      .map(toDetail),
  )
}

/** 사이드 메뉴 배지 등 답변 대기 건수를 다시 읽게 알린다 (화면 안에서 답변·상태를 바꿨을 때) */
const listeners = new Set<() => void>()
export function onSummaryChanged(fn: () => void) {
  listeners.add(fn)
  return () => listeners.delete(fn)
}
export function notifySummaryChanged() {
  listeners.forEach((fn) => fn())
}

// =====================================================================
// 학부모 포털
// =====================================================================
export async function listPortalRequests(studentId: string): Promise<PortalRequest[]> {
  if (REAL_PORTAL) return get<PortalRequest[]>(`/portal/children/${studentId}/requests`)
  await ensureSeed()
  return respond(
    mockRequests
      .filter((r) => r.studentId === studentId)
      .sort((a, b) => b.lastActivityAt.localeCompare(a.lastActivityAt))
      .map(toPortal),
  )
}

export async function createPortalRequest(
  studentId: string,
  input: { category: RequestCategory; title?: string | null; content: string; preferredAt?: string | null },
): Promise<PortalRequest> {
  if (REAL_PORTAL) return post<PortalRequest>(`/portal/children/${studentId}/requests`, input)
  await ensureSeed()
  const at = new Date().toISOString()
  const s = db.students.find((x) => x.id === studentId)
  const r: MockRequest = {
    id: nextId('req'),
    studentId,
    guardianName: s?.guardians.find((g) => g.isPrimary)?.name ?? null,
    category: input.category,
    title: input.title ?? null,
    content: input.content.trim(),
    preferredAt: input.preferredAt ?? null,
    status: 'REQUESTED',
    createdAt: at,
    lastActivityAt: at,
    replies: [],
  }
  mockRequests.push(r)
  return respond(toPortal(r), 200)
}

export async function replyPortalRequest(studentId: string, id: string, content: string): Promise<PortalRequest> {
  if (REAL_PORTAL) return post<PortalRequest>(`/portal/children/${studentId}/requests/${id}/replies`, { content })
  const r = findMock(id)
  const at = new Date().toISOString()
  r.replies.push({ id: nextId('rr'), authorType: 'GUARDIAN', memberId: null, content: content.trim(), createdAt: at })
  r.status = 'REQUESTED'
  r.lastActivityAt = at
  return respond(toPortal(r), 160)
}

export async function cancelPortalRequest(studentId: string, id: string): Promise<PortalRequest> {
  if (REAL_PORTAL) return post<PortalRequest>(`/portal/children/${studentId}/requests/${id}/cancel`)
  const r = findMock(id)
  if (r.status !== 'REQUESTED') throw new Error('답변 대기 중인 요청만 취소할 수 있습니다.')
  r.status = 'CANCELED'
  return respond(toPortal(r), 120)
}

// ---------------------------------------------------------------- 포털 알림
const mockPortalRead = new Set<string>()

async function mockPortalInbox(): Promise<PortalInbox> {
  await ensureSeed()
  const kids = await listChildren().catch(() => [])
  const kidIds = new Set(kids.map((k) => k.id))
  const items: Omit<PortalNotification, 'read'>[] = []
  const since = today.subtract(30, 'day').toISOString()

  for (const r of mockRequests) {
    if (!kidIds.has(r.studentId)) continue
    const last = r.replies[r.replies.length - 1]
    if (last?.authorType === 'STAFF' && last.createdAt >= since) {
      const name = kids.find((k) => k.id === r.studentId)?.name ?? ''
      items.push({
        key: `REQUEST_REPLY:${last.id}`,
        type: 'REQUEST_REPLY',
        title: `${name} 요청사항에 답변이 달렸어요`,
        body: last.content.slice(0, 60),
        link: `/portal/notices?request=${r.id}&child=${r.studentId}`,
        at: last.createdAt,
      })
    }
  }
  const noticeSince = today.subtract(14, 'day').toISOString()
  for (const n of db.notices.filter((x) => x.publishedAt >= noticeSince)) {
    items.push({ key: `NOTICE:${n.id}`, type: 'NOTICE', title: '새 공지사항', body: n.title, link: `/portal/notices?notice=${n.id}`, at: n.publishedAt })
  }
  for (const inv of db.invoices.filter((i) => kidIds.has(i.studentId) && (i.status === 'UNPAID' || i.status === 'PARTIAL'))) {
    items.push({
      key: `INVOICE_DUE:${inv.id}:${inv.status}`,
      type: 'INVOICE_DUE',
      title: `${kids.find((k) => k.id === inv.studentId)?.name ?? ''} 수강료 납부 안내`,
      body: `${inv.title} · ${(inv.total - inv.paid).toLocaleString('ko-KR')}원 (${inv.dueDate}까지)`,
      link: `/portal/invoices?child=${inv.studentId}`,
      at: null,
    })
  }
  const withRead = items
    .sort((a, b) => (b.at ?? '').localeCompare(a.at ?? ''))
    .slice(0, 30)
    .map((n) => ({ ...n, read: mockPortalRead.has(n.key) }))
  return { unread: withRead.filter((n) => !n.read).length, items: withRead }
}

/** 직원 미리보기면 서버에 학생을 알려 준다 */
const previewQuery = () => {
  const p = getPortalPreview()
  return p ? `?studentId=${p.studentId}` : ''
}

export async function getPortalNotifications(): Promise<PortalInbox> {
  if (REAL_PORTAL) return get<PortalInbox>(`/portal/notifications${previewQuery()}`)
  return respond(await mockPortalInbox(), 60)
}

export async function markPortalNotificationsRead(keys: string[]): Promise<PortalInbox> {
  if (REAL_PORTAL) return post<PortalInbox>(`/portal/notifications/read${previewQuery()}`, { keys })
  keys.forEach((k) => mockPortalRead.add(k))
  return respond(await mockPortalInbox(), 40)
}


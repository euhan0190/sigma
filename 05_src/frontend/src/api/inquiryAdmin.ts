/**
 * 운영 콘솔 — 고객 문의(메인 홈페이지에서 들어온 실시간 채팅·메일 문의·문의게시판). 운영자 누구나.
 * 백엔드: /api/v1/platform/inquiries/**
 */
import { reactive } from 'vue'
import { del, get, isReal, post, put, respond } from './client'

const REAL = isReal('platform')
const BASE = '/platform/inquiries'

export type InquiryCategory = 'SUBSCRIPTION' | 'USAGE' | 'BILLING' | 'PARTNERSHIP' | 'ETC'
export type BoardCategory = 'SUBSCRIPTION' | 'USAGE' | 'BILLING' | 'BUG' | 'ETC'
export const INQUIRY_CATEGORY: Record<InquiryCategory, string> = { SUBSCRIPTION: '도입·구독', USAGE: '사용 방법', BILLING: '결제·요금', PARTNERSHIP: '제휴', ETC: '기타' }
export const BOARD_CATEGORY: Record<BoardCategory, string> = { SUBSCRIPTION: '도입·구독', USAGE: '사용 방법', BILLING: '결제·요금', BUG: '오류 신고', ETC: '기타' }

export interface InquirySummary {
  openChats: number
  unreadChats: number
  newInquiries: number
  unansweredPosts: number
}

export interface MailInquiry {
  id: string
  name: string
  email: string
  phone: string | null
  academyName: string | null
  category: InquiryCategory
  message: string
  status: 'NEW' | 'DONE'
  memo: string | null
  createdAt: string
  handledAt: string | null
  handledBy: string | null
}

export interface BoardRow {
  id: string
  no: number
  title: string
  category: BoardCategory
  authorName: string
  email: string | null
  isPrivate: boolean
  hidden: boolean
  answered: boolean
  createdAt: string
  views: number
}

export interface BoardDetail extends BoardRow {
  content: string
  answer: { content: string; answeredAt: string } | null
}

export interface ChatSession {
  id: string
  name: string | null
  email: string | null
  status: 'OPEN' | 'CLOSED'
  createdAt: string
  lastMessageAt: string
  lastMessage: string | null
  unread: number
}

export interface ChatMessage {
  id: string
  sender: 'VISITOR' | 'OPERATOR' | 'SYSTEM'
  content: string
  createdAt: string
}

export interface InquirySettings {
  notifyEmail: string | null
  chatNotice: string
  chatHoursText: string
}

// ---------------------------------------------------------------- 메뉴 배지 갱신 알림
const listeners = new Set<() => void>()
/** 답변·처리를 하면 메뉴 배지를 바로 다시 불러오게 한다 */
export function notifyInquiryChanged() {
  listeners.forEach((fn) => fn())
}
export function onInquiryChanged(fn: () => void) {
  listeners.add(fn)
  return () => listeners.delete(fn)
}

// ---------------------------------------------------------------- 예시 데이터
const ago = (min: number) => new Date(Date.now() - min * 60_000).toISOString()
let seq = 100
const id = (p: string) => `${p}-${++seq}`
const mock = reactive({
  settings: {
    notifyEmail: 'support@sigma.example',
    chatNotice: '평일 10:00~18:00 상담원이 바로 답변합니다.',
    chatHoursText: '지금은 상담원이 자리에 없습니다. 메시지를 남겨 주시면 확인 후 답변드리거나, 메일 문의를 이용해 주세요.',
  } as InquirySettings,
  inquiries: [
    { id: 'iq-1', name: '이정아', email: 'jeonga@example.com', phone: '010-2345-6789', academyName: '바른수학교습소', category: 'SUBSCRIPTION', message: '학생 80명 정도인데 STANDARD 요금제로 충분한지 궁금합니다. 체험 기간 이후 결제는 어떻게 하나요?', status: 'NEW', memo: null, createdAt: ago(42), handledAt: null, handledBy: null },
    { id: 'iq-2', name: '박도윤', email: 'doyun@example.com', phone: null, academyName: '한빛영어학원', category: 'USAGE', message: '등하원 알림을 알림톡으로 보내려면 어떤 준비가 필요한지 안내 부탁드립니다.', status: 'NEW', memo: null, createdAt: ago(180), handledAt: null, handledBy: null },
    { id: 'iq-3', name: '최서윤', email: 'seoyun@example.com', phone: '010-1111-2222', academyName: null, category: 'PARTNERSHIP', message: '교재 출판사입니다. 교과과정 데이터 제휴를 제안드리고 싶습니다.', status: 'DONE', memo: '영업팀 전달 완료', createdAt: ago(60 * 26), handledAt: ago(60 * 20), handledBy: '운영자' },
  ] as MailInquiry[],
  board: [
    { id: 'bd-1', no: 3, title: '학부모 포털 초대 문자가 안 갑니다', category: 'BUG', authorName: '김민준', email: 'minjun@example.com', isPrivate: false, hidden: false, answered: false, createdAt: ago(90), views: 12, content: '학생 상세에서 포털 초대를 눌렀는데 문자가 오지 않는다고 하십니다. 확인 부탁드립니다.', answer: null },
    { id: 'bd-2', no: 2, title: '요금제 변경은 언제 적용되나요?', category: 'BILLING', authorName: '오하린', email: null, isPrivate: true, hidden: false, answered: true, createdAt: ago(60 * 30), views: 4, content: '다음 달부터 PREMIUM으로 올리고 싶습니다. 바로 적용되는지 궁금합니다.', answer: { content: '요금제 업그레이드는 즉시 적용되고, 남은 기간은 일할 계산됩니다.', answeredAt: ago(60 * 28) } },
    { id: 'bd-3', no: 1, title: 'AI 문제 생성은 어떤 과목까지 되나요?', category: 'USAGE', authorName: '정우진', email: 'woojin@example.com', isPrivate: false, hidden: false, answered: true, createdAt: ago(60 * 72), views: 37, content: '수학 말고 영어 문법 문제도 만들 수 있나요?', answer: { content: '교과과정 메뉴에 과목·단원을 등록하면 어느 과목이든 생성할 수 있습니다.', answeredAt: ago(60 * 70) } },
  ] as BoardDetail[],
  chats: [
    { id: 'ch-1', name: '방문자 2481', email: null, status: 'OPEN', createdAt: ago(6), lastMessageAt: ago(1), lastMessage: '체험 기간에도 학부모 앱을 쓸 수 있나요?', unread: 1 },
    { id: 'ch-2', name: '강지유', email: 'jiyu@example.com', status: 'OPEN', createdAt: ago(35), lastMessageAt: ago(20), lastMessage: '네 감사합니다!', unread: 0 },
    { id: 'ch-3', name: '방문자 1904', email: null, status: 'CLOSED', createdAt: ago(60 * 5), lastMessageAt: ago(60 * 5 - 8), lastMessage: '알겠습니다.', unread: 0 },
  ] as ChatSession[],
  messages: {
    'ch-1': [
      { id: 'm-1', sender: 'SYSTEM', content: '평일 10:00~18:00 상담원이 바로 답변합니다.', createdAt: ago(6) },
      { id: 'm-2', sender: 'VISITOR', content: '안녕하세요, 학원 관리 프로그램 알아보고 있어요.', createdAt: ago(5) },
      { id: 'm-3', sender: 'OPERATOR', content: '안녕하세요! Sigma입니다. 무엇이 궁금하신가요?', createdAt: ago(4) },
      { id: 'm-4', sender: 'VISITOR', content: '체험 기간에도 학부모 앱을 쓸 수 있나요?', createdAt: ago(1) },
    ],
    'ch-2': [
      { id: 'm-5', sender: 'VISITOR', content: '출결 키오스크는 태블릿 아무거나 되나요?', createdAt: ago(34) },
      { id: 'm-6', sender: 'OPERATOR', content: '네, 브라우저가 있는 태블릿이면 됩니다. 홈 화면에 추가해 앱처럼 쓰실 수 있어요.', createdAt: ago(30) },
      { id: 'm-7', sender: 'VISITOR', content: '네 감사합니다!', createdAt: ago(20) },
    ],
    'ch-3': [{ id: 'm-8', sender: 'VISITOR', content: '알겠습니다.', createdAt: ago(60 * 5 - 8) }],
  } as Record<string, ChatMessage[]>,
})

function mockSummary(): InquirySummary {
  return {
    openChats: mock.chats.filter((c) => c.status === 'OPEN').length,
    unreadChats: mock.chats.filter((c) => c.unread > 0).length,
    newInquiries: mock.inquiries.filter((i) => i.status === 'NEW').length,
    unansweredPosts: mock.board.filter((b) => !b.answered && !b.hidden).length,
  }
}
const row = (b: BoardDetail): BoardRow => {
  const { content: _c, answer: _a, ...rest } = b
  return rest
}

// ---------------------------------------------------------------- API
export function getInquirySummary(): Promise<InquirySummary> {
  if (REAL) return get(`${BASE}/summary`)
  return respond(mockSummary(), 60)
}

// 메일 문의
export function listMailInquiries(status: 'NEW' | 'DONE' | 'ALL'): Promise<MailInquiry[]> {
  if (REAL) return get(`${BASE}/inquiries?status=${status}`)
  return respond(mock.inquiries.filter((i) => status === 'ALL' || i.status === status))
}
export function updateMailInquiry(inquiryId: string, body: { status: 'NEW' | 'DONE'; memo?: string | null }): Promise<MailInquiry> {
  if (REAL) return put(`${BASE}/inquiries/${inquiryId}`, body)
  const i = mock.inquiries.find((x) => x.id === inquiryId)!
  i.status = body.status
  if (body.memo !== undefined) i.memo = body.memo
  i.handledAt = body.status === 'DONE' ? new Date().toISOString() : null
  i.handledBy = body.status === 'DONE' ? '나' : null
  return respond(i)
}

// 문의게시판
export function listBoard(status: 'UNANSWERED' | 'ANSWERED' | 'ALL'): Promise<BoardRow[]> {
  if (REAL) return get(`${BASE}/board?status=${status}`)
  return respond(mock.board.filter((b) => status === 'ALL' || (status === 'ANSWERED' ? b.answered : !b.answered)).map(row))
}
export function getBoardPost(postId: string): Promise<BoardDetail> {
  if (REAL) return get(`${BASE}/board/${postId}`)
  return respond(mock.board.find((b) => b.id === postId)!)
}
export function answerBoardPost(postId: string, content: string): Promise<BoardDetail> {
  if (REAL) return put(`${BASE}/board/${postId}/answer`, { content })
  const b = mock.board.find((x) => x.id === postId)!
  b.answer = { content, answeredAt: new Date().toISOString() }
  b.answered = true
  return respond(b)
}
export function setBoardHidden(postId: string, hidden: boolean): Promise<BoardDetail> {
  if (REAL) return put(`${BASE}/board/${postId}/hidden`, { hidden })
  const b = mock.board.find((x) => x.id === postId)!
  b.hidden = hidden
  return respond(b)
}
export function deleteBoardPost(postId: string): Promise<void> {
  if (REAL) return del(`${BASE}/board/${postId}`)
  mock.board.splice(mock.board.findIndex((x) => x.id === postId), 1)
  return respond(undefined)
}

// 실시간 채팅
export function listChats(status: 'OPEN' | 'CLOSED' | 'ALL'): Promise<ChatSession[]> {
  if (REAL) return get(`${BASE}/chats?status=${status}`)
  return respond(
    mock.chats.filter((c) => status === 'ALL' || c.status === status).sort((a, b) => b.lastMessageAt.localeCompare(a.lastMessageAt)),
    60,
  )
}
export function getChatMessages(chatId: string, afterId?: string | null): Promise<{ status: 'OPEN' | 'CLOSED'; messages: ChatMessage[] }> {
  if (REAL) return get(`${BASE}/chats/${chatId}/messages${afterId ? `?afterId=${encodeURIComponent(afterId)}` : ''}`)
  const chat = mock.chats.find((c) => c.id === chatId)!
  chat.unread = 0
  const all = mock.messages[chatId] ?? []
  const from = afterId ? all.findIndex((m) => m.id === afterId) + 1 : 0
  return respond({ status: chat.status, messages: all.slice(from) }, 60)
}
export function sendChatMessage(chatId: string, content: string): Promise<ChatMessage> {
  if (REAL) return post(`${BASE}/chats/${chatId}/messages`, { content })
  const m: ChatMessage = { id: id('m'), sender: 'OPERATOR', content, createdAt: new Date().toISOString() }
  ;(mock.messages[chatId] ??= []).push(m)
  const chat = mock.chats.find((c) => c.id === chatId)!
  chat.lastMessage = content
  chat.lastMessageAt = m.createdAt
  return respond(m, 80)
}
export function closeChat(chatId: string): Promise<void> {
  if (REAL) return post(`${BASE}/chats/${chatId}/close`)
  mock.chats.find((c) => c.id === chatId)!.status = 'CLOSED'
  ;(mock.messages[chatId] ??= []).push({ id: id('m'), sender: 'SYSTEM', content: '상담이 종료되었습니다.', createdAt: new Date().toISOString() })
  return respond(undefined)
}

// 설정
export function getInquirySettings(): Promise<InquirySettings> {
  if (REAL) return get(`${BASE}/settings`)
  return respond({ ...mock.settings })
}
export function saveInquirySettings(body: InquirySettings): Promise<InquirySettings> {
  if (REAL) return put(`${BASE}/settings`, body)
  Object.assign(mock.settings, body)
  return respond({ ...mock.settings })
}

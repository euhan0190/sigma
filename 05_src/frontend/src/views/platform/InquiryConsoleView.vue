<script setup lang="ts">
import { computed, h, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { NButton, NDataTable, NDrawer, NDrawerContent, NEmpty, NForm, NFormItem, NInput, NPopconfirm, NRadioButton, NRadioGroup, NSwitch, NTabPane, NTabs, useMessage, type DataTableColumns } from 'naive-ui'
import { Lock, MessageCircle, Send } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import {
  answerBoardPost,
  BOARD_CATEGORY,
  closeChat,
  deleteBoardPost,
  getBoardPost,
  getChatMessages,
  getInquirySettings,
  getInquirySummary,
  INQUIRY_CATEGORY,
  listBoard,
  listChats,
  listMailInquiries,
  notifyInquiryChanged,
  saveInquirySettings,
  sendChatMessage,
  setBoardHidden,
  updateMailInquiry,
  type BoardDetail,
  type BoardRow,
  type ChatMessage,
  type ChatSession,
  type InquirySettings,
  type InquirySummary,
  type MailInquiry,
} from '@/api/inquiryAdmin'
import { date, fromNow } from '@/utils/format'

/** 운영 콘솔 > 고객 문의: 메인 홈페이지에서 들어온 실시간 채팅·메일 문의·문의게시판 처리 */
const message = useMessage()
const route = useRoute()
const router = useRouter()
type Tab = 'chat' | 'mail' | 'board' | 'settings'
const TABS: Tab[] = ['chat', 'mail', 'board', 'settings']
const tab = ref<Tab>(TABS.includes(route.query.tab as Tab) ? (route.query.tab as Tab) : 'chat')
watch(tab, (t) => router.replace({ query: { ...route.query, tab: t } }))

const summary = ref<InquirySummary | null>(null)
async function loadSummary() {
  try {
    summary.value = await getInquirySummary()
  } catch {
    // 요약을 못 불러와도 각 탭은 쓸 수 있다
  }
}
function changed() {
  void loadSummary()
  notifyInquiryChanged()
}
const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback)

// ================================================================ 실시간 채팅
const chatFilter = ref<'OPEN' | 'CLOSED' | 'ALL'>('OPEN')
const chats = ref<ChatSession[]>([])
const activeChatId = ref<string | null>(null)
const activeChat = computed(() => chats.value.find((c) => c.id === activeChatId.value) ?? null)
const chatStatus = ref<'OPEN' | 'CLOSED'>('OPEN')
const chatMessages = ref<ChatMessage[]>([])
const reply = ref('')
const sending = ref(false)
const scroller = ref<HTMLElement | null>(null)

async function loadChats() {
  try {
    chats.value = await listChats(chatFilter.value)
  } catch (e) {
    message.error(errText(e, '채팅 목록을 불러오지 못했습니다.'))
  }
}
async function scrollToEnd() {
  await nextTick()
  if (scroller.value) scroller.value.scrollTop = scroller.value.scrollHeight
}
async function openChat(c: ChatSession) {
  activeChatId.value = c.id
  chatMessages.value = []
  try {
    const r = await getChatMessages(c.id)
    chatStatus.value = r.status
    chatMessages.value = r.messages
    c.unread = 0
    void scrollToEnd()
    changed()
  } catch (e) {
    message.error(errText(e, '대화를 불러오지 못했습니다.'))
  }
}
/** 열려 있는 대화의 새 메시지만 이어 받는다 */
async function pollActive() {
  const chatId = activeChatId.value
  if (!chatId) return
  const last = chatMessages.value.at(-1)?.id ?? null
  try {
    const r = await getChatMessages(chatId, last)
    if (chatId !== activeChatId.value) return
    chatStatus.value = r.status
    const known = new Set(chatMessages.value.map((m) => m.id))
    const fresh = r.messages.filter((m) => !known.has(m.id))
    if (fresh.length) {
      chatMessages.value.push(...fresh)
      void scrollToEnd()
    }
  } catch {
    // 다음 주기에 다시 시도
  }
}
async function send() {
  const chatId = activeChatId.value
  const text = reply.value.trim()
  if (!chatId || !text) return
  if (text.length > 1000) return message.warning('메시지는 1000자까지 보낼 수 있습니다.')
  sending.value = true
  try {
    const m = await sendChatMessage(chatId, text)
    if (!chatMessages.value.some((x) => x.id === m.id)) chatMessages.value.push(m)
    reply.value = ''
    void scrollToEnd()
    void loadChats()
  } catch (e) {
    message.error(errText(e, '보내지 못했습니다.'))
  } finally {
    sending.value = false
  }
}
function onReplyKey(e: KeyboardEvent) {
  // Enter 보내기, Shift+Enter 줄바꿈 (한글 조합 중 Enter는 무시)
  if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
    e.preventDefault()
    void send()
  }
}
async function endChat() {
  if (!activeChatId.value) return
  try {
    await closeChat(activeChatId.value)
    message.success('상담을 종료했습니다.')
    await pollActive()
    chatStatus.value = 'CLOSED'
    void loadChats()
    changed()
  } catch (e) {
    message.error(errText(e, '종료하지 못했습니다.'))
  }
}
watch(chatFilter, () => void loadChats())

// 채팅 탭을 보고 있을 때만 3초마다 갱신
let chatTimer = 0
function startChatPolling() {
  window.clearInterval(chatTimer)
  chatTimer = window.setInterval(() => {
    if (tab.value !== 'chat' || document.hidden) return
    void loadChats()
    void pollActive()
  }, 3000)
}

// ================================================================ 메일 문의
const mailFilter = ref<'NEW' | 'DONE' | 'ALL'>('NEW')
const mails = ref<MailInquiry[]>([])
const mailLoading = ref(false)
const mailOpen = ref<MailInquiry | null>(null)
const mailMemo = ref('')
const mailSaving = ref(false)
async function loadMails() {
  mailLoading.value = true
  try {
    mails.value = await listMailInquiries(mailFilter.value)
  } catch (e) {
    message.error(errText(e, '메일 문의를 불러오지 못했습니다.'))
  } finally {
    mailLoading.value = false
  }
}
watch(mailFilter, () => void loadMails())
function openMail(m: MailInquiry) {
  mailOpen.value = m
  mailMemo.value = m.memo ?? ''
}
async function saveMail(status: 'NEW' | 'DONE') {
  if (!mailOpen.value) return
  mailSaving.value = true
  try {
    const r = await updateMailInquiry(mailOpen.value.id, { status, memo: mailMemo.value.trim() || null })
    mailOpen.value = r
    message.success(status === 'DONE' ? '처리 완료로 바꿨습니다.' : '저장했습니다.')
    void loadMails()
    changed()
  } catch (e) {
    message.error(errText(e, '저장하지 못했습니다.'))
  } finally {
    mailSaving.value = false
  }
}
const mailColumns: DataTableColumns<MailInquiry> = [
  { title: '상태', key: 'status', width: 96, render: (r) => h(StatusBadge, { tone: r.status === 'NEW' ? 'warning' : 'good', label: r.status === 'NEW' ? '새 문의' : '처리 완료' }) },
  { title: '유형', key: 'category', width: 96, render: (r) => INQUIRY_CATEGORY[r.category] },
  { title: '이름', key: 'name', width: 100 },
  { title: '학원', key: 'academyName', width: 140, render: (r) => r.academyName ?? '-' },
  { title: '내용', key: 'message', ellipsis: { tooltip: false }, render: (r) => r.message },
  { title: '받은 시각', key: 'createdAt', width: 120, render: (r) => fromNow(r.createdAt) },
]

// ================================================================ 문의게시판
const boardFilter = ref<'UNANSWERED' | 'ANSWERED' | 'ALL'>('UNANSWERED')
const posts = ref<BoardRow[]>([])
const boardLoading = ref(false)
const post = ref<BoardDetail | null>(null)
const postOpen = ref(false)
const answerText = ref('')
const answering = ref(false)
async function loadBoard() {
  boardLoading.value = true
  try {
    posts.value = await listBoard(boardFilter.value)
  } catch (e) {
    message.error(errText(e, '게시판을 불러오지 못했습니다.'))
  } finally {
    boardLoading.value = false
  }
}
watch(boardFilter, () => void loadBoard())
async function openPost(r: BoardRow) {
  postOpen.value = true
  post.value = null
  try {
    post.value = await getBoardPost(r.id)
    answerText.value = post.value.answer?.content ?? ''
  } catch (e) {
    message.error(errText(e, '글을 불러오지 못했습니다.'))
    postOpen.value = false
  }
}
async function saveAnswer() {
  if (!post.value) return
  const text = answerText.value.trim()
  if (!text) return message.warning('답변 내용을 입력하세요.')
  answering.value = true
  try {
    post.value = await answerBoardPost(post.value.id, text)
    message.success(post.value.email ? '답변을 등록했습니다. 작성자에게 알림 메일을 보냅니다.' : '답변을 등록했습니다.')
    void loadBoard()
    changed()
  } catch (e) {
    message.error(errText(e, '답변을 저장하지 못했습니다.'))
  } finally {
    answering.value = false
  }
}
async function toggleHidden(hidden: boolean) {
  if (!post.value) return
  try {
    post.value = await setBoardHidden(post.value.id, hidden)
    message.success(hidden ? '게시판에서 숨겼습니다.' : '다시 보이게 했습니다.')
    void loadBoard()
    changed()
  } catch (e) {
    message.error(errText(e, '바꾸지 못했습니다.'))
  }
}
async function removePost() {
  if (!post.value) return
  try {
    await deleteBoardPost(post.value.id)
    message.success('글을 삭제했습니다.')
    postOpen.value = false
    void loadBoard()
    changed()
  } catch (e) {
    message.error(errText(e, '삭제하지 못했습니다.'))
  }
}
const boardColumns: DataTableColumns<BoardRow> = [
  { title: '번호', key: 'no', width: 64 },
  { title: '상태', key: 'answered', width: 100, render: (r) => h(StatusBadge, { tone: r.answered ? 'good' : 'warning', label: r.answered ? '답변 완료' : '답변 대기' }) },
  { title: '유형', key: 'category', width: 96, render: (r) => BOARD_CATEGORY[r.category] },
  {
    title: '제목',
    key: 'title',
    render: (r) =>
      h('span', { class: ['post-title', { muted: r.hidden }] }, [
        r.isPrivate ? h(Lock, { size: 13, 'aria-label': '비밀글' }) : null,
        r.title,
        r.hidden ? h('span', { class: 'tag' }, '숨김') : null,
      ]),
  },
  { title: '작성자', key: 'authorName', width: 100 },
  { title: '조회', key: 'views', width: 64 },
  { title: '작성', key: 'createdAt', width: 110, render: (r) => fromNow(r.createdAt) },
]

// ================================================================ 설정
const settings = ref<InquirySettings | null>(null)
const settingsSaving = ref(false)
async function loadSettings() {
  try {
    settings.value = await getInquirySettings()
  } catch (e) {
    message.error(errText(e, '설정을 불러오지 못했습니다.'))
  }
}
async function saveSettings() {
  const s = settings.value
  if (!s) return
  const email = s.notifyEmail?.trim() || null
  if (email && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) return message.warning('문의 수신 메일 주소를 확인하세요.')
  if (!s.chatNotice.trim() || !s.chatHoursText.trim()) return message.warning('채팅 안내 문구를 입력하세요.')
  settingsSaving.value = true
  try {
    settings.value = await saveInquirySettings({ notifyEmail: email, chatNotice: s.chatNotice.trim(), chatHoursText: s.chatHoursText.trim() })
    message.success('설정을 저장했습니다.')
  } catch (e) {
    message.error(errText(e, '저장하지 못했습니다.'))
  } finally {
    settingsSaving.value = false
  }
}

// ================================================================ 탭 전환 시 불러오기
const loaded = new Set<Tab>()
function loadTab(t: Tab) {
  if (t === 'chat') void loadChats()
  else if (t === 'mail') void loadMails()
  else if (t === 'board') void loadBoard()
  else if (!loaded.has(t)) void loadSettings()
  loaded.add(t)
}
watch(tab, (t) => loadTab(t))
onMounted(() => {
  void loadSummary()
  loadTab(tab.value)
  startChatPolling()
})
onBeforeUnmount(() => window.clearInterval(chatTimer))

const tabLabel = (label: string, count?: number) => () =>
  h('span', { class: 'tab-label' }, [label, count ? h('span', { class: 'tab-count' }, count > 99 ? '99+' : String(count)) : null])
const SENDER_LABEL = { VISITOR: '방문자', OPERATOR: '상담원', SYSTEM: '안내' } as const
</script>

<template>
  <div class="page">
    <PageHeader title="고객 문의" description="메인 홈페이지에서 들어온 실시간 채팅, 메일 문의, 문의게시판 글을 확인하고 답변합니다." />

    <div class="summary rise">
      <div class="stat"><span class="muted small">진행 중 채팅</span><b>{{ summary?.openChats ?? '-' }}</b></div>
      <div class="stat"><span class="muted small">안 읽은 채팅</span><b :class="{ hot: (summary?.unreadChats ?? 0) > 0 }">{{ summary?.unreadChats ?? '-' }}</b></div>
      <div class="stat"><span class="muted small">새 메일 문의</span><b :class="{ hot: (summary?.newInquiries ?? 0) > 0 }">{{ summary?.newInquiries ?? '-' }}</b></div>
      <div class="stat"><span class="muted small">답변 대기 게시글</span><b :class="{ hot: (summary?.unansweredPosts ?? 0) > 0 }">{{ summary?.unansweredPosts ?? '-' }}</b></div>
    </div>

    <NTabs v-model:value="tab" type="line" animated class="card rise tabs">
      <!-- ============================================== 실시간 채팅 -->
      <NTabPane name="chat" :tab="tabLabel('실시간 채팅', summary?.unreadChats)">
        <div class="chat-wrap">
          <aside class="sessions">
            <NRadioGroup v-model:value="chatFilter" size="small" class="filter">
              <NRadioButton value="OPEN">진행 중</NRadioButton>
              <NRadioButton value="CLOSED">종료</NRadioButton>
              <NRadioButton value="ALL">전체</NRadioButton>
            </NRadioGroup>
            <NEmpty v-if="!chats.length" description="채팅이 없습니다" size="small" class="empty" />
            <button v-for="c in chats" :key="c.id" type="button" class="session" :class="{ active: c.id === activeChatId, closed: c.status === 'CLOSED' }" @click="openChat(c)">
              <div class="between">
                <strong>{{ c.name || '방문자' }}</strong>
                <span v-if="c.unread" class="unread">{{ c.unread }}</span>
                <span v-else class="muted small">{{ fromNow(c.lastMessageAt) }}</span>
              </div>
              <div class="muted small ellipsis">{{ c.lastMessage ?? '새 채팅' }}</div>
            </button>
          </aside>
          <section class="conversation">
            <template v-if="activeChat">
              <header class="conv-head">
                <div>
                  <strong>{{ activeChat.name || '방문자' }}</strong>
                  <span v-if="activeChat.email" class="muted small"> · {{ activeChat.email }}</span>
                  <div class="muted small">시작 {{ date(activeChat.createdAt, 'M월 D일 HH:mm') }}</div>
                </div>
                <StatusBadge v-if="chatStatus === 'CLOSED'" tone="neutral" label="종료됨" />
                <NPopconfirm v-else @positive-click="endChat">
                  <template #trigger><NButton size="small" secondary>상담 종료</NButton></template>
                  상담을 종료할까요? 방문자는 더 이상 메시지를 보낼 수 없습니다.
                </NPopconfirm>
              </header>
              <div ref="scroller" class="messages">
                <div v-for="m in chatMessages" :key="m.id" class="msg" :class="m.sender.toLowerCase()">
                  <div class="bubble">{{ m.content }}</div>
                  <div class="meta muted small">{{ SENDER_LABEL[m.sender] }} · {{ date(m.createdAt, 'HH:mm') }}</div>
                </div>
              </div>
              <div v-if="chatStatus === 'OPEN'" class="composer">
                <NInput v-model:value="reply" type="textarea" :autosize="{ minRows: 1, maxRows: 4 }" placeholder="답변을 입력하세요 (Enter 보내기, Shift+Enter 줄바꿈)" :maxlength="1000" @keydown="onReplyKey" />
                <NButton type="primary" :loading="sending" :disabled="!reply.trim()" @click="send"><template #icon><Send :size="16" /></template>보내기</NButton>
              </div>
              <p v-else class="muted small closed-note">종료된 상담입니다.</p>
            </template>
            <div v-else class="placeholder">
              <MessageCircle :size="34" />
              <p class="muted">왼쪽에서 채팅을 고르세요. 열어 둔 대화는 3초마다 새 메시지를 가져옵니다.</p>
            </div>
          </section>
        </div>
      </NTabPane>

      <!-- ============================================== 메일 문의 -->
      <NTabPane name="mail" :tab="tabLabel('메일 문의', summary?.newInquiries)">
        <NRadioGroup v-model:value="mailFilter" size="small" class="filter">
          <NRadioButton value="NEW">새 문의</NRadioButton>
          <NRadioButton value="DONE">처리 완료</NRadioButton>
          <NRadioButton value="ALL">전체</NRadioButton>
        </NRadioGroup>
        <NDataTable :columns="mailColumns" :data="mails" :loading="mailLoading" :bordered="false" size="small" :row-props="(r: MailInquiry) => ({ style: 'cursor: pointer', onClick: () => openMail(r) })" :scroll-x="760" />
      </NTabPane>

      <!-- ============================================== 문의게시판 -->
      <NTabPane name="board" :tab="tabLabel('문의게시판', summary?.unansweredPosts)">
        <NRadioGroup v-model:value="boardFilter" size="small" class="filter">
          <NRadioButton value="UNANSWERED">답변 대기</NRadioButton>
          <NRadioButton value="ANSWERED">답변 완료</NRadioButton>
          <NRadioButton value="ALL">전체</NRadioButton>
        </NRadioGroup>
        <NDataTable :columns="boardColumns" :data="posts" :loading="boardLoading" :bordered="false" size="small" :row-props="(r: BoardRow) => ({ style: 'cursor: pointer', onClick: () => openPost(r) })" :scroll-x="720" />
      </NTabPane>

      <!-- ============================================== 설정 -->
      <NTabPane name="settings" tab="설정">
        <NForm v-if="settings" label-placement="top" class="settings">
          <NFormItem label="문의 수신 메일 주소">
            <NInput v-model:value="settings.notifyEmail" placeholder="support@example.com (비우면 알림 메일을 보내지 않음)" clearable />
          </NFormItem>
          <p class="muted small help">새 메일 문의, 새 게시글, 새 채팅이 오면 이 주소로 알림 메일을 보냅니다. 운영 콘솔 &gt; 연동 설정 &gt; 메일 발송이 켜져 있어야 합니다.</p>
          <NFormItem label="채팅 안내 문구 (채팅창 위에 항상 보임)">
            <NInput v-model:value="settings.chatNotice" type="textarea" :autosize="{ minRows: 2, maxRows: 4 }" :maxlength="300" show-count />
          </NFormItem>
          <NFormItem label="상담원 부재 안내 (상담원이 없을 때 자동으로 보내는 메시지)">
            <NInput v-model:value="settings.chatHoursText" type="textarea" :autosize="{ minRows: 2, maxRows: 5 }" :maxlength="500" show-count />
          </NFormItem>
          <p class="muted small help">최근 5분 안에 이 화면(고객 문의)을 연 운영자가 있으면 홈페이지 채팅에 '상담 가능'으로 표시됩니다.</p>
          <NButton type="primary" :loading="settingsSaving" @click="saveSettings">저장</NButton>
        </NForm>
      </NTabPane>
    </NTabs>

    <!-- 메일 문의 상세 -->
    <NDrawer :show="!!mailOpen" :width="460" placement="right" @update:show="(v: boolean) => !v && (mailOpen = null)">
      <NDrawerContent v-if="mailOpen" title="메일 문의" closable>
        <dl class="info">
          <dt>상태</dt>
          <dd><StatusBadge :tone="mailOpen.status === 'NEW' ? 'warning' : 'good'" :label="mailOpen.status === 'NEW' ? '새 문의' : '처리 완료'" /></dd>
          <dt>유형</dt>
          <dd>{{ INQUIRY_CATEGORY[mailOpen.category] }}</dd>
          <dt>이름</dt>
          <dd>{{ mailOpen.name }}</dd>
          <dt>메일</dt>
          <dd><a :href="`mailto:${mailOpen.email}`">{{ mailOpen.email }}</a></dd>
          <dt>연락처</dt>
          <dd>{{ mailOpen.phone ?? '-' }}</dd>
          <dt>학원</dt>
          <dd>{{ mailOpen.academyName ?? '-' }}</dd>
          <dt>받은 시각</dt>
          <dd>{{ date(mailOpen.createdAt, 'YYYY.MM.DD HH:mm') }}</dd>
          <template v-if="mailOpen.handledAt">
            <dt>처리</dt>
            <dd>{{ date(mailOpen.handledAt, 'YYYY.MM.DD HH:mm') }}{{ mailOpen.handledBy ? ` · ${mailOpen.handledBy}` : '' }}</dd>
          </template>
        </dl>
        <h4 class="sub">문의 내용</h4>
        <p class="body">{{ mailOpen.message }}</p>
        <h4 class="sub">처리 메모 (운영자만 봄)</h4>
        <NInput v-model:value="mailMemo" type="textarea" :autosize="{ minRows: 2, maxRows: 6 }" placeholder="예: 전화 상담 완료, 견적 메일 발송" :maxlength="1000" />
        <p class="muted small help">답변은 메일 프로그램에서 문의자 메일로 직접 보내고, 끝나면 처리 완료로 바꿔 주세요.</p>
        <template #footer>
          <div class="row" style="justify-content: flex-end; gap: 8px">
            <NButton v-if="mailOpen.status === 'DONE'" :loading="mailSaving" @click="saveMail('NEW')">다시 새 문의로</NButton>
            <NButton v-else :loading="mailSaving" @click="saveMail('NEW')">메모만 저장</NButton>
            <NButton v-if="mailOpen.status === 'NEW'" type="primary" :loading="mailSaving" @click="saveMail('DONE')">처리 완료</NButton>
            <NButton v-else type="primary" :loading="mailSaving" @click="saveMail('DONE')">메모 저장</NButton>
          </div>
        </template>
      </NDrawerContent>
    </NDrawer>

    <!-- 게시글 상세·답변 -->
    <NDrawer v-model:show="postOpen" :width="560" placement="right">
      <NDrawerContent :title="post ? `#${post.no} ${post.title}` : '문의게시판'" closable>
        <template v-if="post">
          <div class="post-meta muted small">
            {{ BOARD_CATEGORY[post.category] }} · {{ post.authorName }}<template v-if="post.email"> ({{ post.email }})</template> · {{ date(post.createdAt, 'YYYY.MM.DD HH:mm') }} · 조회 {{ post.views }}
          </div>
          <div class="post-flags">
            <StatusBadge v-if="post.isPrivate" tone="info" label="비밀글" />
            <StatusBadge :tone="post.answered ? 'good' : 'warning'" :label="post.answered ? '답변 완료' : '답변 대기'" />
          </div>
          <p class="body">{{ post.content }}</p>
          <h4 class="sub">{{ post.answer ? `답변 (${date(post.answer.answeredAt, 'YYYY.MM.DD HH:mm')})` : '답변 작성' }}</h4>
          <NInput v-model:value="answerText" type="textarea" :autosize="{ minRows: 5, maxRows: 14 }" placeholder="게시판에 공개되는 답변입니다 (비밀글이면 작성자만 봄)" :maxlength="5000" show-count />
          <div class="row answer-actions">
            <span class="muted small">{{ post.email ? '저장하면 작성자 메일로 답변 알림을 보냅니다.' : '작성자가 메일을 남기지 않아 알림은 보내지 않습니다.' }}</span>
            <NButton type="primary" :loading="answering" @click="saveAnswer">{{ post.answer ? '답변 수정' : '답변 등록' }}</NButton>
          </div>
          <div class="danger-zone">
            <div class="row">
              <NSwitch :value="post.hidden" @update:value="toggleHidden" />
              <span>게시판에서 숨기기 <span class="muted small">(광고·개인정보 노출 글)</span></span>
            </div>
            <NPopconfirm @positive-click="removePost">
              <template #trigger><NButton size="small" type="error" ghost>삭제</NButton></template>
              이 글과 답변을 삭제할까요? 되돌릴 수 없습니다.
            </NPopconfirm>
          </div>
        </template>
      </NDrawerContent>
    </NDrawer>
  </div>
</template>

<style scoped>
.summary {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 16px;
}
.stat {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 14px 16px;
  border: 1px solid var(--border);
  border-radius: 14px;
  background: var(--surface);
}
.stat b {
  font-size: 22px;
}
.stat b.hot {
  color: var(--critical-text);
}
.tabs {
  padding: 8px 18px 18px;
}
.tab-label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.tab-count {
  min-width: 18px;
  padding: 0 5px;
  border-radius: 9px;
  background: var(--critical-text, #d03b3b);
  color: #fff;
  font-size: 11px;
  font-weight: 700;
  line-height: 18px;
  text-align: center;
}
.filter {
  margin: 4px 0 12px;
}

/* 채팅 */
.chat-wrap {
  display: grid;
  grid-template-columns: 280px minmax(0, 1fr);
  gap: 14px;
  min-height: 520px;
}
.sessions {
  display: flex;
  flex-direction: column;
  gap: 6px;
  max-height: 620px;
  overflow: auto;
  padding-right: 4px;
}
.sessions .filter {
  margin: 0 0 6px;
}
.session {
  padding: 10px 12px;
  border: 1px solid var(--border);
  border-radius: 12px;
  background: var(--surface);
  color: inherit;
  font: inherit;
  text-align: left;
  cursor: pointer;
}
.session:hover {
  border-color: var(--brand);
}
.session.active {
  border-color: var(--brand);
  background: var(--surface-2);
}
.session.closed {
  opacity: 0.7;
}
.unread {
  min-width: 20px;
  padding: 0 6px;
  border-radius: 10px;
  background: var(--critical-text, #d03b3b);
  color: #fff;
  font-size: 12px;
  font-weight: 700;
  text-align: center;
}
.ellipsis {
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.empty {
  margin-top: 30px;
}
.conversation {
  display: flex;
  flex-direction: column;
  min-width: 0;
  border: 1px solid var(--border);
  border-radius: 14px;
  background: var(--surface-2);
  overflow: hidden;
}
.conv-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 12px 16px;
  border-bottom: 1px solid var(--border);
  background: var(--surface);
}
.messages {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 10px;
  max-height: 460px;
  min-height: 300px;
  padding: 16px;
  overflow: auto;
}
.msg {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  max-width: 78%;
}
.msg.operator {
  align-self: flex-end;
  align-items: flex-end;
}
.msg.system {
  align-self: center;
  align-items: center;
  max-width: 90%;
}
.bubble {
  padding: 9px 13px;
  border-radius: 14px;
  background: var(--surface);
  border: 1px solid var(--border);
  white-space: pre-wrap;
  word-break: break-word;
}
.msg.operator .bubble {
  background: var(--brand);
  border-color: var(--brand);
  color: #fff;
}
.msg.system .bubble {
  background: transparent;
  border-style: dashed;
  font-size: 13px;
  color: var(--text-2);
}
.meta {
  margin-top: 2px;
}
.composer {
  display: flex;
  align-items: flex-end;
  gap: 8px;
  padding: 10px 12px;
  border-top: 1px solid var(--border);
  background: var(--surface);
}
.closed-note {
  padding: 12px 16px;
  margin: 0;
  border-top: 1px solid var(--border);
  background: var(--surface);
}
.placeholder {
  flex: 1;
  display: grid;
  place-items: center;
  align-content: center;
  gap: 8px;
  padding: 40px;
  color: var(--text-2);
  text-align: center;
}

/* 표·상세 */
:deep(.post-title) {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
:deep(.post-title.muted) {
  opacity: 0.55;
}
:deep(.tag) {
  padding: 0 6px;
  border-radius: 6px;
  background: var(--surface-2);
  font-size: 11px;
}
.info {
  display: grid;
  grid-template-columns: 80px 1fr;
  gap: 6px 10px;
  margin: 0 0 8px;
  font-size: 14px;
}
.info dt {
  color: var(--text-2);
}
.info dd {
  margin: 0;
  word-break: break-all;
}
.sub {
  margin: 16px 0 6px;
  font-size: 13px;
  color: var(--text-2);
}
.body {
  margin: 0;
  padding: 12px 14px;
  border-radius: 12px;
  background: var(--surface-2);
  white-space: pre-wrap;
  word-break: break-word;
}
.help {
  margin: -6px 0 14px;
}
.post-meta {
  margin-bottom: 6px;
}
.post-flags {
  display: flex;
  gap: 6px;
  margin-bottom: 10px;
}
.answer-actions {
  justify-content: space-between;
  align-items: center;
  gap: 10px;
  margin-top: 10px;
}
.danger-zone {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-top: 26px;
  padding-top: 14px;
  border-top: 1px solid var(--border);
}
.danger-zone .row {
  align-items: center;
  gap: 8px;
}
.settings {
  max-width: 640px;
}

@media (max-width: 900px) {
  .summary {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .chat-wrap {
    grid-template-columns: 1fr;
  }
  .sessions {
    max-height: 240px;
  }
}
</style>

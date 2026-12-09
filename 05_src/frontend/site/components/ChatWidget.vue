<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { MessageCircle, Send, X } from '@lucide/vue'
import { api, LINKS, SiteApiError } from '../lib/site'

/**
 * 실시간 채팅 문의 (모든 페이지 오른쪽 아래).
 * 대화방 번호·방문자 토큰은 이 브라우저에만 저장하고, 3초마다 새 메시지를 확인한다.
 */
interface Msg {
  id: string
  sender: 'VISITOR' | 'OPERATOR' | 'SYSTEM'
  content: string
  createdAt: string
}
interface Info {
  chatNotice: string
  chatHoursText: string
  operatorOnline: boolean
}
const STORE = 'sigma.site.chat'

const open = ref(false)
const info = ref<Info | null>(null)
const session = ref<{ sessionId: string; visitorToken: string } | null>(load())
const status = ref<'OPEN' | 'CLOSED'>('OPEN')
const messages = ref<Msg[]>([])
const name = ref('')
const email = ref('')
const text = ref('')
const busy = ref(false)
const error = ref('')
const unread = ref(0)
const list = ref<HTMLElement | null>(null)
let timer: number | undefined

function load() {
  try {
    const raw = localStorage.getItem(STORE)
    return raw ? (JSON.parse(raw) as { sessionId: string; visitorToken: string }) : null
  } catch {
    return null
  }
}
function persist(v: { sessionId: string; visitorToken: string } | null) {
  try {
    if (v) localStorage.setItem(STORE, JSON.stringify(v))
    else localStorage.removeItem(STORE)
  } catch {
    /* 저장소를 쓸 수 없으면 이 화면에서만 유지 */
  }
}

async function loadInfo() {
  try {
    info.value = await api<Info>('/public/site/info')
  } catch {
    info.value = null
  }
}

async function poll() {
  if (!session.value) return
  const last = messages.value.at(-1)?.id
  try {
    const r = await api<{ status: 'OPEN' | 'CLOSED'; messages: Msg[] }>(
      `/public/site/chats/${session.value.sessionId}/messages${last ? `?afterId=${encodeURIComponent(last)}` : ''}`,
      { headers: { 'X-Chat-Token': session.value.visitorToken } },
    )
    status.value = r.status
    if (r.messages.length) {
      const known = new Set(messages.value.map((m) => m.id))
      const fresh = r.messages.filter((m) => !known.has(m.id))
      messages.value.push(...fresh)
      if (!open.value) unread.value += fresh.filter((m) => m.sender !== 'VISITOR').length
      scrollDown()
    }
  } catch (e) {
    // 대화방이 없어졌거나 토큰이 맞지 않으면 새로 시작하게 한다
    if (e instanceof SiteApiError && (e.status === 403 || e.status === 404)) reset()
  }
}

function startPolling() {
  stopPolling()
  timer = window.setInterval(poll, 3000)
}
function stopPolling() {
  if (timer) window.clearInterval(timer)
  timer = undefined
}

async function start() {
  error.value = ''
  busy.value = true
  try {
    const r = await api<{ sessionId: string; visitorToken: string }>('/public/site/chats', {
      method: 'POST',
      json: { name: name.value.trim() || null, email: email.value.trim() || null },
    })
    session.value = r
    persist(r)
    messages.value = []
    status.value = 'OPEN'
    await poll()
    startPolling()
  } catch (e) {
    error.value = e instanceof Error ? e.message : '채팅을 시작하지 못했습니다.'
  } finally {
    busy.value = false
  }
}

async function send() {
  const content = text.value.trim()
  if (!content || !session.value) return
  error.value = ''
  busy.value = true
  try {
    const m = await api<Msg>(`/public/site/chats/${session.value.sessionId}/messages`, {
      method: 'POST',
      json: { content },
      headers: { 'X-Chat-Token': session.value.visitorToken },
    })
    text.value = ''
    if (!messages.value.some((x) => x.id === m.id)) messages.value.push(m)
    scrollDown()
  } catch (e) {
    error.value = e instanceof Error ? e.message : '메시지를 보내지 못했습니다.'
  } finally {
    busy.value = false
  }
}

async function closeChat() {
  if (!session.value) return
  try {
    await api(`/public/site/chats/${session.value.sessionId}/close`, { method: 'POST', headers: { 'X-Chat-Token': session.value.visitorToken } })
  } catch {
    /* 이미 끝난 대화방이어도 새로 시작할 수 있게 지운다 */
  }
  reset()
}

function reset() {
  stopPolling()
  session.value = null
  persist(null)
  messages.value = []
  status.value = 'OPEN'
}

function toggle() {
  open.value = !open.value
  if (open.value) {
    unread.value = 0
    if (!info.value) loadInfo()
    scrollDown()
  }
}

function scrollDown() {
  nextTick(() => {
    if (list.value) list.value.scrollTop = list.value.scrollHeight
  })
}

function onKey(e: KeyboardEvent) {
  if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
    e.preventDefault()
    send()
  }
}

const time = (iso: string) => new Date(iso).toLocaleTimeString('ko-KR', { hour: '2-digit', minute: '2-digit' })

// 다른 곳(예: 고객지원 페이지 버튼)에서 열 수 있게
function openFromEvent() {
  if (!open.value) toggle()
}
onMounted(() => {
  window.addEventListener('sigma:open-chat', openFromEvent)
  if (location.hash === '#chat') openFromEvent()
  if (session.value) {
    poll()
    startPolling()
  }
})
onBeforeUnmount(() => {
  stopPolling()
  window.removeEventListener('sigma:open-chat', openFromEvent)
})
</script>

<template>
  <div class="chat-root">
    <transition name="pop">
      <section v-if="open" class="panel" role="dialog" aria-label="실시간 채팅 문의">
        <header>
          <div class="who">
            <span class="avatar">Σ</span>
            <div>
              <strong>Sigma 상담</strong>
              <small :class="{ online: info?.operatorOnline }">{{ info?.operatorOnline ? '상담원 연결 가능' : '메시지를 남겨 주세요' }}</small>
            </div>
          </div>
          <button type="button" class="icon" aria-label="채팅 닫기" @click="toggle"><X :size="18" /></button>
        </header>

        <div v-if="!session" class="intro">
          <p class="hello">안녕하세요! 👋<br />구독·사용 방법·요금 등 무엇이든 물어보세요.</p>
          <p v-if="info?.chatNotice" class="notice">{{ info.chatNotice }}</p>
          <label class="sr-only" for="chat-name">이름</label>
          <input id="chat-name" v-model="name" class="input" maxlength="30" placeholder="이름 (선택)" />
          <label class="sr-only" for="chat-email">이메일</label>
          <input id="chat-email" v-model="email" class="input" type="email" maxlength="120" placeholder="답변 받을 이메일 (선택)" />
          <button class="btn btn-primary" type="button" :disabled="busy" @click="start">채팅 시작하기</button>
          <p v-if="error" class="err">{{ error }}</p>
          <p class="muted small">급하지 않은 문의는 <a :href="`${LINKS.support}#mail`">메일 문의</a>나 <a :href="LINKS.support">문의게시판</a>도 이용할 수 있어요.</p>
        </div>

        <template v-else>
          <div ref="list" class="msgs" aria-live="polite">
            <p v-if="info?.chatNotice" class="sys">{{ info.chatNotice }}</p>
            <div v-for="m in messages" :key="m.id" class="msg" :class="m.sender.toLowerCase()">
              <div class="bubble">{{ m.content }}</div>
              <time>{{ time(m.createdAt) }}</time>
            </div>
            <p v-if="!messages.length" class="sys">무엇을 도와드릴까요? 메시지를 남겨 주세요.</p>
            <p v-if="status === 'CLOSED'" class="sys">상담이 종료되었습니다.</p>
          </div>
          <div v-if="status === 'OPEN'" class="composer">
            <textarea v-model="text" rows="1" maxlength="1000" placeholder="메시지를 입력하세요" aria-label="메시지" @keydown="onKey" />
            <button type="button" class="send" :disabled="busy || !text.trim()" aria-label="보내기" @click="send"><Send :size="18" /></button>
          </div>
          <p v-if="error" class="err pad">{{ error }}</p>
          <div class="foot">
            <button type="button" class="link" @click="closeChat">{{ status === 'OPEN' ? '상담 종료' : '새 상담 시작' }}</button>
          </div>
        </template>
      </section>
    </transition>

    <button type="button" class="fab" :aria-label="open ? '채팅 닫기' : '실시간 채팅 문의 열기'" @click="toggle">
      <X v-if="open" :size="24" />
      <MessageCircle v-else :size="26" />
      <span v-if="unread && !open" class="badge">{{ unread }}</span>
    </button>
  </div>
</template>

<style scoped>
.chat-root {
  position: fixed;
  right: 22px;
  bottom: 22px;
  z-index: 80;
}
.fab {
  position: relative;
  width: 62px;
  height: 62px;
  border: 0;
  border-radius: 22px;
  color: #fff;
  background: var(--grad);
  box-shadow: 0 18px 40px -14px rgba(100, 87, 249, 0.9);
  display: grid;
  place-items: center;
  cursor: pointer;
  transition: transform 0.2s;
}
.fab:hover {
  transform: translateY(-3px) rotate(-4deg);
}
.badge {
  position: absolute;
  top: -6px;
  right: -6px;
  min-width: 22px;
  height: 22px;
  padding: 0 6px;
  border-radius: 999px;
  background: var(--pink);
  font-size: 12px;
  font-weight: 800;
  display: grid;
  place-items: center;
  border: 2px solid var(--bg);
}
.panel {
  position: absolute;
  right: 0;
  bottom: 78px;
  width: min(380px, calc(100vw - 32px));
  height: min(560px, calc(100vh - 140px));
  display: flex;
  flex-direction: column;
  border-radius: 24px;
  background: var(--surface);
  border: 1px solid var(--border);
  box-shadow: var(--shadow-lg);
  overflow: hidden;
}
header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 16px 16px 16px 18px;
  color: #fff;
  background: var(--grad);
}
.who {
  display: flex;
  gap: 12px;
  align-items: center;
}
.avatar {
  display: grid;
  place-items: center;
  width: 38px;
  height: 38px;
  border-radius: 12px;
  background: rgba(255, 255, 255, 0.2);
  font-weight: 800;
}
.who small {
  display: block;
  font-size: 12px;
  opacity: 0.85;
}
.who small.online::before {
  content: '';
  display: inline-block;
  width: 7px;
  height: 7px;
  margin-right: 5px;
  border-radius: 50%;
  background: #4ade80;
}
.icon {
  border: 0;
  background: rgba(255, 255, 255, 0.18);
  color: #fff;
  width: 34px;
  height: 34px;
  border-radius: 10px;
  display: grid;
  place-items: center;
  cursor: pointer;
}
.intro {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 20px;
  overflow: auto;
}
.hello {
  margin: 0 0 4px;
  font-size: 16px;
  font-weight: 700;
}
.notice {
  margin: 0;
  padding: 10px 12px;
  border-radius: 12px;
  background: var(--surface-2);
  font-size: 13px;
  color: var(--text-2);
}
.intro a {
  color: var(--brand);
  font-weight: 700;
}
.msgs {
  flex: 1;
  overflow: auto;
  padding: 16px;
  display: flex;
  flex-direction: column;
  gap: 10px;
  background: var(--bg);
}
.sys {
  align-self: center;
  margin: 0;
  max-width: 90%;
  text-align: center;
  font-size: 12.5px;
  color: var(--muted);
}
.msg {
  display: flex;
  flex-direction: column;
  max-width: 82%;
}
.msg time {
  font-size: 11px;
  color: var(--muted);
  margin-top: 3px;
}
.msg.visitor {
  align-self: flex-end;
  align-items: flex-end;
}
.msg.system {
  align-self: center;
  max-width: 90%;
}
.bubble {
  padding: 10px 13px;
  border-radius: 16px;
  font-size: 14px;
  white-space: pre-wrap;
  word-break: break-word;
}
.visitor .bubble {
  background: var(--grad);
  color: #fff;
  border-bottom-right-radius: 6px;
}
.operator .bubble {
  background: var(--surface);
  border: 1px solid var(--border);
  border-bottom-left-radius: 6px;
}
.system .bubble {
  background: color-mix(in srgb, var(--amber) 16%, transparent);
  font-size: 13px;
}
.composer {
  display: flex;
  gap: 8px;
  padding: 12px;
  border-top: 1px solid var(--border);
}
.composer textarea {
  flex: 1;
  resize: none;
  max-height: 110px;
  padding: 11px 13px;
  border-radius: 14px;
  border: 1px solid var(--border);
  background: var(--surface-2);
}
.composer textarea:focus {
  outline: none;
  border-color: var(--brand);
}
.send {
  width: 46px;
  border: 0;
  border-radius: 14px;
  background: var(--grad);
  color: #fff;
  display: grid;
  place-items: center;
  cursor: pointer;
}
.send:disabled {
  opacity: 0.4;
  cursor: default;
}
.foot {
  padding: 0 12px 10px;
  text-align: center;
}
.link {
  border: 0;
  background: none;
  color: var(--muted);
  font-size: 13px;
  cursor: pointer;
  text-decoration: underline;
}
.err {
  margin: 0;
  color: var(--pink);
  font-size: 13px;
}
.err.pad {
  padding: 0 14px 6px;
}
.pop-enter-active,
.pop-leave-active {
  transition:
    opacity 0.2s,
    transform 0.25s cubic-bezier(0.2, 0.8, 0.2, 1);
}
.pop-enter-from,
.pop-leave-to {
  opacity: 0;
  transform: translateY(14px) scale(0.97);
}
@media (max-width: 480px) {
  .chat-root {
    right: 14px;
    bottom: 14px;
  }
  .fab {
    width: 56px;
    height: 56px;
  }
}
</style>

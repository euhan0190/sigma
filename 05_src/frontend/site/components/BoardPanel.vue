<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ArrowLeft, Lock, MessageSquareReply, PenLine, Search, Trash2 } from '@lucide/vue'
import { api, fmtDate, SiteApiError } from '../lib/site'

/**
 * 문의게시판. 목록 → 상세(비밀글은 작성 비밀번호) → 글쓰기·삭제.
 * 화면 상태는 주소의 ?post=<id> / ?write=1 로 남겨 새로고침·공유에도 유지한다.
 */
interface Row {
  id: string
  no: number
  title: string
  category: string
  authorName: string
  isPrivate: boolean
  answered: boolean
  createdAt: string
  views: number
}
interface Detail extends Row {
  content: string
  answer: { content: string; answeredAt: string } | null
}
const CATEGORIES: Record<string, string> = { SUBSCRIPTION: '구독·도입', USAGE: '사용 방법', BILLING: '결제·요금', BUG: '오류 신고', ETC: '기타' }
const SIZE = 15

const mode = ref<'list' | 'detail' | 'write'>('list')
const rows = ref<Row[]>([])
const total = ref(0)
const page = ref(0)
const q = ref('')
const category = ref('')
const loading = ref(false)
const listError = ref('')

const detail = ref<Detail | null>(null)
const locked = ref<{ id: string; title: string } | null>(null)
const pw = ref('')
const pwError = ref('')
const savedPw = ref('')

const form = ref(blankForm())
const formError = ref('')
const busy = ref(false)

function blankForm() {
  return { title: '', category: 'USAGE', content: '', authorName: '', email: '', password: '', isPrivate: true, agree: false, website: '' }
}

function setUrl(params: Record<string, string | null>) {
  const u = new URL(location.href)
  for (const k of ['post', 'write']) u.searchParams.delete(k)
  for (const [k, v] of Object.entries(params)) if (v) u.searchParams.set(k, v)
  u.hash = 'board'
  history.pushState(null, '', u)
}

async function loadList() {
  loading.value = true
  listError.value = ''
  try {
    const p = new URLSearchParams({ page: String(page.value), size: String(SIZE) })
    if (q.value.trim()) p.set('q', q.value.trim())
    if (category.value) p.set('category', category.value)
    const r = await api<{ items: Row[]; total: number; page: number; size: number }>(`/public/site/board?${p}`)
    rows.value = r.items
    total.value = r.total
  } catch (e) {
    listError.value = e instanceof Error ? e.message : '목록을 불러오지 못했습니다.'
    rows.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

function search() {
  page.value = 0
  loadList()
}
const pages = () => Math.max(1, Math.ceil(total.value / SIZE))
function go(p: number) {
  page.value = Math.min(Math.max(0, p), pages() - 1)
  loadList()
  document.getElementById('board')?.scrollIntoView({ behavior: 'smooth' })
}

async function open(id: string, password?: string, push = true) {
  pwError.value = ''
  try {
    const headers: Record<string, string> = {}
    if (password) headers['X-Board-Password'] = password
    detail.value = await api<Detail>(`/public/site/board/${id}`, { headers })
    savedPw.value = password ?? ''
    locked.value = null
    mode.value = 'detail'
    if (push) setUrl({ post: id })
  } catch (e) {
    if (e instanceof SiteApiError && (e.code === 'BOARD_LOCKED' || e.status === 403)) {
      const row = rows.value.find((r) => r.id === id)
      if (locked.value && password) pwError.value = '비밀번호가 맞지 않습니다.'
      locked.value = { id, title: row?.title ?? '비밀글' }
      mode.value = 'detail'
      detail.value = null
      if (push) setUrl({ post: id })
    } else {
      listError.value = e instanceof Error ? e.message : '글을 불러오지 못했습니다.'
      backToList()
    }
  }
}

function unlock() {
  if (!locked.value || !pw.value) return
  open(locked.value.id, pw.value, false)
}

async function remove() {
  if (!detail.value) return
  const password = savedPw.value || window.prompt('글을 쓸 때 정한 비밀번호를 입력하세요.') || ''
  if (!password) return
  if (!window.confirm('이 글을 삭제할까요? 삭제하면 되돌릴 수 없습니다.')) return
  try {
    await api(`/public/site/board/${detail.value.id}`, { method: 'DELETE', headers: { 'X-Board-Password': password } })
    backToList()
    loadList()
  } catch (e) {
    window.alert(e instanceof SiteApiError && e.status === 403 ? '비밀번호가 맞지 않습니다.' : e instanceof Error ? e.message : '삭제하지 못했습니다.')
  }
}

function backToList(push = true) {
  mode.value = 'list'
  detail.value = null
  locked.value = null
  pw.value = ''
  savedPw.value = ''
  if (push) setUrl({})
}

function startWrite() {
  form.value = blankForm()
  formError.value = ''
  mode.value = 'write'
  setUrl({ write: '1' })
}

async function submit() {
  const f = form.value
  formError.value = ''
  if (f.title.trim().length < 2) formError.value = '제목을 2자 이상 입력하세요.'
  else if (f.content.trim().length < 10) formError.value = '내용을 10자 이상 입력하세요.'
  else if (!f.authorName.trim()) formError.value = '이름을 입력하세요.'
  else if (f.email.trim() && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(f.email.trim())) formError.value = '메일 주소 형식을 확인하세요.'
  else if (f.password.length < 4 || f.password.length > 20) formError.value = '비밀번호는 4~20자로 정하세요.'
  else if (!f.agree) formError.value = '개인정보 수집·이용에 동의해 주세요.'
  if (formError.value) return
  busy.value = true
  try {
    const r = await api<{ id: string }>('/public/site/board', {
      method: 'POST',
      json: {
        title: f.title.trim(),
        category: f.category,
        content: f.content.trim(),
        authorName: f.authorName.trim(),
        email: f.email.trim() || null,
        password: f.password,
        isPrivate: f.isPrivate,
        website: f.website,
      },
    })
    const password = f.password
    page.value = 0
    await loadList()
    await open(r.id, password)
  } catch (e) {
    formError.value = e instanceof Error ? e.message : '글을 올리지 못했습니다.'
  } finally {
    busy.value = false
  }
}

function syncFromUrl() {
  const u = new URL(location.href)
  const post = u.searchParams.get('post')
  if (u.searchParams.get('write')) {
    form.value = blankForm()
    mode.value = 'write'
  } else if (post) open(post, undefined, false)
  else backToList(false)
}

onMounted(() => {
  loadList()
  syncFromUrl()
  window.addEventListener('popstate', syncFromUrl)
})
</script>

<template>
  <div class="board">
    <!-- 목록 -->
    <template v-if="mode === 'list'">
      <div class="toolbar">
        <div class="filters">
          <button type="button" :class="{ on: !category }" @click="(category = ''), search()">전체</button>
          <button v-for="(label, key) in CATEGORIES" :key="key" type="button" :class="{ on: category === key }" @click="(category = key), search()">{{ label }}</button>
        </div>
        <form class="search" role="search" @submit.prevent="search">
          <Search :size="17" />
          <input v-model="q" type="search" maxlength="50" placeholder="제목·내용 검색" aria-label="게시판 검색" />
        </form>
        <button type="button" class="btn btn-primary btn-sm" @click="startWrite"><PenLine :size="16" /> 질문하기</button>
      </div>

      <p v-if="listError" class="alert err">{{ listError }}</p>
      <ul class="list" :class="{ dim: loading }">
        <li v-for="r in rows" :key="r.id">
          <button type="button" class="row" @click="open(r.id)">
            <span class="no">{{ r.no }}</span>
            <span class="cat">{{ CATEGORIES[r.category] ?? r.category }}</span>
            <span class="title">
              <Lock v-if="r.isPrivate" :size="14" class="lock" />
              {{ r.title }}
            </span>
            <span class="state" :class="{ done: r.answered }">{{ r.answered ? '답변 완료' : '답변 대기' }}</span>
            <span class="meta">{{ r.authorName }} · {{ fmtDate(r.createdAt) }} · 조회 {{ r.views }}</span>
          </button>
        </li>
        <li v-if="!loading && !rows.length && !listError" class="empty">아직 글이 없습니다. 첫 질문을 남겨 보세요.</li>
      </ul>
      <nav v-if="pages() > 1" class="pager" aria-label="페이지">
        <button type="button" :disabled="page === 0" @click="go(page - 1)">이전</button>
        <span>{{ page + 1 }} / {{ pages() }}</span>
        <button type="button" :disabled="page >= pages() - 1" @click="go(page + 1)">다음</button>
      </nav>
    </template>

    <!-- 상세 -->
    <template v-else-if="mode === 'detail'">
      <button type="button" class="back" @click="backToList()"><ArrowLeft :size="16" /> 목록</button>
      <div v-if="locked" class="locked card">
        <Lock :size="28" />
        <h3>비밀글입니다</h3>
        <p class="muted">글을 쓸 때 정한 비밀번호를 입력하면 볼 수 있습니다.</p>
        <form class="unlock" @submit.prevent="unlock">
          <input v-model="pw" class="input" type="password" maxlength="20" placeholder="비밀번호" aria-label="비밀번호" autocomplete="current-password" />
          <button class="btn btn-primary" type="submit">확인</button>
        </form>
        <p v-if="pwError" class="err-text">{{ pwError }}</p>
      </div>
      <article v-else-if="detail" class="post card">
        <header>
          <span class="cat">{{ CATEGORIES[detail.category] ?? detail.category }}</span>
          <h3><Lock v-if="detail.isPrivate" :size="18" class="lock" /> {{ detail.title }}</h3>
          <p class="meta">{{ detail.authorName }} · {{ fmtDate(detail.createdAt, true) }} · 조회 {{ detail.views }}</p>
        </header>
        <div class="content">{{ detail.content }}</div>
        <section v-if="detail.answer" class="answer">
          <h4><MessageSquareReply :size="18" /> Sigma 답변 <small>{{ fmtDate(detail.answer.answeredAt, true) }}</small></h4>
          <div class="content">{{ detail.answer.content }}</div>
        </section>
        <p v-else class="waiting">아직 답변을 준비하고 있습니다. 메일 주소를 남기셨다면 답변이 달리면 알려 드립니다.</p>
        <footer>
          <button type="button" class="btn btn-ghost btn-sm" @click="remove"><Trash2 :size="15" /> 삭제</button>
        </footer>
      </article>
    </template>

    <!-- 글쓰기 -->
    <template v-else>
      <button type="button" class="back" @click="backToList()"><ArrowLeft :size="16" /> 목록</button>
      <form class="write card form-grid" novalidate @submit.prevent="submit">
        <div class="field full">
          <label for="b-title">제목<span class="req">*</span></label>
          <input id="b-title" v-model="form.title" class="input" maxlength="100" />
        </div>
        <div class="field">
          <label for="b-cat">분류</label>
          <select id="b-cat" v-model="form.category" class="select">
            <option v-for="(label, key) in CATEGORIES" :key="key" :value="key">{{ label }}</option>
          </select>
        </div>
        <div class="field">
          <label for="b-name">이름<span class="req">*</span></label>
          <input id="b-name" v-model="form.authorName" class="input" maxlength="30" autocomplete="name" />
        </div>
        <div class="field full">
          <label for="b-content">내용<span class="req">*</span></label>
          <textarea id="b-content" v-model="form.content" class="textarea" maxlength="5000" placeholder="궁금한 점을 자세히 적어 주세요. 학생·보호자 연락처 같은 개인정보는 적지 마세요." />
        </div>
        <div class="field">
          <label for="b-email">답변 알림 메일 (선택, 공개 안 함)</label>
          <input id="b-email" v-model="form.email" class="input" type="email" maxlength="120" autocomplete="email" />
        </div>
        <div class="field">
          <label for="b-pw">비밀번호<span class="req">*</span> <small class="muted">(4~20자, 열람·삭제용)</small></label>
          <input id="b-pw" v-model="form.password" class="input" type="password" maxlength="20" autocomplete="new-password" />
        </div>
        <div class="hp" aria-hidden="true">
          <label for="b-website">웹사이트</label>
          <input id="b-website" v-model="form.website" tabindex="-1" autocomplete="off" />
        </div>
        <label class="check full"><input v-model="form.isPrivate" type="checkbox" /> <span><b>비밀글</b> — 본인(비밀번호)과 운영자만 내용을 볼 수 있습니다.</span></label>
        <label class="check full privacy"><input v-model="form.agree" type="checkbox" /> <span><b>개인정보 수집·이용 동의 (필수)</b> — 수집 항목: 이름, 메일 주소(선택) / 목적: 문의 답변·답변 알림 / 보유 기간: 글 삭제 시까지. 목록에는 이름 가운데 글자를 가려서 보여 줍니다.</span></label>
        <p v-if="formError" class="alert err full" role="alert">{{ formError }}</p>
        <div class="full actions">
          <button class="btn btn-ghost" type="button" @click="backToList()">취소</button>
          <button class="btn btn-primary" type="submit" :disabled="busy">{{ busy ? '올리는 중…' : '질문 올리기' }}</button>
        </div>
      </form>
    </template>
  </div>
</template>

<style scoped>
.toolbar {
  display: flex;
  gap: 12px;
  align-items: center;
  flex-wrap: wrap;
  margin-bottom: 16px;
}
.filters {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
  flex: 1;
}
.filters button {
  padding: 7px 14px;
  border-radius: 999px;
  border: 1px solid var(--border);
  background: var(--surface);
  font-weight: 700;
  font-size: 13px;
  cursor: pointer;
  color: var(--text-2);
}
.filters button.on {
  background: var(--text);
  color: var(--bg);
  border-color: transparent;
}
.search {
  display: flex;
  align-items: center;
  gap: 8px;
  height: 38px;
  padding: 0 12px;
  border-radius: 11px;
  border: 1px solid var(--border);
  background: var(--surface);
  color: var(--muted);
}
.search input {
  border: 0;
  background: none;
  outline: none;
  width: 180px;
  color: var(--text);
}
.list {
  list-style: none;
  margin: 0;
  padding: 0;
  border-top: 2px solid var(--text);
  transition: opacity 0.2s;
}
.list.dim {
  opacity: 0.5;
}
.row {
  width: 100%;
  display: grid;
  grid-template-columns: 56px 92px 1fr auto;
  grid-template-areas: 'no cat title state' 'no cat meta state';
  align-items: center;
  gap: 2px 14px;
  padding: 16px 8px;
  border: 0;
  border-bottom: 1px solid var(--border);
  background: none;
  text-align: left;
  cursor: pointer;
  transition: background 0.2s;
}
.row:hover {
  background: color-mix(in srgb, var(--brand) 5%, transparent);
}
.row .no {
  grid-area: no;
  color: var(--muted);
  font-size: 14px;
  text-align: center;
}
.row .cat {
  grid-area: cat;
}
.cat {
  justify-self: start;
  padding: 3px 10px;
  border-radius: 999px;
  background: var(--surface-2);
  color: var(--text-2);
  font-size: 12px;
  font-weight: 700;
}
.row .title {
  grid-area: title;
  font-weight: 700;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.lock {
  color: var(--muted);
  vertical-align: -2px;
}
.row .meta {
  grid-area: meta;
  color: var(--muted);
  font-size: 13px;
}
.state {
  grid-area: state;
  padding: 4px 12px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 800;
  background: color-mix(in srgb, var(--amber) 18%, transparent);
  color: #b26b00;
}
.state.done {
  background: color-mix(in srgb, var(--green) 16%, transparent);
  color: #0a8a4f;
}
.empty {
  padding: 48px 0;
  text-align: center;
  color: var(--muted);
}
.pager {
  display: flex;
  justify-content: center;
  align-items: center;
  gap: 16px;
  margin-top: 18px;
  color: var(--text-2);
}
.pager button {
  padding: 8px 16px;
  border-radius: 10px;
  border: 1px solid var(--border);
  background: var(--surface);
  cursor: pointer;
  font-weight: 700;
}
.pager button:disabled {
  opacity: 0.4;
  cursor: default;
}
.back {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 14px;
  border: 0;
  background: none;
  color: var(--text-2);
  font-weight: 700;
  cursor: pointer;
}
.locked {
  max-width: 460px;
  margin: 0 auto;
  padding: 36px;
  text-align: center;
  color: var(--text-2);
}
.locked h3 {
  margin-top: 10px;
  color: var(--text);
}
.unlock {
  display: flex;
  gap: 8px;
  margin-top: 16px;
}
.err-text {
  color: var(--pink);
  font-size: 14px;
}
.post {
  padding: 32px;
}
.post h3 {
  margin-top: 10px;
  font-size: 24px;
}
.post .meta {
  color: var(--muted);
  font-size: 14px;
  margin: 8px 0 0;
}
.post .content {
  margin-top: 22px;
  white-space: pre-wrap;
  word-break: break-word;
  line-height: 1.8;
}
.answer {
  margin-top: 28px;
  padding: 22px 24px;
  border-radius: 18px;
  background:
    linear-gradient(var(--surface-2), var(--surface-2)) padding-box,
    var(--grad) border-box;
  border: 1px solid transparent;
}
.answer h4 {
  display: flex;
  gap: 8px;
  align-items: center;
  color: var(--brand);
}
.answer h4 small {
  color: var(--muted);
  font-weight: 500;
}
.answer .content {
  margin-top: 10px;
}
.waiting {
  margin-top: 26px;
  padding: 14px 16px;
  border-radius: 12px;
  background: var(--surface-2);
  color: var(--text-2);
  font-size: 14px;
}
.post footer {
  margin-top: 24px;
  display: flex;
  justify-content: flex-end;
}
.write {
  padding: 30px;
}
.privacy {
  padding: 14px 16px;
  border-radius: 14px;
  background: var(--surface-2);
}
.actions {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
}
@media (max-width: 640px) {
  .search {
    flex: 1;
  }
  .search input {
    width: 100%;
  }
  .row {
    grid-template-columns: auto 1fr;
    grid-template-areas: 'cat state' 'title title' 'meta meta';
    gap: 6px 10px;
  }
  .row .no {
    display: none;
  }
  .row .title {
    white-space: normal;
  }
  .row .state {
    justify-self: end;
  }
  .post,
  .write {
    padding: 22px 18px;
  }
}
</style>

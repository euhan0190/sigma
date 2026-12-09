<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { ArrowRight, BookOpen, FileText, Mail, MessageCircle } from '@lucide/vue'
import '../styles/docs.css'
import { DOC_GROUPS, findDoc, type DocEntry } from '../content/docs'
import { href, LINKS } from '../lib/site'

/**
 * 사용자 문서 (docs.html, docs.html?doc=03-students#s5).
 * 본문은 배포된 정적 문서(/docs/doc/<name>.html)를 읽어 <main class="doc"> 안쪽만 보여 주고,
 * 문서 사이 링크는 이 페이지 주소로 바꿔 새로고침 없이 이동한다. 원본 문서(/docs/)는 그대로 둔다.
 */
const current = ref<DocEntry | null>(null)
const html = ref('')
const loading = ref(false)
const error = ref('')
const cache = new Map<string, string>()

const DOC_LINK = /^(\d{2}-[a-z0-9-]+)\.html(#[\w-]+)?$/i

/** 원본 문서 HTML → 이 페이지에 넣을 본문 (스크립트·이벤트 속성 제거, 링크 바꾸기) */
function extract(source: string): string {
  const doc = new DOMParser().parseFromString(source, 'text/html')
  const main = doc.querySelector('main.doc')
  if (!main) throw new Error('문서 형식을 읽지 못했습니다.')
  main.querySelectorAll('script, iframe, object, embed, style, link').forEach((el) => el.remove())
  main.querySelectorAll('*').forEach((el) => {
    for (const attr of [...el.attributes]) if (/^on/i.test(attr.name)) el.removeAttribute(attr.name)
  })
  main.querySelectorAll<HTMLAnchorElement>('a[href]').forEach((a) => {
    const raw = a.getAttribute('href') ?? ''
    const m = raw.match(DOC_LINK)
    if (m) {
      a.setAttribute('href', `docs.html?doc=${m[1]}${m[2] ?? ''}`)
      a.dataset.doc = m[1]
      if (m[2]) a.dataset.anchor = m[2].slice(1)
    } else if (raw.startsWith('../sigma_doc.html')) {
      a.setAttribute('href', 'docs.html')
      a.dataset.doc = ''
    } else if (/^https?:/i.test(raw)) {
      a.setAttribute('target', '_blank')
      a.setAttribute('rel', 'noopener')
    } else if (raw.startsWith('javascript:')) {
      a.removeAttribute('href')
    }
  })
  return main.innerHTML
}

async function load(name: string | null, anchor?: string) {
  error.value = ''
  const entry = findDoc(name)
  current.value = entry
  if (!entry) {
    html.value = ''
    document.title = '사용자 문서 · Sigma 학원관리'
    scrollTo(anchor)
    return
  }
  document.title = `${entry.title} · 사용자 문서 · Sigma 학원관리`
  loading.value = true
  try {
    let body = cache.get(entry.name)
    if (!body) {
      const res = await fetch(href(`docs/doc/${entry.name}.html`), { credentials: 'omit' })
      if (!res.ok) throw new Error('문서를 불러오지 못했습니다.')
      body = extract(await res.text())
      cache.set(entry.name, body)
    }
    html.value = body
  } catch (e) {
    html.value = ''
    error.value = e instanceof Error ? e.message : '문서를 불러오지 못했습니다.'
  } finally {
    loading.value = false
  }
  scrollTo(anchor)
}

function scrollTo(anchor?: string) {
  nextTick(() => {
    const target = anchor ? document.getElementById(anchor) : null
    if (target) target.scrollIntoView({ behavior: 'smooth', block: 'start' })
    else window.scrollTo({ top: 0 })
  })
}

function go(name: string | null, anchor?: string) {
  const url = new URL(href('docs.html'))
  if (name) url.searchParams.set('doc', name)
  if (anchor) url.hash = anchor
  history.pushState(null, '', url)
  if (name === (current.value?.name ?? null) && anchor) scrollTo(anchor)
  else load(name, anchor)
}

function readUrl() {
  const u = new URL(location.href)
  load(u.searchParams.get('doc'), u.hash ? u.hash.slice(1) : undefined)
}

/** 본문 안의 문서 링크·같은 문서 목차 링크를 가로챈다 */
function onContentClick(e: MouseEvent) {
  if (e.defaultPrevented || e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey) return
  const a = (e.target as HTMLElement).closest('a')
  if (!a) return
  const raw = a.getAttribute('href') ?? ''
  if (a.dataset.doc !== undefined) {
    e.preventDefault()
    go(a.dataset.doc || null, a.dataset.anchor)
  } else if (raw.startsWith('#')) {
    e.preventDefault()
    const id = raw.slice(1)
    history.replaceState(null, '', `${location.pathname}${location.search}#${id}`)
    scrollTo(id)
  }
}

const select = computed({
  get: () => current.value?.name ?? '',
  set: (v: string) => go(v || null),
})

const pos = computed(() => {
  const list = DOC_GROUPS.flatMap((g) => g.items)
  const i = current.value ? list.findIndex((d) => d.name === current.value!.name) : -1
  return { i, total: list.length }
})

function openChat() {
  window.dispatchEvent(new Event('sigma:open-chat'))
}

onMounted(() => {
  readUrl()
  window.addEventListener('popstate', readUrl)
})
onBeforeUnmount(() => window.removeEventListener('popstate', readUrl))
</script>

<template>
  <section class="d-hero">
    <div class="mesh" aria-hidden="true"><i></i><i></i><i></i></div>
    <div class="container d-hero-inner">
      <div>
        <span class="eyebrow"><BookOpen :size="15" /> 사용자 문서</span>
        <h1>사용자 문서</h1>
        <p>원장·직원, 학부모, 운영사 관리자가 쓰는 화면을 메뉴 순서대로 정리했습니다. 실제 화면의 메뉴·버튼 이름 그대로 설명합니다.</p>
      </div>
    </div>
  </section>

  <div class="container d-layout">
    <!-- 왼쪽 문서 목록 (휴대폰에서는 선택 상자) -->
    <aside class="d-side">
      <label class="sr-only" for="doc-select">문서 선택</label>
      <select id="doc-select" v-model="select" class="select d-select">
        <option value="">문서 홈 (전체 목록)</option>
        <optgroup v-for="g in DOC_GROUPS" :key="g.label" :label="g.label">
          <option v-for="d in g.items" :key="d.name" :value="d.name">{{ d.title }}</option>
        </optgroup>
      </select>
      <nav class="d-nav" aria-label="문서 목록">
        <a :href="LINKS.docs" :class="{ active: !current }" @click.prevent="go(null)">문서 홈</a>
        <template v-for="g in DOC_GROUPS" :key="g.label">
          <h4>{{ g.label }}</h4>
          <a v-for="d in g.items" :key="d.name" :href="`docs.html?doc=${d.name}`" :class="{ active: current?.name === d.name }" :aria-current="current?.name === d.name ? 'page' : undefined" @click.prevent="go(d.name)">
            {{ d.title }}
          </a>
        </template>
      </nav>
    </aside>

    <main class="d-main">
      <!-- 개요 -->
      <template v-if="!current">
        <section class="support card">
          <div class="support-copy">
            <h2>도움이 필요하신가요?</h2>
            <p>문서로 해결되지 않으면 편한 방법으로 문의하세요.</p>
            <ul>
              <li><b>지금 바로 답이 필요하면</b> — 실시간 채팅 (상담원이 없으면 메시지를 남겨 두세요)</li>
              <li><b>도입·요금·결제처럼 자세한 안내가 필요하면</b> — 메일 문의</li>
              <li><b>다른 학원의 질문과 답변을 보거나 공개 질문을 남기려면</b> — 문의게시판</li>
            </ul>
          </div>
          <div class="support-actions">
            <button type="button" class="btn btn-primary" @click="openChat"><MessageCircle :size="17" /> 실시간 채팅 열기</button>
            <a :href="`${LINKS.support}#mail`" class="btn btn-ghost"><Mail :size="17" /> 메일 문의</a>
            <a :href="LINKS.support" class="btn btn-ghost"><FileText :size="17" /> 문의게시판</a>
          </div>
        </section>

        <div v-for="g in DOC_GROUPS" :key="g.label" class="group">
          <h2 class="group-title">{{ g.label }}</h2>
          <div class="tiles">
            <a v-for="d in g.items" :key="d.name" :href="`docs.html?doc=${d.name}`" class="tile card" @click.prevent="go(d.name)">
              <span class="num">{{ d.name.slice(0, 2) }}</span>
              <h3>{{ d.title }}</h3>
              <p>{{ d.desc }}</p>
              <span class="more">읽기 <ArrowRight :size="14" /></span>
            </a>
          </div>
        </div>
      </template>

      <!-- 문서 본문 -->
      <template v-else>
        <p v-if="loading && !html" class="muted state">문서를 불러오는 중…</p>
        <div v-else-if="error" class="card state-err">
          <p>{{ error }}</p>
          <a :href="href(`docs/doc/${current.name}.html`)" class="btn btn-ghost btn-sm">원본 문서로 열기</a>
        </div>
        <!-- 본문은 우리 서버의 정적 문서(같은 출처)이며, 스크립트·이벤트 속성을 지운 뒤 넣는다 -->
        <article v-else class="doc-content" :class="{ dim: loading }" @click="onContentClick" v-html="html" />
        <p v-if="pos.i >= 0" class="muted small count">{{ pos.i + 1 }} / {{ pos.total }} 문서</p>
        <div class="doc-help card">
          <strong>찾는 내용이 없나요?</strong>
          <div class="doc-help-actions">
            <button type="button" class="btn btn-primary btn-sm" @click="openChat"><MessageCircle :size="15" /> 실시간 채팅</button>
            <a :href="`${LINKS.support}#mail`" class="btn btn-ghost btn-sm"><Mail :size="15" /> 메일 문의</a>
            <a :href="LINKS.support" class="btn btn-ghost btn-sm"><FileText :size="15" /> 문의게시판</a>
          </div>
        </div>
      </template>
    </main>
  </div>
</template>

<style scoped>
.d-hero {
  position: relative;
  padding: calc(var(--nav-h) + 48px) 0 34px;
  overflow: hidden;
}
.d-hero-inner {
  position: relative;
  z-index: 1;
}
.d-hero h1 {
  margin-top: 14px;
  font-size: clamp(32px, 4.2vw, 48px);
  font-weight: 900;
}
.d-hero p {
  max-width: 640px;
  color: var(--text-2);
  font-size: 17px;
}
.d-layout {
  display: grid;
  grid-template-columns: 250px minmax(0, 1fr);
  gap: 32px;
  align-items: start;
  padding-bottom: 100px;
}
.d-side {
  position: sticky;
  top: calc(var(--nav-h) + 16px);
  max-height: calc(100vh - var(--nav-h) - 32px);
  overflow: auto;
  display: flex;
  flex-direction: column;
  gap: 14px;
  scrollbar-width: thin;
}
.d-side > * {
  flex-shrink: 0;
}
.d-select {
  display: none;
}
.d-nav {
  display: flex;
  flex-direction: column;
  padding: 14px;
  border-radius: 20px;
  background: var(--surface);
  border: 1px solid var(--border);
}
.d-nav h4 {
  margin: 14px 10px 6px;
  font-size: 12px;
  color: var(--muted);
  letter-spacing: 0.04em;
}
.d-nav a {
  padding: 7px 12px;
  border-radius: 10px;
  color: var(--text-2);
  font-size: 14.5px;
  font-weight: 600;
  transition:
    background 0.2s,
    color 0.2s;
}
.d-nav a:hover {
  background: var(--surface-2);
  color: var(--text);
}
.d-nav a.active {
  background: color-mix(in srgb, var(--brand) 12%, transparent);
  color: var(--brand);
  font-weight: 800;
}
.doc-help {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 14px;
  flex-wrap: wrap;
  margin-top: 22px;
  padding: 20px 24px;
  border-radius: 20px;
}
.doc-help-actions {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}
.support {
  display: grid;
  grid-template-columns: 1.4fr 1fr;
  gap: 28px;
  align-items: center;
  padding: 30px 32px;
  margin-bottom: 30px;
  border-radius: 24px;
  background:
    radial-gradient(500px 220px at 100% 0%, color-mix(in srgb, var(--brand) 14%, transparent), transparent 60%),
    var(--surface);
}
.support h2 {
  font-size: 24px;
}
.support p {
  color: var(--text-2);
  margin: 6px 0 10px;
}
.support ul {
  margin: 0;
  padding-left: 18px;
  color: var(--text-2);
  font-size: 14.5px;
  display: grid;
  gap: 4px;
}
.support b {
  color: var(--text);
}
.support-actions {
  display: grid;
  gap: 10px;
}
.group-title {
  margin: 28px 0 12px;
  font-size: 18px;
}
.tiles {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(240px, 1fr));
  gap: 14px;
}
.tile {
  display: flex;
  flex-direction: column;
  padding: 20px 22px;
  border-radius: 20px;
  transition:
    transform 0.2s,
    border-color 0.2s,
    box-shadow 0.2s;
}
.tile:hover {
  transform: translateY(-3px);
  border-color: var(--brand);
  box-shadow: var(--shadow);
}
.tile .num {
  color: var(--brand);
  font-size: 12px;
  font-weight: 900;
}
.tile h3 {
  margin: 4px 0 6px;
  font-size: 18px;
}
.tile p {
  margin: 0;
  flex: 1;
  color: var(--text-2);
  font-size: 14px;
}
.more {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  margin-top: 12px;
  color: var(--brand);
  font-size: 13px;
  font-weight: 700;
}
.doc-content.dim {
  opacity: 0.5;
  transition: opacity 0.2s;
}
.state {
  padding: 60px 0;
  text-align: center;
}
.state-err {
  padding: 28px;
  text-align: center;
}
.count {
  margin-top: 14px;
  text-align: center;
}
@media (max-width: 960px) {
  .d-layout {
    grid-template-columns: 1fr;
    gap: 18px;
  }
  .d-side {
    position: sticky;
    top: var(--nav-h);
    z-index: 15;
    max-height: none;
    overflow: visible;
    padding: 10px 0;
    background: var(--bg);
  }
  .d-select {
    display: block;
    font-weight: 700;
  }
  .d-nav {
    display: none;
  }
  .support {
    grid-template-columns: 1fr;
    padding: 24px 20px;
  }
}
</style>

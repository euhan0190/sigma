<script setup lang="ts">
import { computed, nextTick, onMounted, ref } from 'vue'
import { RouterLink } from 'vue-router'
import { NAlert, NButton, NDatePicker, NInput, NSelect, NSpin, NTag, NTooltip, useMessage } from 'naive-ui'
import { Bot, Copy, Eraser, FileText, Send, Settings2, Sparkles, User, Wrench } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import { chatAgent, getAgentPresets, TOOL_LABEL, type AgentMessage, type AgentPreset, type AgentStep } from '@/api/aiAgent'
import { listStudents } from '@/api/academy'
import { useAiAgentStore } from '@/stores/aiAgent'
import { useAppStore } from '@/stores/app'
import { dayjs } from '@/utils/format'

/**
 * AI 에이전트: 학원 데이터를 조회해 통계를 요약하고 학생별 리포트를 쓴다.
 * 학원 자체 LLM 키가 없으면 메뉴가 숨겨지고, 주소로 들어와도 안내만 보여 준다.
 */
interface Turn extends AgentMessage {
  steps?: AgentStep[]
  tokens?: number
  error?: boolean
}

const message = useMessage()
const agent = useAiAgentStore()
const app = useAppStore()
/** 빠른 질문 관리 (학원 설정 > AI 에이전트) */
const canManage = computed(() => app.can('SETTINGS_WRITE'))
const presets = ref<AgentPreset[]>([])
const turns = ref<Turn[]>([])
const input = ref('')
const busy = ref(false)
const listEl = ref<HTMLElement | null>(null)

const students = ref<{ label: string; value: string }[]>([])
const studentId = ref<string | null>(null)
const range = ref<[number, number]>([dayjs().subtract(1, 'month').startOf('month').valueOf(), dayjs().valueOf()])

onMounted(async () => {
  await agent.load()
  if (!agent.available) return
  getAgentPresets()
    .then((r) => (presets.value = r.presets))
    .catch(() => undefined)
  try {
    const list = await listStudents({ status: 'ENROLLED' })
    students.value = list.sort((a, b) => a.name.localeCompare(b.name)).map((s) => ({ label: `${s.name} (${s.grade || '-'})`, value: s.id }))
  } catch {
    // 학생 권한이 없으면 학생 리포트 바로가기만 비어 있다
  }
})


function studentReportPrompt() {
  const s = students.value.find((x) => x.value === studentId.value)
  if (!s) return
  const from = dayjs(range.value[0]).format('YYYY-MM-DD')
  const to = dayjs(range.value[1]).format('YYYY-MM-DD')
  void send(`학생 ${s.label} (studentId: ${studentId.value})의 ${from} ~ ${to} 학부모용 학습 리포트를 작성해 줘.`)
}

async function send(text = input.value) {
  const content = text.trim()
  if (!content || busy.value) return
  turns.value.push({ role: 'user', content })
  input.value = ''
  busy.value = true
  scroll()
  try {
    const history = turns.value.filter((t) => !t.error).map(({ role, content }) => ({ role, content }))
    const r = await chatAgent(history)
    turns.value.push({ role: 'assistant', content: r.answer, steps: r.steps, tokens: r.inputTokens + r.outputTokens })
  } catch (e) {
    turns.value.push({ role: 'assistant', content: e instanceof Error ? e.message : 'AI 에이전트를 부르지 못했습니다.', error: true })
  } finally {
    busy.value = false
    scroll()
  }
}
function onKey(e: KeyboardEvent) {
  if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) {
    e.preventDefault()
    void send()
  }
}
function scroll() {
  void nextTick(() => listEl.value?.scrollTo({ top: listEl.value.scrollHeight, behavior: 'smooth' }))
}
async function copy(text: string) {
  try {
    await navigator.clipboard.writeText(text)
    message.success('복사했습니다.')
  } catch {
    message.error('복사하지 못했습니다.')
  }
}
function clear() {
  turns.value = []
}
const toolText = (s: AgentStep) => `${TOOL_LABEL[s.tool] ?? s.tool} · ${s.summary}`
const modelText = computed(() => (agent.status?.available ? `${agent.status.providerLabel} · ${agent.status.model}` : ''))

// ---------------------------------------------------------------------
// 마크다운 (제목·굵게·코드·목록·표만). HTML은 먼저 이스케이프한다
// ---------------------------------------------------------------------
function esc(s: string) {
  return s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;')
}
function inline(s: string) {
  return esc(s)
    .replace(/`([^`]+)`/g, '<code>$1</code>')
    .replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')
}
const cells = (line: string) => line.trim().replace(/^\||\|$/g, '').split('|').map((c) => c.trim())
function markdown(src: string): string {
  const lines = src.replace(/\r/g, '').split('\n')
  const out: string[] = []
  let list: 'ul' | 'ol' | null = null
  const closeList = () => {
    if (list) out.push(`</${list}>`)
    list = null
  }
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i]!
    const t = line.trim()
    if (t.startsWith('|') && /^\s*\|?\s*:?-{3,}/.test(lines[i + 1] ?? '')) {
      closeList()
      const head = cells(t)
      i++
      const body: string[][] = []
      while (i + 1 < lines.length && lines[i + 1]!.trim().startsWith('|')) body.push(cells(lines[++i]!))
      out.push(
        `<div class="md-table"><table><thead><tr>${head.map((c) => `<th>${inline(c)}</th>`).join('')}</tr></thead><tbody>${body
          .map((r) => `<tr>${r.map((c) => `<td>${inline(c)}</td>`).join('')}</tr>`)
          .join('')}</tbody></table></div>`,
      )
      continue
    }
    const h = /^(#{1,4})\s+(.*)$/.exec(t)
    const ul = /^[-*]\s+(.*)$/.exec(t)
    const ol = /^\d+[.)]\s+(.*)$/.exec(t)
    if (h) {
      closeList()
      const level = Math.min(h[1]!.length + 2, 6)
      out.push(`<h${level}>${inline(h[2]!)}</h${level}>`)
    } else if (ul || ol) {
      const kind = ul ? 'ul' : 'ol'
      if (list !== kind) {
        closeList()
        out.push(`<${kind}>`)
        list = kind
      }
      out.push(`<li>${inline((ul ?? ol)![1]!)}</li>`)
    } else if (!t) {
      closeList()
    } else if (/^-{3,}$/.test(t)) {
      closeList()
      out.push('<hr />')
    } else {
      closeList()
      out.push(`<p>${inline(t)}</p>`)
    }
  }
  closeList()
  return out.join('')
}
</script>

<template>
  <div class="agent">
    <PageHeader title="AI 에이전트" description="학원 데이터를 조회해 통계 요약·학생별 리포트를 작성합니다. AI 답은 검토 후 사용하세요." />

    <NSpin v-if="!agent.status && !agent.available" class="card" />
    <NAlert v-else-if="!agent.available" type="info" class="card">
      {{ agent.status?.message ?? 'AI 에이전트를 쓸 수 없습니다.' }}
      <RouterLink :to="{ path: '/settings', query: { tab: 'ai' } }">AI 연동 설정으로 가기</RouterLink>
    </NAlert>

    <template v-else>
      <section class="card rise quick">
        <div class="quick-row">
          <span class="quick-title muted small"><Sparkles :size="14" /> 빠른 질문</span>
          <NTooltip v-for="p in presets" :key="p.label" :style="{ maxWidth: '360px' }">
            <template #trigger>
              <NButton size="tiny" secondary class="preset" :disabled="busy" @click="send(p.prompt)">{{ p.label }}</NButton>
            </template>
            {{ p.prompt }}
          </NTooltip>
          <span v-if="!presets.length" class="muted small">없음</span>
          <RouterLink v-if="canManage" :to="{ path: '/settings', query: { tab: 'ai-agent' } }" class="manage muted small"><Settings2 :size="13" /> 관리</RouterLink>
        </div>
        <div class="quick-row">
          <span class="quick-title muted small"><FileText :size="14" /> 학생 리포트</span>
          <NSelect v-model:value="studentId" class="student" filterable clearable placeholder="학생 선택" :options="students" size="tiny" />
          <NDatePicker v-model:value="range" type="daterange" size="small" class="range" />
          <NButton size="tiny" type="primary" :disabled="!studentId || busy" @click="studentReportPrompt">리포트 작성</NButton>
          <span class="spacer" />
          <NButton size="tiny" quaternary :disabled="busy || !turns.length" @click="clear"><template #icon><Eraser :size="13" /></template>새 대화</NButton>
        </div>
      </section>

      <section ref="listEl" class="card chat">
        <div v-if="!turns.length" class="empty muted">
          <Bot :size="36" />
          <p>무엇이든 물어보세요. 예: "중2 학생들 이번 달 출석률은?", "김민준 학생 최근 3개월 성적 추이를 정리해 줘"</p>
          <p class="small">{{ modelText }} · 대화는 저장되지 않습니다</p>
        </div>
        <div v-for="(t, i) in turns" :key="i" class="turn" :class="[t.role, { error: t.error }]">
          <div class="avatar"><User v-if="t.role === 'user'" :size="16" /><Bot v-else :size="16" /></div>
          <div class="bubble">
            <div v-if="t.steps?.length" class="steps">
              <NTag v-for="(s, j) in t.steps" :key="j" size="small" :type="s.ok ? 'default' : 'warning'" :bordered="false" :title="s.args">
                <template #icon><Wrench :size="12" /></template>
                {{ toolText(s) }}
              </NTag>
            </div>
            <div v-if="t.role === 'assistant' && !t.error" class="md" v-html="markdown(t.content)" />
            <div v-else class="plain">{{ t.content }}</div>
            <div v-if="t.role === 'assistant' && !t.error" class="actions">
              <NButton size="tiny" quaternary @click="copy(t.content)"><template #icon><Copy :size="13" /></template>복사</NButton>
              <span v-if="t.tokens" class="muted small">토큰 {{ t.tokens.toLocaleString() }}</span>
            </div>
          </div>
        </div>
        <div v-if="busy" class="turn assistant">
          <div class="avatar"><Bot :size="16" /></div>
          <div class="bubble thinking muted"><NSpin :size="14" /> 데이터를 찾아보는 중… (최대 1~2분)</div>
        </div>
      </section>

      <section class="card composer">
        <NInput v-model:value="input" type="textarea" :autosize="{ minRows: 1, maxRows: 5 }" placeholder="질문을 입력하세요 (Ctrl+Enter로 보내기)" :disabled="busy" @keydown="onKey" />
        <NButton type="primary" class="send" :loading="busy" :disabled="!input.trim()" @click="send()"><template #icon><Send :size="15" /></template>보내기</NButton>
      </section>
    </template>
  </div>
</template>

<style scoped>
.agent {
  display: flex;
  flex-direction: column;
  gap: 10px;
  /* 답변 영역이 화면 남은 높이를 모두 쓴다 */
  height: calc(100vh - 150px);
  min-height: 560px;
}
.quick {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding-top: 10px;
  padding-bottom: 10px;
}
.quick-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}
.quick-title {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  min-width: 76px;
}
.preset {
  max-width: 120px;
  padding: 0 8px;
}
.preset :deep(.n-button__content) {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.manage {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  margin-left: 4px;
}
.spacer {
  flex: 1;
}
.student {
  width: 180px;
}
.range {
  width: 240px;
}
.chat {
  flex: 1;
  min-height: 360px;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.empty {
  margin: auto;
  text-align: center;
  max-width: 520px;
}
.turn {
  display: flex;
  gap: 10px;
  align-items: flex-start;
}
.turn.user {
  flex-direction: row-reverse;
}
.avatar {
  flex: none;
  width: 30px;
  height: 30px;
  border-radius: 50%;
  display: grid;
  place-items: center;
  background: var(--brand-grad, #6b6bff);
  color: #fff;
}
.turn.user .avatar {
  background: rgba(127, 136, 163, 0.35);
}
.bubble {
  max-width: min(1100px, 92%);
  padding: 10px 14px;
  border-radius: 12px;
  background: rgba(127, 136, 163, 0.1);
  line-height: 1.6;
  overflow-wrap: anywhere;
}
.turn.user .bubble {
  background: rgba(124, 116, 255, 0.14);
}
.turn.error .bubble {
  background: rgba(240, 80, 80, 0.12);
}
.plain {
  white-space: pre-wrap;
}
.thinking {
  display: flex;
  align-items: center;
  gap: 8px;
}
.steps {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  margin-bottom: 8px;
}
.actions {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 6px;
}
.md :deep(h3),
.md :deep(h4),
.md :deep(h5),
.md :deep(h6) {
  margin: 12px 0 6px;
}
.md :deep(p) {
  margin: 6px 0;
}
.md :deep(ul),
.md :deep(ol) {
  margin: 6px 0;
  padding-left: 20px;
}
.md :deep(code) {
  padding: 1px 4px;
  border-radius: 4px;
  background: rgba(127, 136, 163, 0.18);
}
.md :deep(.md-table) {
  overflow-x: auto;
  margin: 8px 0;
}
.md :deep(table) {
  border-collapse: collapse;
  font-size: 0.92em;
}
.md :deep(th),
.md :deep(td) {
  border: 1px solid rgba(127, 136, 163, 0.3);
  padding: 4px 10px;
  text-align: left;
}
.md :deep(th) {
  background: rgba(127, 136, 163, 0.12);
}
.composer {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding-top: 10px;
  padding-bottom: 10px;
}
.send {
  flex: none;
}
.small {
  font-size: 12px;
}
@media (max-width: 700px) {
  .student,
  .range {
    width: 100%;
  }
  .agent {
    height: auto;
  }
  .chat {
    min-height: 60vh;
  }
}
</style>

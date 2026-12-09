<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { NButton, NDrawer, NDrawerContent, NEmpty, NInput, NSpin, NTabPane, NTabs, useMessage } from 'naive-ui'
import { ArrowUpRight, CalendarClock, MessageSquareText, Search } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import RequestThread from '@/components/RequestThread.vue'
import {
  REQUEST_CATEGORY,
  REQUEST_STATUS,
  changeParentRequestStatus,
  getParentRequest,
  getParentRequestSummary,
  listParentRequests,
  notifySummaryChanged,
  replyParentRequest,
  type RequestDetail,
  type RequestRow,
  type RequestStatus,
  type RequestSummary,
} from '@/api/parentRequests'
import { useAppStore } from '@/stores/app'
import { date, fromNow } from '@/utils/format'

/** 학부모 요청사항: 학부모 포털에서 보낸 상담 요청·문의에 학생별로 답변한다 */
const route = useRoute()
const router = useRouter()
const message = useMessage()
const app = useAppStore()
const canWrite = computed(() => app.can('CONSULT_WRITE'))

type Tab = 'REQUESTED' | 'ANSWERED' | 'DONE' | 'ALL'
const tab = ref<Tab>('REQUESTED')
const keyword = ref('')
const rows = ref<RequestRow[]>([])
const summary = ref<RequestSummary>({ requested: 0, answered: 0, done: 0 })
const loading = ref(false)

async function load() {
  loading.value = true
  try {
    const status: RequestStatus | null = tab.value === 'ALL' ? null : tab.value
    ;[rows.value, summary.value] = await Promise.all([listParentRequests({ status, q: keyword.value }), getParentRequestSummary()])
  } catch (e) {
    message.error(e instanceof Error ? e.message : '요청사항을 불러오지 못했습니다.')
  } finally {
    loading.value = false
  }
}
let searchTimer = 0
watch(keyword, () => {
  window.clearTimeout(searchTimer)
  searchTimer = window.setTimeout(load, 300)
})
watch(tab, load)
let timer = 0
onMounted(() => {
  void load()
  timer = window.setInterval(load, 60_000)
})
onBeforeUnmount(() => window.clearInterval(timer))

// ---------------------------------------------------------------- 상세 드로어 (?id=)
const detail = ref<RequestDetail | null>(null)
const drawerOpen = computed(() => typeof route.query.id === 'string')
const reply = ref('')
const sending = ref(false)

async function openDetail(id: string) {
  detail.value = null
  reply.value = ''
  try {
    detail.value = await getParentRequest(id)
  } catch (e) {
    message.error(e instanceof Error ? e.message : '요청사항을 불러오지 못했습니다.')
    close()
  }
}
watch(
  () => route.query.id,
  (id) => {
    if (typeof id === 'string') void openDetail(id)
  },
  { immediate: true },
)
function select(r: RequestRow) {
  router.replace({ query: { ...route.query, id: r.id } })
}
function close() {
  const rest = { ...route.query }
  delete rest.id
  router.replace({ query: rest })
}

async function send() {
  if (!detail.value || !reply.value.trim()) return message.warning('답변 내용을 입력하세요.')
  if (reply.value.length > 2000) return message.warning('답변은 2,000자까지 쓸 수 있습니다.')
  sending.value = true
  try {
    detail.value = await replyParentRequest(detail.value.id, reply.value.trim())
    reply.value = ''
    message.success('답변을 등록했습니다. 학부모 포털 알림에 표시됩니다.')
    notifySummaryChanged()
    void load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '답변을 등록하지 못했습니다.')
  } finally {
    sending.value = false
  }
}

async function setStatus(status: 'REQUESTED' | 'ANSWERED' | 'DONE') {
  if (!detail.value) return
  try {
    detail.value = await changeParentRequestStatus(detail.value.id, status)
    message.success(status === 'DONE' ? '완료 처리했습니다.' : '다시 열었습니다.')
    notifySummaryChanged()
    void load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '상태를 바꾸지 못했습니다.')
  }
}

const mobile = ref(window.innerWidth < 760)
const drawerWidth = computed(() => (mobile.value ? '100%' : 520))
const preview = (s: string) => (s.length > 80 ? `${s.slice(0, 80)}…` : s)
</script>

<template>
  <div class="page">
    <PageHeader title="요청/상담이력" description="학부모 포털에서 보낸 상담 요청·문의입니다. 학생별로 답변하면 학부모 포털 알림과 상담 이력에 표시됩니다." />

    <div class="summary rise">
      <button type="button" class="sum warn" :class="{ on: tab === 'REQUESTED' }" @click="tab = 'REQUESTED'">
        <span>답변 대기</span><b>{{ summary.requested }}</b>
      </button>
      <button type="button" class="sum" :class="{ on: tab === 'ANSWERED' }" @click="tab = 'ANSWERED'">
        <span>답변함</span><b>{{ summary.answered }}</b>
      </button>
      <button type="button" class="sum" :class="{ on: tab === 'DONE' }" @click="tab = 'DONE'">
        <span>완료</span><b>{{ summary.done }}</b>
      </button>
    </div>

    <section class="card rise list-card">
      <div class="toolbar">
        <NTabs v-model:value="tab" type="segment" size="small" class="tabs">
          <NTabPane name="REQUESTED" tab="답변 대기" />
          <NTabPane name="ANSWERED" tab="답변함" />
          <NTabPane name="DONE" tab="완료" />
          <NTabPane name="ALL" tab="전체" />
        </NTabs>
        <NInput v-model:value="keyword" clearable placeholder="학생 이름 검색" class="search">
          <template #prefix><Search :size="15" /></template>
        </NInput>
      </div>

      <NSpin :show="loading && !rows.length">
        <NEmpty v-if="!loading && !rows.length" :description="tab === 'REQUESTED' ? '답변을 기다리는 요청이 없습니다' : '요청사항이 없습니다'" class="empty" />
        <ul v-else class="rows">
          <li v-for="r in rows" :key="r.id">
            <button type="button" class="row-btn" :class="{ active: route.query.id === r.id, pending: r.status === 'REQUESTED' }" @click="select(r)">
              <div class="top">
                <strong>{{ r.studentName }}</strong>
                <span class="muted small">{{ r.grade }}<template v-if="r.guardianName"> · {{ r.guardianName }} 보호자</template></span>
                <span class="cat">{{ REQUEST_CATEGORY[r.category] }}</span>
                <span class="grow" />
                <StatusBadge :tone="REQUEST_STATUS[r.status].tone" :label="REQUEST_STATUS[r.status].label" />
              </div>
              <p class="text">{{ preview(r.content) }}</p>
              <div class="muted small meta">
                <span>{{ fromNow(r.lastActivityAt) }}</span>
                <span v-if="r.replyCount"><MessageSquareText :size="12" /> 글 {{ r.replyCount }}개<template v-if="r.lastReplyBy === 'GUARDIAN'"> · 학부모 추가 글</template></span>
                <span v-if="r.preferredAt"><CalendarClock :size="12" /> 희망 {{ date(r.preferredAt, 'M/D(dd) HH:mm') }}</span>
              </div>
            </button>
          </li>
        </ul>
      </NSpin>
    </section>

    <NDrawer :show="drawerOpen" :width="drawerWidth" placement="right" @update:show="(v: boolean) => !v && close()">
      <NDrawerContent :title="detail ? `${detail.studentName} 학부모 요청/상담` : '요청/상담이력'" closable :native-scrollbar="false">
        <NSpin :show="!detail">
          <div v-if="detail" class="detail">
            <div class="info">
              <div>
                <div class="row gap">
                  <StatusBadge :tone="REQUEST_STATUS[detail.status].tone" :label="REQUEST_STATUS[detail.status].label" />
                  <span class="cat">{{ REQUEST_CATEGORY[detail.category] }}</span>
                </div>
                <div class="muted small" style="margin-top: 6px">
                  {{ detail.studentName }} {{ detail.grade }}<template v-if="detail.guardianName"> · {{ detail.guardianName }} 보호자</template> · {{ date(detail.createdAt, 'YYYY.MM.DD HH:mm') }}
                </div>
                <div v-if="detail.preferredAt" class="small pref"><CalendarClock :size="13" /> 희망 일시 {{ date(detail.preferredAt, 'M월 D일(dd) HH:mm') }}</div>
              </div>
              <NButton size="small" secondary @click="router.push(`/students/${detail.studentId}?tab=consult`)">
                학생 상세<template #icon><ArrowUpRight :size="14" /></template>
              </NButton>
            </div>

            <h4 v-if="detail.title" class="title">{{ detail.title }}</h4>
            <RequestThread :first="{ content: detail.content, createdAt: detail.createdAt, authorName: `${detail.guardianName ?? ''} 보호자`.trim() }" :replies="detail.replies" mine="STAFF" />
          </div>
        </NSpin>
        <template v-if="detail" #footer>
          <div class="footer">
            <template v-if="canWrite && detail.status !== 'CANCELED'">
              <NInput v-model:value="reply" type="textarea" :autosize="{ minRows: 2, maxRows: 6 }" maxlength="2000" show-count placeholder="답변을 입력하세요. 학부모 포털에 바로 보입니다." />
              <div class="actions">
                <NButton v-if="detail.status !== 'DONE'" secondary @click="setStatus('DONE')">완료 처리</NButton>
                <NButton v-else secondary @click="setStatus('REQUESTED')">다시 열기</NButton>
                <NButton type="primary" :loading="sending" :disabled="!reply.trim()" @click="send">답변 등록</NButton>
              </div>
            </template>
            <p v-else-if="detail.status === 'CANCELED'" class="muted small">학부모가 취소한 요청입니다.</p>
            <p v-else class="muted small">답변하려면 상담 작성 권한(CONSULT_WRITE)이 필요합니다.</p>
          </div>
        </template>
      </NDrawerContent>
    </NDrawer>
  </div>
</template>

<style scoped>
.summary {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 16px;
}
.sum {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  padding: 14px 18px;
  border-radius: 16px;
  border: 1px solid var(--border);
  background: var(--surface);
  color: var(--text);
  cursor: pointer;
  font: inherit;
}
.sum span {
  color: var(--text-2);
  font-size: 13px;
}
.sum b {
  font-size: 22px;
}
.sum.warn b {
  color: var(--warning-text, #b7791f);
}
.sum.on {
  border-color: var(--brand);
  box-shadow: 0 0 0 1px var(--brand) inset;
}
.list-card {
  padding: 16px;
}
.toolbar {
  display: flex;
  gap: 12px;
  align-items: center;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.tabs {
  max-width: 360px;
}
.search {
  max-width: 240px;
  margin-left: auto;
}
.rows {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.row-btn {
  width: 100%;
  text-align: left;
  padding: 12px 14px;
  border-radius: 14px;
  border: 1px solid var(--border);
  background: var(--surface);
  color: var(--text);
  cursor: pointer;
  font: inherit;
}
.row-btn:hover,
.row-btn.active {
  border-color: var(--brand);
}
.row-btn.pending {
  border-left: 3px solid var(--warning-text, #d69e2e);
}
.top {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.grow {
  flex: 1;
}
.cat {
  font-size: 11.5px;
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--surface-2);
  color: var(--text-2);
}
.text {
  margin: 6px 0 4px;
  font-size: 13.5px;
  line-height: 1.5;
}
.meta {
  display: flex;
  gap: 12px;
  flex-wrap: wrap;
}
.meta span {
  display: inline-flex;
  align-items: center;
  gap: 3px;
}
.empty {
  padding: 40px 0;
}
.detail {
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.info {
  display: flex;
  justify-content: space-between;
  gap: 10px;
  align-items: flex-start;
}
.gap {
  gap: 6px;
  align-items: center;
}
.pref {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  margin-top: 6px;
  color: var(--brand);
}
.title {
  margin: 0;
}
.footer {
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
.small {
  font-size: 12px;
}
@media (max-width: 640px) {
  .search {
    max-width: none;
    margin-left: 0;
    width: 100%;
  }
  .sum {
    padding: 10px 12px;
  }
  .sum b {
    font-size: 18px;
  }
}
</style>

<script setup lang="ts">
import { computed, h, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { NButton, NDataTable, NDatePicker, NInput, NPopconfirm, NRadioButton, NRadioGroup, NTooltip, useMessage, type DataTableColumns } from 'naive-ui'
import { DoorOpen, LogIn, LogOut, MonitorSmartphone, RefreshCw, Search, Settings2, Trash2, Users, UserRoundCheck, UserRoundX } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatCard from '@/components/StatCard.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { checkin, deleteCheckin, getCheckinBoard, notifyStateOf, NOTIFY_LABEL, type BoardEvent, type BoardStudent, type CheckinBoard, type Direction } from '@/api/checkin'
import { useAppStore } from '@/stores/app'
import { resend } from '@/api/messagingReal'
import { dayjs } from '@/utils/format'

/** 출결 관리 > 등하원 현황 — 출결 등록 앱(키패드)에서 받은 등원·하원을 실시간으로 본다 (FR-AC-041, 042) */
const app = useAppStore()
const router = useRouter()
const message = useMessage()
const day = ref(Date.now())
const board = ref<CheckinBoard | null>(null)
const loading = ref(false)
const filter = ref<'ALL' | 'NOT_ARRIVED' | 'IN' | 'OUT'>('ALL')
const keyword = ref('')
const canWrite = computed(() => app.can('ATTENDANCE_WRITE'))
const isToday = computed(() => dayjs(day.value).isSame(dayjs(), 'day'))

async function load() {
  loading.value = true
  try {
    board.value = await getCheckinBoard(dayjs(day.value).format('YYYY-MM-DD'))
  } catch (e) {
    message.error(e instanceof Error ? e.message : '등하원 현황을 불러오지 못했습니다.')
  } finally {
    loading.value = false
  }
}
let timer: number | undefined
onMounted(() => {
  void load()
  // 오늘 화면은 30초마다 새로 고친다 (출결 등록 앱에서 들어오는 기록 반영)
  timer = window.setInterval(() => isToday.value && document.visibilityState === 'visible' && void load(), 30_000)
})
onBeforeUnmount(() => clearInterval(timer))
watch(day, load)

const STATE: Record<BoardStudent['state'], { label: string; tone: 'good' | 'info' | 'neutral' }> = {
  IN: { label: '학원에 있음', tone: 'good' },
  OUT: { label: '하원', tone: 'info' },
  NOT_ARRIVED: { label: '미등원', tone: 'neutral' },
}
const CHANNEL: Record<string, string> = { NONE: '알림 사용 안 함', SMS: '문자로 알림', ALIMTALK: '카카오 알림톡으로 알림' }

function hm(iso: string | null) {
  return iso ? dayjs(iso).format('HH:mm') : '-'
}
function stay(s: BoardStudent) {
  if (!s.checkInAt) return '-'
  const end = s.state === 'OUT' && s.checkOutAt ? dayjs(s.checkOutAt) : isToday.value ? dayjs() : null
  if (!end) return '-'
  const m = Math.max(0, end.diff(dayjs(s.checkInAt), 'minute'))
  return m >= 60 ? `${Math.floor(m / 60)}시간 ${m % 60}분` : `${m}분`
}

const rows = computed(() =>
  (board.value?.students ?? []).filter(
    (s) => (filter.value === 'ALL' || s.state === filter.value) && (!keyword.value || s.name.includes(keyword.value.trim()) || s.studentNo.includes(keyword.value.trim())),
  ),
)

/** 실패한 보호자 알림을 다시 보낸다 (발송 이력의 실패 재발송과 같다) */
const canResend = computed(() => app.can('MESSAGE_SEND'))
const resending = ref<string | null>(null)
async function resendNotify(e: BoardEvent) {
  if (!e.messageSendId) return
  resending.value = e.id
  try {
    await resend(e.messageSendId)
    message.success(`${e.name} ${e.direction === 'IN' ? '등원' : '하원'} 알림을 다시 보냅니다.`)
    load()
  } catch (err) {
    message.error(err instanceof Error ? err.message : '다시 보내지 못했습니다.')
  } finally {
    resending.value = null
  }
}

const acting = ref<string | null>(null)
async function manual(s: BoardStudent, direction: Direction) {
  acting.value = s.studentId + direction
  try {
    const r = await checkin(s.studentNo, direction, 'MANUAL')
    const notify = r.notifyStatus === 'QUEUED' ? ' · 보호자 알림 발송' : r.notifyStatus === 'SKIPPED' ? ` · 알림 안 보냄 (${r.notifyMessage})` : ''
    r.duplicate ? message.info(`${s.name} 학생은 방금 ${direction === 'IN' ? '등원' : '하원'} 처리되었습니다.`) : message.success(`${s.name} ${direction === 'IN' ? '등원' : '하원'} 처리${notify}`)
    await load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '처리하지 못했습니다.')
  } finally {
    acting.value = null
  }
}

async function remove(e: BoardEvent) {
  await deleteCheckin(e.id)
  message.success('기록을 삭제했습니다. (이미 보낸 알림은 취소되지 않습니다)')
  await load()
}

const columns = computed<DataTableColumns<BoardStudent>>(() => [
  { title: '번호', key: 'studentNo', width: 76 },
  {
    title: '이름',
    key: 'name',
    minWidth: 110,
    render: (s) => h('a', { class: 'link', onClick: () => router.push(`/students/${s.studentId}`) }, s.name),
  },
  { title: '학년', key: 'grade', width: 70, render: (s) => s.grade ?? '-' },
  { title: '상태', key: 'state', width: 120, render: (s) => h(StatusBadge, { tone: STATE[s.state].tone, label: STATE[s.state].label }) },
  { title: '등원', key: 'checkInAt', width: 74, render: (s) => h('span', { class: 'num' }, hm(s.checkInAt)) },
  { title: '하원', key: 'checkOutAt', width: 74, render: (s) => h('span', { class: 'num' }, hm(s.checkOutAt)) },
  { title: '머문 시간', key: 'stay', width: 104, render: (s) => stay(s) },
  ...(canWrite.value && isToday.value
    ? [
        {
          title: '직접 처리',
          key: 'actions',
          width: 160,
          render: (s: BoardStudent) =>
            h('div', { class: 'row-actions' }, [
              h(NButton, { size: 'tiny', secondary: true, type: 'success', disabled: s.state === 'IN', loading: acting.value === s.studentId + 'IN', onClick: () => manual(s, 'IN') }, { default: () => '등원' }),
              h(NButton, { size: 'tiny', secondary: true, type: 'info', disabled: s.state !== 'IN', loading: acting.value === s.studentId + 'OUT', onClick: () => manual(s, 'OUT') }, { default: () => '하원' }),
            ]),
        },
      ]
    : []),
])

const METHOD: Record<string, string> = { KEYPAD: '출결 등록 앱', MANUAL: '직접 처리', QR: 'QR' }
</script>

<template>
  <div class="page">
    <PageHeader title="등하원 현황" description="출결 등록 앱에서 학생이 번호를 눌러 등원·하원한 기록입니다. 오늘 수업이 있는 학생은 수업 출결(출석·지각·조퇴)에도 자동으로 반영됩니다.">
      <NDatePicker v-model:value="day" type="date" :is-date-disabled="(t: number) => t > Date.now()" />
      <NButton secondary :loading="loading" @click="load"><template #icon><RefreshCw :size="16" /></template>새로 고침</NButton>
      <NButton type="primary" @click="router.push('/checkin')"><template #icon><MonitorSmartphone :size="16" /></template>출결 등록 앱 열기</NButton>
    </PageHeader>

    <div v-if="board" class="grid grid-4 kpis">
      <StatCard label="재원생" :value="board.enrolled" unit="명" :icon="Users" accent="#7c74ff" />
      <StatCard label="등원" :value="board.arrived" unit="명" :icon="UserRoundCheck" accent="#22d3ee" :hint="board.enrolled ? `재원생의 ${Math.round((board.arrived / board.enrolled) * 100)}%` : ''" />
      <StatCard label="학원에 있음" :value="board.present" unit="명" :icon="DoorOpen" accent="#3ccf8e" />
      <StatCard label="하원" :value="board.left" unit="명" :icon="UserRoundX" accent="#fab219" />
    </div>

    <div class="layout">
      <section class="card rise">
        <div class="toolbar">
          <NRadioGroup v-model:value="filter" size="small">
            <NRadioButton value="ALL">전체</NRadioButton>
            <NRadioButton value="IN">학원에 있음</NRadioButton>
            <NRadioButton value="OUT">하원</NRadioButton>
            <NRadioButton value="NOT_ARRIVED">미등원</NRadioButton>
          </NRadioGroup>
          <NInput v-model:value="keyword" size="small" placeholder="이름·학생 번호" clearable class="search"><template #prefix><Search :size="14" /></template></NInput>
          <span class="muted small">{{ rows.length }}명</span>
        </div>
        <NDataTable :columns="columns" :data="rows" :loading="loading && !board" :pagination="{ pageSize: 15 }" :scroll-x="760" size="small" :row-key="(r: BoardStudent) => r.studentId" />
      </section>

      <section class="card rise timeline">
        <div class="between">
          <h3 class="card-title">기록</h3>
          <NTooltip>
            <template #trigger>
              <NButton text size="small" @click="router.push({ path: '/settings/notifications', query: { tab: 'checkin' } })"><template #icon><Settings2 :size="14" /></template>{{ CHANNEL[board?.notifyChannel ?? 'NONE'] }}</NButton>
            </template>
            학원 설정 &gt; 등하원 알림에서 발송 방법과 문구를 바꿉니다
          </NTooltip>
        </div>
        <p v-if="board && !board.events.length" class="muted empty">아직 기록이 없습니다. 출결 등록 앱에서 학생 번호를 누르면 여기에 바로 나타납니다.</p>
        <ul>
          <li v-for="e in board?.events ?? []" :key="e.id">
            <span class="ico" :class="e.direction"><component :is="e.direction === 'IN' ? LogIn : LogOut" :size="15" /></span>
            <div class="what">
              <div>
                <strong>{{ e.name }}</strong> <span class="muted small">{{ e.grade ?? '' }} · {{ e.studentNo }}</span>
              </div>
              <div class="muted small">
                {{ e.direction === 'IN' ? '등원' : '하원' }} · {{ METHOD[e.method] ?? e.method }}<template v-if="e.checkedBy"> · {{ e.checkedBy }}</template>
              </div>
              <div class="note">
                <StatusBadge :tone="NOTIFY_LABEL[notifyStateOf(e)].tone" :label="NOTIFY_LABEL[notifyStateOf(e)].label" />
                <span v-if="e.resent" class="muted small">재발송</span>
                <span v-if="e.notifyMessage || e.messageError" class="muted small">{{ e.notifyMessage ?? e.messageError }}</span>
                <NButton v-if="e.resendable && canResend" size="tiny" type="warning" secondary :loading="resending === e.id" @click="resendNotify(e)">다시 보내기</NButton>
              </div>
            </div>
            <time class="num">{{ hm(e.checkedAt) }}</time>
            <NPopconfirm v-if="canWrite" @positive-click="remove(e)">
              <template #trigger>
                <NButton quaternary circle size="tiny" aria-label="기록 삭제"><Trash2 :size="14" /></NButton>
              </template>
              잘못 누른 기록을 삭제할까요? 이미 보낸 알림은 취소되지 않습니다.
            </NPopconfirm>
          </li>
        </ul>
      </section>
    </div>
  </div>
</template>

<style scoped>
.kpis {
  margin-bottom: 18px;
}
.layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 360px;
  gap: 18px;
  align-items: start;
}
.toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.search {
  max-width: 200px;
}
.small {
  font-size: 12px;
}
.num {
  font-variant-numeric: tabular-nums;
}
:deep(.link) {
  cursor: pointer;
  font-weight: 700;
}
:deep(.row-actions) {
  display: flex;
  gap: 6px;
}
.timeline ul {
  list-style: none;
  margin: 8px 0 0;
  padding: 0;
  max-height: calc(100vh - 330px);
  overflow-y: auto;
}
.timeline li {
  display: grid;
  grid-template-columns: 30px 1fr auto auto;
  gap: 10px;
  align-items: start;
  padding: 10px 0;
  border-bottom: 1px solid var(--border);
}
.ico {
  width: 28px;
  height: 28px;
  border-radius: 50%;
  display: grid;
  place-items: center;
  color: #fff;
}
.ico.IN {
  background: #0c8a5a;
}
.ico.OUT {
  background: #2f6fd6;
}
.what {
  display: grid;
  gap: 3px;
  min-width: 0;
}
.note {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}
time {
  color: var(--text-2);
  font-size: 13px;
}
.empty {
  margin: 30px 0;
  text-align: center;
  font-size: 13px;
}
@media (max-width: 1100px) {
  .layout {
    grid-template-columns: 1fr;
  }
}
</style>

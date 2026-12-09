<script setup lang="ts">
/** embedded: 교육비 청구 화면의 탭 안에 넣을 때 */
defineProps<{ embedded?: boolean }>()
import { computed, h, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { NButton, NCheckbox, NDataTable, NDatePicker, NInput, NSelect, useDialog, useMessage, type DataTableColumns } from 'naive-ui'
import { Receipt, Search } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { currentMonth, nextMonth, previewMonthlyBatch, runMonthlyBatch, type BatchPreviewRow } from '@/api/billing'
import { dayjs, won } from '@/utils/format'

/**
 * 개별 청구: 청구월의 재원생 목록에서 학생을 골라 수강료 청구서를 발행한다.
 * 월 일괄 청구와 같은 계산·중복 방지(같은 달 이미 청구된 학생은 건너뜀)를 쓴다.
 */
const router = useRouter()
const message = useMessage()
const dialog = useDialog()
const month = ref(currentMonth())
const due = ref(defaultDue(currentMonth()))
const sendNow = ref(true)
const q = ref('')
const rows = ref<BatchPreviewRow[]>([])
const loading = ref(false)
const issuing = ref(false)
const checked = ref<string[]>([])

/** 이번 달은 아직 10일 전이면 10일, 지났으면 오늘부터 7일 뒤 */
function defaultDue(m: string) {
  const tenth = dayjs(`${m}-10`)
  return (tenth.isBefore(dayjs(), 'day') ? dayjs().add(7, 'day') : tenth).valueOf()
}

const monthOptions = [currentMonth(), nextMonth()].map((m) => ({ label: dayjs(`${m}-01`).format('YYYY년 M월'), value: m }))

async function load() {
  loading.value = true
  try {
    rows.value = await previewMonthlyBatch(month.value)
    checked.value = []
  } catch (e) {
    message.error(e instanceof Error ? e.message : '재원생 목록을 불러오지 못했습니다.')
  } finally {
    loading.value = false
  }
}
onMounted(load)

function changeMonth(m: string) {
  month.value = m
  due.value = defaultDue(m)
  void load()
}

const shown = computed(() => {
  const k = q.value.trim()
  return k ? rows.value.filter((r) => r.name.includes(k)) : rows.value
})
const counts = computed(() => ({
  all: rows.value.length,
  todo: rows.value.filter((r) => r.result === 'CREATE').length,
  done: rows.value.filter((r) => r.result === 'ALREADY_ISSUED').length,
  none: rows.value.filter((r) => r.result === 'NO_TUITION').length,
}))
const checkedTotal = computed(() => rows.value.filter((r) => checked.value.includes(r.studentId)).reduce((s, r) => s + r.total, 0))

const RESULT = {
  CREATE: { tone: 'info', label: '미청구' },
  ALREADY_ISSUED: { tone: 'good', label: '청구됨' },
  NO_TUITION: { tone: 'warning', label: '수강료 없음' },
} as const

const columns: DataTableColumns<BatchPreviewRow> = [
  { type: 'selection', disabled: (r) => r.result !== 'CREATE' },
  { title: '학생', key: 'name', render: (r) => h('a', { class: 'link', onClick: () => router.push(`/students/${r.studentId}`) }, `${r.name} (${r.grade})`) },
  { title: '청구 항목', key: 'items', ellipsis: { tooltip: true }, render: (r) => r.items || h('span', { class: 'muted' }, '-') },
  { title: '수강료', key: 'gross', align: 'right', render: (r) => h('span', { class: 'num' }, won(r.gross)) },
  { title: '할인', key: 'discount', align: 'right', render: (r) => h('span', { class: 'num' }, r.discount ? `-${won(r.discount)}` : '-') },
  { title: '청구액', key: 'total', align: 'right', sorter: (a, b) => a.total - b.total, render: (r) => h('b', { class: 'num' }, won(r.total)) },
  { title: '상태', key: 'result', width: 110, render: (r) => h(StatusBadge, { tone: RESULT[r.result].tone, label: RESULT[r.result].label }) },
  {
    title: '',
    key: 'actions',
    width: 96,
    render: (r) =>
      r.result === 'CREATE'
        ? h(NButton, { size: 'tiny', type: 'primary', secondary: true, disabled: issuing.value, onClick: () => confirmIssue([r.studentId]) }, () => '청구')
        : r.result === 'NO_TUITION'
          ? h(NButton, { size: 'tiny', quaternary: true, onClick: () => router.push(`/students/${r.studentId}`) }, () => '수강료 등록')
          : null,
  },
]

function confirmIssue(ids: string[]) {
  const targets = rows.value.filter((r) => ids.includes(r.studentId))
  const total = targets.reduce((s, r) => s + r.total, 0)
  const who = targets.length === 1 ? `${targets[0].name} 학생` : `${targets.length}명`
  dialog.info({
    title: '청구서 발행',
    content: `${who}에게 ${dayjs(`${month.value}-01`).format('M월')} 수강료 ${won(total)}을 청구합니다. 납부기한 ${dayjs(due.value).format('M월 D일')}${sendNow.value ? ', 발행 즉시 결제 안내 발송' : ''}.`,
    positiveText: '발행',
    negativeText: '취소',
    onPositiveClick: () => issue(ids),
  })
}

async function issue(ids: string[]) {
  issuing.value = true
  try {
    const r = await runMonthlyBatch(month.value, dayjs(due.value).format('YYYY-MM-DD'), sendNow.value, ids)
    r.created === ids.length ? message.success(`청구서 ${r.created}건을 발행했습니다.`) : message.warning(`${ids.length}건 중 ${r.created}건을 발행했습니다. 이미 청구됐거나 수강료가 없는 학생은 건너뜁니다.`)
    await load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '청구서를 발행하지 못했습니다.')
  } finally {
    issuing.value = false
  }
}
</script>

<template>
  <div :class="{ page: !embedded }">
    <PageHeader v-if="!embedded" title="개별 청구" description="청구월의 재원생 목록에서 학생을 골라 수강료 청구서를 발행합니다.">
      <NButton secondary @click="router.push('/billing/invoices')"><template #icon><Receipt :size="16" /></template>청구서 목록</NButton>
    </PageHeader>

    <section class="card rise">
      <div class="filters">
        <NSelect :value="month" :options="monthOptions" style="width: 150px" @update:value="changeMonth" />
        <NInput v-model:value="q" placeholder="학생 이름" clearable style="max-width: 200px">
          <template #prefix><Search :size="16" /></template>
        </NInput>
        <span class="muted small">재원생 {{ counts.all }}명 · 미청구 {{ counts.todo }} · 청구됨 {{ counts.done }} · 수강료 없음 {{ counts.none }}</span>
      </div>
      <div class="filters">
        <label class="muted small">납부기한</label>
        <NDatePicker v-model:value="due" type="date" style="width: 160px" />
        <NCheckbox v-model:checked="sendNow">발행 즉시 보호자에게 결제 안내 발송 (메시지 포인트 차감)</NCheckbox>
        <div class="spacer" />
        <NButton type="primary" :disabled="!checked.length" :loading="issuing" @click="confirmIssue(checked)">
          <template #icon><Receipt :size="16" /></template>선택 청구 {{ checked.length ? `(${checked.length}명 · ${won(checkedTotal)})` : '' }}
        </NButton>
      </div>
      <NDataTable
        v-model:checked-row-keys="checked"
        :columns="columns"
        :data="shown"
        :loading="loading"
        :row-key="(r: BatchPreviewRow) => r.studentId"
        :pagination="{ pageSize: 15 }"
        :scroll-x="900"
      />
    </section>
  </div>
</template>

<style scoped>
.filters {
  display: flex;
  gap: 10px;
  align-items: center;
  margin-bottom: 14px;
  flex-wrap: wrap;
}
.spacer {
  flex: 1;
}
:deep(.link) {
  cursor: pointer;
  font-weight: 600;
}
:deep(.link:hover) {
  color: var(--brand);
}
.small {
  font-size: 12px;
}
</style>

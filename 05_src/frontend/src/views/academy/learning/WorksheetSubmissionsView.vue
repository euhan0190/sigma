<script setup lang="ts">
import { computed, h, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { NButton, NDataTable, NDrawer, NDrawerContent, NInput, NRadioButton, NRadioGroup, NSelect, NTab, NTabs, NTag, useMessage, type DataTableColumns, type DataTableRowKey } from 'naive-ui'
import { CheckCheck, Search } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { SUBMISSION_KIND, SUBMISSION_STATUS, listLearningSubmissions, type LearningSubmission } from '@/api/learningHub'
import { saveSubmissions, type SubmissionStatus } from '@/api/learningReal'
import { date } from '@/utils/format'
import AssignmentGradeDrawer from './AssignmentGradeDrawer.vue'

/**
 * 제출·채점: 일반 과제와 AI 학습지 제출을 한 목록에서 확인한다.
 *  - 과제: 제출 확인 후 '완료'·'미완료'와 한마디를 남긴다
 *  - AI 학습지: 객관식·단답형은 자동 채점, 서술형·사진 제출은 채점 서랍에서 채점
 */
const router = useRouter()
const message = useMessage()
type Status = LearningSubmission['status']
const status = ref<Status | 'ALL'>('SUBMITTED')
const kind = ref<LearningSubmission['kind'] | 'ALL'>('ALL')
const title = ref<string | null>(null)
const q = ref('')
const all = ref<LearningSubmission[]>([])
const loading = ref(false)

async function load() {
  loading.value = true
  try {
    all.value = await listLearningSubmissions()
  } finally {
    loading.value = false
  }
}
onMounted(load)

const byKind = computed(() => all.value.filter((r) => kind.value === 'ALL' || r.kind === kind.value))
const counts = computed(() => {
  const c: Record<Status, number> = { SENT: 0, SUBMITTED: 0, GRADED: 0 }
  for (const r of byKind.value) c[r.status]++
  return c
})
const titleOptions = computed(() => [...new Set(byKind.value.map((r) => r.title))].sort().map((t) => ({ label: t, value: t })))
const shown = computed(() => {
  const k = q.value.trim()
  return byKind.value.filter(
    (r) => (status.value === 'ALL' || r.status === status.value) && (!title.value || r.title === title.value) && (!k || `${r.studentName} ${r.title} ${r.className ?? ''}`.includes(k)),
  )
})
const today = new Date().toISOString().slice(0, 10)
const overdue = (r: LearningSubmission) => r.status === 'SENT' && !!r.dueOn && r.dueOn < today
const rowKey = (r: LearningSubmission) => `${r.kind}:${r.id}:${r.studentId}`

const HOMEWORK_RESULT: Record<string, string> = { COMPLETED: '완료', INCOMPLETE: '미완료' }
function result(r: LearningSubmission) {
  if (r.kind === 'WORKSHEET') return r.score == null ? '-' : `${r.score}/${r.maxScore}점`
  return HOMEWORK_RESULT[r.rawStatus] ?? '-'
}

const columns: DataTableColumns<LearningSubmission> = [
  { type: 'selection', disabled: (r) => r.kind !== 'HOMEWORK' || r.status === 'GRADED' },
  { title: '종류', key: 'kind', width: 90, render: (r) => h(NTag, { size: 'small', bordered: false, type: r.kind === 'WORKSHEET' ? 'info' : 'default' }, () => SUBMISSION_KIND[r.kind]) },
  { title: '학생', key: 'studentName', width: 120, render: (r) => `${r.studentName}${r.grade ? ` (${r.grade})` : ''}` },
  { title: '과제·학습지', key: 'title', minWidth: 200, render: (r) => h('div', null, [h('div', null, r.title), r.className ? h('div', { class: 'muted small' }, r.className) : null]) },
  {
    title: '상태',
    key: 'status',
    width: 110,
    render: (r) => h(StatusBadge, { tone: overdue(r) ? 'warning' : SUBMISSION_STATUS[r.status].tone, label: overdue(r) ? '기한 지남' : r.kind === 'WORKSHEET' && r.status !== 'SENT' ? (r.status === 'SUBMITTED' ? '채점 대기' : '채점 완료') : SUBMISSION_STATUS[r.status].label }),
  },
  { title: '제출', key: 'submittedAt', width: 110, render: (r) => (r.submittedAt ? date(r.submittedAt, 'M/D HH:mm') : r.dueOn ? `기한 ${date(r.dueOn, 'M/D')}` : '-') },
  { title: '결과', key: 'result', width: 90, render: result },
  {
    title: '',
    key: 'go',
    width: 96,
    render: (r) =>
      h(
        NButton,
        { size: 'tiny', secondary: true, type: r.status === 'SUBMITTED' ? 'primary' : 'default', onClick: (e: MouseEvent) => (e.stopPropagation(), open(r)) },
        () => (r.status === 'SUBMITTED' ? (r.kind === 'WORKSHEET' ? '채점하기' : '확인하기') : '보기'),
      ),
  },
]

// AI 학습지 채점 서랍
const grading = ref<string | null>(null)
// 과제 확인 서랍
const homework = ref<LearningSubmission | null>(null)
const hwStatus = ref<SubmissionStatus>('COMPLETED')
const hwFeedback = ref('')
const saving = ref(false)
function open(r: LearningSubmission) {
  if (r.kind === 'WORKSHEET') {
    grading.value = r.id
    return
  }
  homework.value = r
  hwStatus.value = (['COMPLETED', 'INCOMPLETE'].includes(r.rawStatus) ? r.rawStatus : r.status === 'SENT' ? 'NOT_SUBMITTED' : 'COMPLETED') as SubmissionStatus
  hwFeedback.value = r.feedback ?? ''
}
/** 행을 누르면 연다 (체크 칸을 누른 것은 선택만) */
function openRow(e: MouseEvent, r: LearningSubmission) {
  if ((e.target as HTMLElement).closest('.n-data-table-td--selection')) return
  open(r)
}
async function saveHomework() {
  const r = homework.value
  if (!r) return
  saving.value = true
  try {
    await saveSubmissions(r.id, [{ studentId: r.studentId, status: hwStatus.value, feedback: hwFeedback.value.trim() || null }])
    message.success(`${r.studentName} 학생 과제를 저장했습니다.`)
    homework.value = null
    await load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    saving.value = false
  }
}

// 고른 과제를 한꺼번에 완료 처리
const checked = ref<DataTableRowKey[]>([])
async function completeChecked() {
  const rows = shown.value.filter((r) => checked.value.includes(rowKey(r)) && r.kind === 'HOMEWORK')
  if (!rows.length) return
  const byAssignment = new Map<string, LearningSubmission[]>()
  for (const r of rows) byAssignment.set(r.id, [...(byAssignment.get(r.id) ?? []), r])
  try {
    for (const [id, list] of byAssignment) await saveSubmissions(id, list.map((r) => ({ studentId: r.studentId, status: 'COMPLETED' as const, feedback: r.feedback })))
    message.success(`과제 ${rows.length}건을 완료로 처리했습니다.`)
    checked.value = []
    await load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  }
}
</script>

<template>
  <div class="page">
    <PageHeader title="제출·채점" description="과제와 AI 학습지 제출을 한 곳에서 확인합니다. 학습지의 객관식·단답형은 자동 채점되고, 서술형·사진 제출과 과제는 여기서 확인합니다.">
      <NButton secondary @click="router.push('/learning/assignments')">과제·학습지로</NButton>
    </PageHeader>
    <section class="card rise">
      <NTabs v-model:value="status" type="segment" class="status-tabs">
        <NTab name="SUBMITTED">확인 대기 {{ counts.SUBMITTED }}</NTab>
        <NTab name="SENT">미제출 {{ counts.SENT }}</NTab>
        <NTab name="GRADED">완료 {{ counts.GRADED }}</NTab>
        <NTab name="ALL">전체</NTab>
      </NTabs>
      <div class="filters">
        <NRadioGroup v-model:value="kind" size="small">
          <NRadioButton value="ALL">전체</NRadioButton>
          <NRadioButton value="HOMEWORK">과제</NRadioButton>
          <NRadioButton value="WORKSHEET">AI 학습지</NRadioButton>
        </NRadioGroup>
        <NSelect v-model:value="title" clearable filterable placeholder="과제·학습지 전체" :options="titleOptions" />
        <NInput v-model:value="q" clearable placeholder="학생·제목·반 검색">
          <template #prefix><Search :size="14" /></template>
        </NInput>
        <NButton v-if="checked.length" type="primary" secondary @click="completeChecked"><template #icon><CheckCheck :size="15" /></template>고른 과제 {{ checked.length }}건 완료</NButton>
      </div>
      <NDataTable
        v-model:checked-row-keys="checked"
        size="small"
        :bordered="false"
        :loading="loading"
        :columns="columns"
        :data="shown"
        :row-key="rowKey"
        :pagination="{ pageSize: 20 }"
        :scroll-x="860"
        :row-props="(r: LearningSubmission) => ({ style: 'cursor: pointer', onClick: (e: MouseEvent) => openRow(e, r) })"
      />
    </section>
    <AssignmentGradeDrawer :assignment-id="grading" @close="grading = null" @graded="load" />

    <NDrawer :show="!!homework" :width="420" @update:show="(v: boolean) => !v && (homework = null)">
      <NDrawerContent v-if="homework" :title="`과제 확인 · ${homework.studentName}`" closable>
        <div class="hw">
          <div>
            <strong>{{ homework.title }}</strong>
            <div class="muted small">{{ homework.className }}<template v-if="homework.dueOn"> · 기한 {{ date(homework.dueOn, 'M/D') }}</template><template v-if="homework.submittedAt"> · 제출 {{ date(homework.submittedAt, 'M/D HH:mm') }}</template></div>
          </div>
          <NRadioGroup v-model:value="hwStatus">
            <NRadioButton value="COMPLETED">완료</NRadioButton>
            <NRadioButton value="INCOMPLETE">미완료</NRadioButton>
            <NRadioButton value="SUBMITTED">제출만</NRadioButton>
            <NRadioButton value="NOT_SUBMITTED">미제출</NRadioButton>
          </NRadioGroup>
          <NInput v-model:value="hwFeedback" type="textarea" :rows="3" maxlength="500" show-count placeholder="메모 (선택) — 학원 안에서만 보입니다" />
        </div>
        <template #footer>
          <NButton @click="homework = null">취소</NButton>
          <NButton type="primary" :loading="saving" style="margin-left: 8px" @click="saveHomework">저장</NButton>
        </template>
      </NDrawerContent>
    </NDrawer>
  </div>
</template>

<style scoped>
.status-tabs {
  max-width: 560px;
  margin-bottom: 12px;
}
.filters {
  display: grid;
  grid-template-columns: auto minmax(0, 280px) minmax(0, 240px) auto;
  gap: 8px;
  align-items: center;
  margin-bottom: 12px;
}
.small,
:deep(.small) {
  font-size: 12px;
}
.hw {
  display: grid;
  gap: 14px;
}
@media (max-width: 860px) {
  .filters {
    grid-template-columns: 1fr;
  }
}
</style>

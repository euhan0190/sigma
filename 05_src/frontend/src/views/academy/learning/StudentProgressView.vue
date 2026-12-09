<script setup lang="ts">
import { computed, h, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { NButton, NCheckbox, NDataTable, NDatePicker, NDrawer, NDrawerContent, NEmpty, NInput, NProgress, NSelect, NTag, useMessage, type DataTableColumns } from 'naive-ui'
import { FileText, Search } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import LearningTabs from './LearningTabs.vue'
import { listSubjectsAndRooms } from '@/api/academy'
import {
  LESSON_KIND,
  getPlan,
  listPlans,
  markLessons,
  planLabel,
  progressOverview,
  studentProgress,
  type OverviewRow,
  type Plan,
  type PlanSummary,
  type StudentProgress,
} from '@/api/progress'
import { dayjs } from '@/utils/format'

/**
 * 학생별 학습 현황 > 진도 체크: 학생마다 진도표 항목을 끝낸 날짜를 기록하고 단원평가 점수를 함께 본다.
 * 단원평가 점수 입력은 평가·성적 > 단원평가 성적표 한 곳에서 한다.
 */
const message = useMessage()
const router = useRouter()
const subjectId = ref('')
const rows = ref<OverviewRow[]>([])
const plans = ref<PlanSummary[]>([])
const q = ref('')
const gradeFilter = ref<string | null>(null)

async function load() {
  if (!subjectId.value) return
  ;[rows.value, plans.value] = await Promise.all([progressOverview(subjectId.value), listPlans(subjectId.value)])
}
onMounted(async () => {
  const subjects = (await listSubjectsAndRooms()).subjects
  subjectId.value = subjects.find((s) => s.name === '수학')?.id ?? subjects[0]?.id ?? ''
})
watch(subjectId, load)

const gradeOptions = computed(() => [...new Set(rows.value.map((r) => r.grade).filter(Boolean))].map((g) => ({ label: g!, value: g! })))
const shown = computed(() => rows.value.filter((r) => (!q.value || r.name.includes(q.value)) && (!gradeFilter.value || r.grade === gradeFilter.value)))
const pct = (r: { done: number; total: number }) => (r.total ? Math.round((r.done / r.total) * 100) : 0)

const columns: DataTableColumns<OverviewRow> = [
  { title: '학생', key: 'name', width: 110, sorter: (a, b) => a.name.localeCompare(b.name), render: (r) => h('strong', null, r.name) },
  { title: '학년', key: 'grade', width: 70 },
  {
    title: '진도표',
    key: 'plan',
    width: 130,
    render: (r) => (r.planGrade ? h('span', null, planLabel({ grade: r.planGrade, semester: r.planSemester, courseName: r.courseName })) : h('span', { class: 'muted' }, '기록 없음')),
  },
  {
    title: '진척도',
    key: 'pct',
    width: 170,
    sorter: (a, b) => pct(a) - pct(b),
    render: (r) =>
      r.total
        ? h('div', { class: 'progress' }, [h(NProgress, { type: 'line', percentage: pct(r), showIndicator: false, height: 8, style: 'flex:1' }), h('span', { class: 'muted small' }, `${r.done}/${r.total}`)])
        : h('span', { class: 'muted' }, '-'),
  },
  {
    title: '마지막 진도',
    key: 'last',
    minWidth: 220,
    render: (r) =>
      r.lastContent
        ? h('div', null, [h('div', null, r.lastContent), h('div', { class: 'muted small' }, `${r.lastUnit} · ${dayjs(r.lastDoneOn).format('M/D')}`)])
        : h('span', { class: 'muted' }, '-'),
  },
  { title: '단원평가 평균', key: 'averageScore', width: 110, align: 'right', sorter: (a, b) => (a.averageScore ?? -1) - (b.averageScore ?? -1), render: (r) => (r.averageScore != null ? `${r.averageScore}점` : '-') },
  { title: '재시', key: 'retests', width: 64, align: 'center', render: (r) => (r.retests ? h(NTag, { size: 'small', type: 'warning', bordered: false }, () => r.retests) : '') },
]

// ------------------------------------------------------------ 학생 상세
const student = ref<OverviewRow | null>(null)
const detail = ref<StudentProgress | null>(null)
const planKey = ref<string | null>(null)
const plan = ref<Plan | null>(null)
const doneOn = ref(Date.now())
const busy = ref(false)
const planOptions = computed(() => plans.value.map((p) => ({ label: `${planLabel(p)} (${p.grade}${p.semester ? `·${p.semester}학기` : ''})`, value: `${p.grade}|${p.semester ?? ''}` })))
/** 완료한 항목만 (진행중 항목은 따로 표시) */
const doneMap = computed(() => new Map(detail.value?.done.filter((d) => d.status !== 'IN_PROGRESS').map((d) => [d.lessonId, d]) ?? []))
const inProgress = computed(() => new Set(detail.value?.done.filter((d) => d.status === 'IN_PROGRESS').map((d) => d.lessonId) ?? []))
/** 단원평가 (읽기 전용) */
const scoreMap = computed(() => new Map(detail.value?.scores.map((s) => [s.unitId, s]) ?? []))
const planGrade = computed(() => planKey.value?.split('|')[0] ?? student.value?.grade ?? '')

async function open(r: OverviewRow) {
  student.value = r
  detail.value = await studentProgress(r.studentId, subjectId.value)
  const fallback = plans.value.find((p) => p.grade === r.grade) ?? plans.value[0]
  planKey.value = r.planGrade ? `${r.planGrade}|${r.planSemester ?? ''}` : fallback ? `${fallback.grade}|${fallback.semester ?? ''}` : null
  await loadPlan()
}
async function loadPlan() {
  if (!planKey.value) return (plan.value = null)
  const [grade, sem] = planKey.value.split('|')
  plan.value = await getPlan(subjectId.value, grade, sem ? Number(sem) : null)
}
watch(planKey, (_v, old) => old !== undefined && student.value && loadPlan())
async function refresh() {
  if (!student.value) return
  detail.value = await studentProgress(student.value.studentId, subjectId.value)
}

async function toggle(lessonIds: string[], done: boolean) {
  if (!student.value || !lessonIds.length) return
  busy.value = true
  try {
    await markLessons(student.value.studentId, { lessonIds, done, doneOn: dayjs(doneOn.value).format('YYYY-MM-DD') })
    await refresh()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    busy.value = false
  }
}
/** 이 항목까지 모두 끝냄 (앞쪽 빈 항목 함께) */
function doneUntil(unitIndex: number, lessonIndex: number) {
  const ids: string[] = []
  plan.value!.units.forEach((u, ui) =>
    u.lessons.forEach((l, li) => {
      if ((ui < unitIndex || (ui === unitIndex && li <= lessonIndex)) && !doneMap.value.has(l.id)) ids.push(l.id)
    }),
  )
  toggle(ids, true)
}
const planDone = computed(() => plan.value?.units.reduce((n, u) => n + u.lessons.filter((l) => doneMap.value.has(l.id)).length, 0) ?? 0)
const planTotal = computed(() => plan.value?.units.reduce((n, u) => n + u.lessons.length, 0) ?? 0)
function closeDrawer() {
  student.value = null
  load()
}
</script>

<template>
  <div class="page">
    <PageHeader title="학생별 학습 현황" description="학생마다 진도표의 어디까지 나갔는지와 단원평가 결과를 한눈에 봅니다. 행을 누르면 진도를 체크하고, 학습 리포트 탭에서 보호자에게 보낼 리포트를 만듭니다." />
    <LearningTabs group="students" />
    <section class="card rise">
      <div class="filters">
        <NInput v-model:value="q" placeholder="학생 이름" clearable style="max-width: 220px"><template #prefix><Search :size="16" /></template></NInput>
        <NSelect v-model:value="gradeFilter" :options="gradeOptions" placeholder="학년" clearable style="width: 120px" />
        <span class="muted count">재원생 {{ shown.length }}명</span>
      </div>
      <NEmpty v-if="!plans.length" description="진도표가 없습니다. 먼저 학년별 진도표를 등록하세요.">
        <template #extra><NButton type="primary" size="small" @click="router.push('/learning/progress-plans')">진도표 설정으로 가기</NButton></template>
      </NEmpty>
      <NDataTable v-else :columns="columns" :data="shown" :row-props="(r: OverviewRow) => ({ style: 'cursor:pointer', onClick: () => open(r) })" :pagination="{ pageSize: 20 }" :scroll-x="900" />
    </section>

    <NDrawer :show="!!student" :width="'min(760px, 100vw)'" @update:show="(v: boolean) => !v && closeDrawer()">
      <NDrawerContent v-if="student" :title="`${student.name} · ${student.grade ?? ''} 진도`" closable>
        <div class="bar">
          <NSelect v-model:value="planKey" :options="planOptions" style="min-width: 240px; flex: 1" />
          <NDatePicker v-model:value="doneOn" type="date" style="width: 150px" :is-date-disabled="(t: number) => t > Date.now()" />
          <NButton secondary @click="router.push({ path: '/learning/report', query: { studentId: student.studentId } })"><template #icon><FileText :size="15" /></template>학습 리포트</NButton>
        </div>
        <p class="muted small">체크하면 위 날짜로 기록합니다. 항목 오른쪽 '여기까지'는 앞쪽의 빈 항목을 함께 체크합니다.</p>
        <div v-if="plan" class="summary">
          <NProgress type="line" :percentage="planTotal ? Math.round((planDone / planTotal) * 100) : 0" :height="10" :show-indicator="false" style="flex: 1" />
          <span class="muted small nowrap">{{ planDone }} / {{ planTotal }} ({{ planTotal ? Math.round((planDone / planTotal) * 100) : 0 }}%)</span>
        </div>
        <div v-for="(u, ui) in plan?.units ?? []" :key="u.id" class="unit">
          <div class="unit-head">
            <strong>{{ u.title }}</strong>
            <span class="muted small">{{ u.lessons.filter((l) => doneMap.has(l.id)).length }}/{{ u.lessons.length }}</span>
          </div>
          <ul class="lessons">
            <li v-for="(l, li) in u.lessons" :key="l.id" :class="{ done: doneMap.has(l.id) }">
              <NCheckbox :checked="doneMap.has(l.id)" :disabled="busy" @update:checked="(v: boolean) => toggle([l.id], v)" />
              <div class="grow">
                <span v-if="l.section && (li === 0 || u.lessons[li - 1].section !== l.section)" class="section">{{ l.section }}</span>
                <span>{{ l.content }}</span>
                <NTag v-if="inProgress.has(l.id)" size="tiny" :bordered="false" type="warning" class="kind">진행중</NTag>
                <NTag v-if="l.kind !== 'CONCEPT'" size="tiny" :bordered="false" :type="l.kind === 'TEST' ? 'error' : l.kind === 'REVIEW' ? 'warning' : 'default'" class="kind">{{ LESSON_KIND[l.kind].label }}</NTag>
              </div>
              <span v-if="doneMap.has(l.id)" class="muted small date">{{ dayjs(doneMap.get(l.id)!.doneOn).format('M/D') }}</span>
              <NButton v-else text size="tiny" class="until" :disabled="busy" @click="doneUntil(ui, li)">여기까지</NButton>
            </li>
          </ul>
          <div class="score">
            <span class="small">단원평가</span>
            <b v-if="scoreMap.get(u.id)?.score != null">{{ scoreMap.get(u.id)!.score }}점</b>
            <span v-else class="muted small">기록 없음</span>
            <NTag v-if="scoreMap.get(u.id)?.retest" size="small" type="warning" :bordered="false">재시</NTag>
            <span v-if="scoreMap.get(u.id)?.note" class="muted small note">{{ scoreMap.get(u.id)!.note }}</span>
            <NButton text size="small" type="primary" class="to-sheet" @click="router.push({ path: '/learning/unit-scores', query: { grade: planGrade } })">성적표에서 입력 →</NButton>
          </div>
        </div>
        <NEmpty v-if="!plan?.units.length" description="진도표를 고르세요." />
      </NDrawerContent>
    </NDrawer>
  </div>
</template>

<style scoped>
.filters {
  display: flex;
  gap: 10px;
  margin-bottom: 14px;
  flex-wrap: wrap;
  align-items: center;
}
.count {
  margin-left: auto;
  font-size: 13px;
}
.small,
:deep(.small) {
  font-size: 12px;
}
:deep(.progress) {
  display: flex;
  align-items: center;
  gap: 8px;
}
.bar {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}
.summary {
  display: flex;
  align-items: center;
  gap: 10px;
  margin: 8px 0 14px;
}
.unit {
  border: 1px solid var(--border);
  border-radius: 10px;
  padding: 10px 12px;
  margin-bottom: 12px;
}
.unit-head {
  display: flex;
  justify-content: space-between;
  margin-bottom: 6px;
}
.lessons {
  list-style: none;
  margin: 0;
  padding: 0;
}
.lessons li {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 5px 0;
  border-bottom: 1px dashed var(--border);
  font-size: 14px;
}
.lessons li.done .grow > span:not(.section) {
  color: var(--text-2);
}
.grow {
  flex: 1;
  min-width: 0;
}
.section {
  display: block;
  font-size: 12px;
  font-weight: 700;
  color: var(--brand);
}
.kind {
  margin-left: 6px;
}
.date,
.nowrap {
  white-space: nowrap;
}
.until {
  font-size: 12px;
  color: var(--text-2);
}
.lessons li:hover .until {
  color: var(--brand);
}
.score {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-top: 10px;
}
.note {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.to-sheet {
  margin-left: auto;
}
</style>

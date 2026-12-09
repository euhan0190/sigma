<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import VueApexCharts from '@/components/apex'
import { NButton, NDataTable, NDatePicker, NEmpty, NInput, NInputNumber, NModal, NSelect, useMessage } from 'naive-ui'
import { PenLine, Plus, Trophy } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import LearningTabs from './LearningTabs.vue'
import ChartCard from '@/components/ChartCard.vue'
import { listClassGroups, listExams } from '@/api/academy'
import { isReal } from '@/api/client'
import { createExam, saveExamScores } from '@/api/learningReal'
import { curriculumUnitOptions } from '@/api/learningHub'
import { dayjs } from '@/utils/format'
import { useChartBase } from '@/composables/useChart'
import { date } from '@/utils/format'

/** 평가·성적 > 시험 (FR-AC-051). 평균·석차는 자동 계산. 단원평가는 같은 메뉴의 '단원평가 성적표' 탭 */
const exams = ref<Awaited<ReturnType<typeof listExams>>>([])
const selectedId = ref<string | null>(null)
const REAL = isReal('learning')
const message = useMessage()
async function load(select?: string) {
  exams.value = await listExams()
  selectedId.value = select ?? (exams.value.some((e) => e.id === selectedId.value) ? selectedId.value : (exams.value[0]?.id ?? null))
}
const classOptions = ref<{ label: string; value: string }[]>([])
const unitOptions = ref<Awaited<ReturnType<typeof curriculumUnitOptions>>>([])
onMounted(async () => {
  await load()
  if (REAL) {
    classOptions.value = (await listClassGroups()).filter((c) => c.status === 'ACTIVE').map((c) => ({ label: c.name, value: c.id }))
    unitOptions.value = await curriculumUnitOptions()
  }
})

// 시험 등록 (실제 연결)
const createOpen = ref(false)
const form = ref({ classGroupId: null as string | null, name: '', date: Date.now(), maxScore: 100, unitId: null as string | null })
async function create() {
  if (!form.value.classGroupId || !form.value.name) return message.warning('반과 시험 이름을 입력하세요.')
  try {
    const id = await createExam({ classGroupId: form.value.classGroupId, name: form.value.name, date: dayjs(form.value.date).format('YYYY-MM-DD'), maxScore: form.value.maxScore, unitId: form.value.unitId })
    createOpen.value = false
    form.value.name = ''
    form.value.unitId = null
    message.success('시험을 등록했습니다. 점수를 입력하세요.')
    await load(id)
    openScores()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '시험을 등록하지 못했습니다.')
  }
}

// 점수 입력 (빈 칸 = 미응시)
const scoreOpen = ref(false)
const draft = ref<{ studentId: string; name: string; score: number | null }[]>([])
function openScores() {
  draft.value = (exam.value?.rows ?? []).map((r) => ({ studentId: r.studentId, name: r.name, score: r.score })).sort((a, b) => a.name.localeCompare(b.name))
  scoreOpen.value = true
}
const savingScores = ref(false)
async function saveScores() {
  savingScores.value = true
  try {
    await saveExamScores(exam.value!.id, draft.value.map((d) => ({ studentId: d.studentId, score: d.score })))
    scoreOpen.value = false
    message.success('점수를 저장했습니다. 평균·석차를 다시 계산했습니다.')
    await load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    savingScores.value = false
  }
}
const exam = computed(() => exams.value.find((e) => e.id === selectedId.value) ?? null)

const { base, colors } = useChartBase()
// 점수 분포 (10점 구간)
const buckets = ['~40', '40대', '50대', '60대', '70대', '80대', '90~100']
const distribution = computed(() => {
  const counts = new Array(buckets.length).fill(0)
  for (const r of exam.value?.rows ?? []) {
    if (r.score === null) continue
    const idx = r.score < 40 ? 0 : r.score >= 90 ? 6 : Math.floor(r.score / 10) - 3
    counts[idx]++
  }
  return counts
})
const distOptions = computed(() =>
  base({
    chart: { type: 'bar', height: 260 },
    colors: [colors.value[0]!],
    plotOptions: { bar: { columnWidth: '60%', borderRadius: 4, borderRadiusApplication: 'end' } },
    xaxis: { categories: buckets },
    yaxis: { labels: { formatter: (v: number) => `${Math.round(v)}` } },
    tooltip: { y: { formatter: (v: number) => `${v}명` } },
  }),
)
</script>

<template>
  <div class="page">
    <PageHeader title="평가·성적" description="반 시험을 등록하고 점수를 입력하면 평균·분포·석차가 자동으로 계산됩니다. 진도표 단원별 점수는 '단원평가 성적표' 탭에 입력하세요.">
      <NButton v-if="REAL && exam" secondary @click="openScores"><template #icon><PenLine :size="16" /></template>점수 입력</NButton>
      <NButton v-if="REAL" type="primary" @click="createOpen = true"><template #icon><Plus :size="16" /></template>시험 등록</NButton>
    </PageHeader>
    <LearningTabs group="grades" />
    <div class="layout">
      <aside class="card rise list">
        <h3 class="card-title">최근 시험</h3>
        <button v-for="e in exams" :key="e.id" :class="{ active: e.id === selectedId }" @click="selectedId = e.id">
          <strong>{{ e.name }}</strong>
          <span class="muted small">{{ e.className }} · {{ date(e.date, 'M/D') }}<template v-if="e.unitTitle"> · {{ e.unitTitle }}</template></span>
          <span class="avg">평균 <b>{{ e.average.toFixed(1) }}</b>점 · 응시 {{ e.taken }}명</span>
        </button>
      </aside>
      <div v-if="exam" class="main">
        <div class="grid grid-3 kpis">
          <div class="card mini rise"><span class="muted">평균</span><b>{{ exam.average.toFixed(1) }}점</b></div>
          <div class="card mini rise"><span class="muted">최고 / 최저</span><b>{{ exam.max }} / {{ exam.min }}점</b></div>
          <div class="card mini rise"><span class="muted">응시</span><b>{{ exam.taken }}/{{ exam.rows.length }}명</b></div>
        </div>
        <ChartCard title="점수 분포" :subtitle="`${exam.className} · ${exam.name}`" :table="[['구간', '인원'], ...buckets.map((b, i) => [b, distribution[i]])]">
          <VueApexCharts type="bar" height="260" :options="distOptions" :series="[{ name: '인원', data: distribution }]" />
        </ChartCard>
        <section class="card rise">
          <h3 class="card-title">석차</h3>
          <NDataTable
            size="small"
            :bordered="false"
            :data="exam.rows"
            :columns="[
              { title: '석차', key: 'rank', width: 70, render: (r: any) => (r.rank ? (r.rank <= 3 ? `🏆 ${r.rank}` : r.rank) : '-') },
              { title: '이름', key: 'name' },
              { title: '점수', key: 'score', render: (r: any) => (r.score === null ? '미응시' : `${r.score}점`) },
            ]"
            :pagination="{ pageSize: 10 }"
          />
        </section>
      </div>
      <NEmpty v-else description="시험이 없습니다"><template #icon><Trophy /></template></NEmpty>
    </div>

    <NModal v-model:show="createOpen" preset="card" title="시험 등록" style="max-width: 440px">
      <div class="form">
        <NSelect v-model:value="form.classGroupId" :options="classOptions" placeholder="반 선택" />
        <NInput v-model:value="form.name" placeholder="시험 이름 (예: 11월 월말평가)" />
        <NDatePicker v-model:value="form.date" type="date" />
        <NSelect v-model:value="form.unitId" :options="unitOptions" filterable clearable placeholder="진도표 단원 (선택)" />
        <label class="max">만점 <NInputNumber v-model:value="form.maxScore" :min="1" :max="1000" style="width: 120px" /> 점</label>
        <p class="muted small">등록하면 그 반의 수강생 명단으로 점수 입력표가 만들어집니다.</p>
      </div>
      <template #footer>
        <div class="foot"><NButton @click="createOpen = false">취소</NButton><NButton type="primary" @click="create">등록</NButton></div>
      </template>
    </NModal>

    <NModal v-model:show="scoreOpen" preset="card" :title="exam ? `점수 입력 · ${exam.className} ${exam.name}` : '점수 입력'" style="max-width: 520px">
      <div class="scores">
        <div v-for="d in draft" :key="d.studentId" class="score-row">
          <span>{{ d.name }}</span>
          <NInputNumber v-model:value="d.score" :min="0" :max="exam?.maxScore ?? 100" placeholder="미응시" clearable size="small" style="width: 130px" />
        </div>
        <p v-if="!draft.length" class="muted">수강생이 없습니다.</p>
      </div>
      <template #footer>
        <div class="foot"><span class="muted small">빈 칸은 미응시로 저장됩니다 · 만점 {{ exam?.maxScore }}점</span><NButton @click="scoreOpen = false">취소</NButton><NButton type="primary" :loading="savingScores" @click="saveScores">저장</NButton></div>
      </template>
    </NModal>
  </div>
</template>

<style scoped>
.form {
  display: grid;
  gap: 12px;
}
.max {
  display: flex;
  align-items: center;
  gap: 8px;
}
.foot {
  display: flex;
  justify-content: flex-end;
  align-items: center;
  gap: 8px;
}
.foot .small {
  margin-right: auto;
}
.scores {
  max-height: 60vh;
  overflow-y: auto;
}
.score-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 8px 2px;
  border-bottom: 1px solid var(--border);
}
.layout {
  display: grid;
  grid-template-columns: 300px minmax(0, 1fr);
  gap: 18px;
  align-items: start;
}
.list {
  display: grid;
  gap: 8px;
}
.list button {
  text-align: left;
  display: grid;
  gap: 2px;
  padding: 12px;
  border-radius: 14px;
  border: 1px solid var(--border);
  background: var(--surface-2);
  color: inherit;
  font: inherit;
  cursor: pointer;
}
.list button.active {
  border-color: var(--brand);
  box-shadow: var(--glow);
}
.small {
  font-size: 12px;
}
.avg {
  font-size: 12px;
  color: var(--text-2);
}
.main {
  display: grid;
  gap: 18px;
}
.mini {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.mini b {
  font-size: 22px;
}
@media (max-width: 1000px) {
  .layout {
    grid-template-columns: 1fr;
  }
}
</style>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { useChartBase } from '@/composables/useChart'
import { NButton, NDatePicker, NEmpty, NInput, NRadioButton, NRadioGroup, NSpin, NTab, NTabs, useMessage } from 'naive-ui'
import { CheckCheck, Clock, Save } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { getLessonAttendance, lessonsOn, saveLessonAttendance, type AttendanceSheetRow, type LessonView } from '@/api/academy'
import type { AttendanceStatus } from '@/api/types'
import { ATTENDANCE } from '@/utils/labels'
import { isReal } from '@/api/client'
import StudyLogPanel from './StudyLogPanel.vue'
import { dayjs, percent } from '@/utils/format'

/** 출결 체크 (FR-AC-040). 3번 클릭 이내: 수업 선택 → 전체 출석 → 저장. '오늘 학습' 탭에서 학생별 학습 내용(진도표 항목·문제집·진행 상태)을 남긴다 */
/** studyOnly: 학습 관리 > 오늘 수업 기록 (같은 화면에서 '오늘 학습'만 보여 준다) */
const props = defineProps<{ studyOnly?: boolean }>()
const message = useMessage()
const tab = ref<'attendance' | 'study'>(props.studyOnly ? 'study' : 'attendance')
const STUDY = isReal('learning')
// 대시보드에서 수업을 누르면 ?date=YYYY-MM-DD&lesson=<id> 로 들어온다
const route = useRoute()
const queryDate = typeof route.query.date === 'string' && dayjs(route.query.date).isValid() ? dayjs(route.query.date).valueOf() : null
let queryLesson = typeof route.query.lesson === 'string' ? route.query.lesson : null
const day = ref(queryDate ?? Date.now())
const lessons = ref<LessonView[]>([])
const selected = ref<LessonView | null>(null)
const rows = ref<AttendanceSheetRow[]>([])
const loading = ref(false)
const saving = ref(false)
const dirty = ref(false)

/** 수업 종류 필터: 전체 / 본수업(반 수업 포함) / 클리닉 */
// 학습 관리 > 오늘 수업 기록은 본수업만 (클리닉은 진도를 기록하지 않는다)
const kindFilter = ref<'ALL' | 'LESSON' | 'CLINIC'>(props.studyOnly ? 'LESSON' : 'ALL')
const isClinic = (l: LessonView) => l.kind === 'CLINIC'
// 본수업 파랑 · 클리닉 빨강 (시간표·대시보드와 같은 색)
const { colors } = useChartBase()
const kindColors = computed(() => ({ '--kind-main': colors.value[0], '--kind-clinic': colors.value[7] }))
const shownLessons = computed(() =>
  kindFilter.value === 'ALL' ? lessons.value : lessons.value.filter((l) => (kindFilter.value === 'CLINIC' ? isClinic(l) : !isClinic(l))),
)
function pickDefault() {
  const list = shownLessons.value
  const wanted = queryLesson ? list.find((l) => l.id === queryLesson) : undefined
  queryLesson = null
  if (wanted) return select(wanted)
  const preferred = list.find((l) => l.state === 'ONGOING') ?? list.find((l) => l.state === 'DONE' && l.checked < l.enrolled) ?? list[0]
  if (preferred) select(preferred)
  else {
    selected.value = null
    rows.value = []
  }
}
async function loadLessons() {
  lessons.value = await lessonsOn(dayjs(day.value).format('YYYY-MM-DD'))
  pickDefault()
}
onMounted(loadLessons)
watch(day, loadLessons)
watch(kindFilter, () => {
  if (!selected.value || !shownLessons.value.some((l) => l.id === selected.value!.id)) pickDefault()
})

async function select(l: LessonView) {
  selected.value = l
  loading.value = true
  rows.value = await getLessonAttendance(l.id)
  loading.value = false
  dirty.value = false
}

const OPTIONS: AttendanceStatus[] = ['PRESENT', 'LATE', 'EARLY_LEAVE', 'ABSENT', 'EXCUSED']
function set(row: AttendanceSheetRow, status: AttendanceStatus) {
  row.status = status
  dirty.value = true
}
function allPresent() {
  for (const r of rows.value) if (!r.status) r.status = 'PRESENT'
  dirty.value = true
}
const summary = computed(() => {
  const counts = Object.fromEntries(OPTIONS.map((o) => [o, 0])) as Record<AttendanceStatus, number>
  let unchecked = 0
  for (const r of rows.value) {
    if (r.status) counts[r.status]++
    else unchecked++
  }
  return { counts, unchecked }
})

async function save() {
  const records = rows.value.filter((r) => r.status).map((r) => ({ studentId: r.studentId, status: r.status!, memo: r.memo }))
  saving.value = true
  await saveLessonAttendance(selected.value!.id, records)
  saving.value = false
  dirty.value = false
  const absent = records.filter((r) => r.status === 'ABSENT').length
  message.success(absent ? `저장했습니다. 결석 ${absent}명의 보호자에게 알림톡을 보냈습니다.` : '출결을 저장했습니다.')
  const idx = lessons.value.findIndex((l) => l.id === selected.value!.id)
  lessons.value = await lessonsOn(dayjs(day.value).format('YYYY-MM-DD'))
  selected.value = lessons.value[idx] ?? null
}
</script>

<template>
  <div class="page" :style="kindColors">
    <PageHeader v-if="studyOnly" title="오늘 수업 기록" description="수업을 고르고 학생마다 오늘 나간 진도(진도표 항목)·문제집·진행 상태를 기록합니다. 기록은 학생별 학습 현황과 학습 리포트에 바로 반영됩니다.">
      <NDatePicker v-model:value="day" type="date" />
    </PageHeader>
    <PageHeader v-else title="출결 체크" description="수업을 고르고 학생별 출결을 입력하세요. 결석은 보호자에게 자동으로 알립니다. '오늘 학습' 탭에서 공부한 내용을 기록합니다.">
      <NRadioGroup v-model:value="kindFilter">
        <NRadioButton value="ALL">전체 {{ lessons.length }}</NRadioButton>
        <NRadioButton value="LESSON">본수업 {{ lessons.filter((l) => !isClinic(l)).length }}</NRadioButton>
        <NRadioButton value="CLINIC">클리닉 {{ lessons.filter(isClinic).length }}</NRadioButton>
      </NRadioGroup>
      <NDatePicker v-model:value="day" type="date" />
    </PageHeader>

    <div class="layout">
      <aside class="card rise lessons">
        <h3 class="card-title">{{ dayjs(day).format('M월 D일 (dd)') }} 수업</h3>
        <NEmpty v-if="!shownLessons.length" :description="lessons.length ? '선택한 종류의 수업이 없습니다' : '수업이 없는 날입니다'" style="margin-top: 30px" />
        <button v-for="l in shownLessons" :key="l.id" class="lesson" :class="{ active: selected?.id === l.id, clinic: isClinic(l) }" @click="select(l)">
          <div class="between">
            <strong>{{ l.className }}</strong>
            <span v-if="l.state === 'ONGOING'" class="live"><span class="dot pulse" />진행 중</span>
          </div>
          <div class="muted small"><Clock :size="12" /> {{ l.startTime }}–{{ l.endTime }}<template v-if="l.teacher !== '-'"> · {{ l.teacher }}</template><template v-if="l.room !== '-'"> · {{ l.room }}</template></div>
          <div class="bar"><div :style="{ width: `${(l.checked / Math.max(1, l.enrolled)) * 100}%` }" /></div>
          <div class="muted tiny">출결 {{ l.checked }}/{{ l.enrolled }}</div>
        </button>
      </aside>

      <section class="card rise sheet">
        <template v-if="selected">
          <div class="sheet-head">
            <div>
              <h2>{{ selected.className }}</h2>
              <div class="muted small">{{ selected.startTime }}–{{ selected.endTime }} · {{ selected.teacher }} · {{ selected.room }}</div>
            </div>
            <div v-if="tab === 'attendance'" class="row">
              <NButton secondary @click="allPresent"><template #icon><CheckCheck :size="16" /></template>미체크 전원 출석</NButton>
              <NButton type="primary" :disabled="!dirty" :loading="saving" @click="save"><template #icon><Save :size="16" /></template>저장</NButton>
            </div>
          </div>
          <NTabs v-if="STUDY && !studyOnly" v-model:value="tab" type="line" class="tabs">
            <NTab name="attendance">출결</NTab>
            <NTab name="study">오늘 학습</NTab>
          </NTabs>
          <StudyLogPanel v-if="tab === 'study' && STUDY" :students="rows" :date="dayjs(day).format('YYYY-MM-DD')" :class-lesson-id="selected.id" />
          <NEmpty v-else-if="studyOnly" description="학습 기록은 학습 관리 데이터가 연결된 학원에서 쓸 수 있습니다." style="margin: 60px 0" />
          <template v-else>
          <div class="summary">
            <StatusBadge v-for="o in OPTIONS" :key="o" :tone="ATTENDANCE[o].tone" :label="`${ATTENDANCE[o].label} ${summary.counts[o]}`" />
            <StatusBadge tone="neutral" :label="`미체크 ${summary.unchecked}`" />
          </div>
          <NSpin :show="loading">
            <ul class="roster">
              <li v-for="(r, i) in rows" :key="r.studentId" :class="{ unchecked: !r.status }">
                <span class="idx">{{ i + 1 }}</span>
                <span class="av">{{ r.name.slice(0, 1) }}</span>
                <div class="who">
                  <strong>{{ r.name }}</strong>
                  <span class="muted tiny">누적 출석률 {{ percent(r.rate, 0) }}</span>
                </div>
                <div class="seg" role="radiogroup" :aria-label="`${r.name} 출결`">
                  <button
                    v-for="o in OPTIONS"
                    :key="o"
                    role="radio"
                    :aria-checked="r.status === o"
                    :class="[o, { on: r.status === o }]"
                    @click="set(r, o)"
                  >
                    {{ ATTENDANCE[o].label }}
                  </button>
                </div>
                <NInput v-model:value="r.memo" size="small" placeholder="메모" class="memo" @update:value="dirty = true" />
              </li>
            </ul>
          </NSpin>
          </template>
        </template>
        <NEmpty v-else description="왼쪽에서 수업을 선택하세요" style="margin: 80px 0" />
      </section>
    </div>
  </div>
</template>

<style scoped>
.layout {
  display: grid;
  grid-template-columns: 320px minmax(0, 1fr);
  gap: 18px;
  align-items: start;
}
.lessons {
  display: grid;
  gap: 8px;
  max-height: calc(100vh - 200px);
  overflow: auto;
}
.lesson {
  text-align: left;
  padding: 12px;
  border-radius: 14px;
  border: 1px solid var(--border);
  background: var(--surface-2);
  color: inherit;
  font: inherit;
  cursor: pointer;
  display: grid;
  gap: 4px;
  transition: border-color 0.2s;
}
.lesson {
  border-left: 4px solid var(--kind-main);
}
.lesson.clinic {
  border-left: 4px solid var(--kind-clinic);
}
.lesson.active {
  border-color: var(--brand);
  box-shadow: var(--glow);
}
.small {
  font-size: 12.5px;
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
.tiny {
  font-size: 11.5px;
}
.bar {
  height: 5px;
  border-radius: 5px;
  background: var(--border);
  overflow: hidden;
}
.bar div {
  height: 100%;
  background: var(--good);
}
.live {
  display: inline-flex;
  gap: 6px;
  align-items: center;
  font-size: 11.5px;
  color: var(--good-text);
  font-weight: 700;
}
.live .dot {
  background: var(--good);
  color: var(--good);
}
.tabs {
  margin-top: 8px;
  margin-bottom: 10px;
}
.sheet-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 12px;
  flex-wrap: wrap;
}
h2 {
  margin: 0;
  font-size: 20px;
}
.summary {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
  margin: 14px 0;
}
.roster {
  list-style: none;
  margin: 0;
  padding: 0;
}
.roster li {
  display: grid;
  grid-template-columns: 24px 34px minmax(110px, 1fr) auto minmax(100px, 160px);
  align-items: center;
  gap: 10px;
  padding: 10px 6px;
  border-bottom: 1px solid var(--border);
}
.roster li.unchecked {
  background: color-mix(in srgb, var(--warning) 6%, transparent);
}
.idx {
  color: var(--text-3);
  font-size: 12px;
  text-align: right;
}
.av {
  width: 32px;
  height: 32px;
  border-radius: 50%;
  display: grid;
  place-items: center;
  font-weight: 800;
  font-size: 13px;
  color: #fff;
  background: var(--brand-grad);
}
.who {
  display: flex;
  flex-direction: column;
}
.seg {
  display: inline-flex;
  border: 1px solid var(--border-strong);
  border-radius: 10px;
  overflow: hidden;
}
.seg button {
  padding: 7px 11px;
  border: none;
  background: transparent;
  color: var(--text-2);
  font: inherit;
  font-size: 12.5px;
  cursor: pointer;
  border-right: 1px solid var(--border);
}
.seg button:last-child {
  border-right: none;
}
.seg button:hover {
  background: var(--surface-2);
}
.seg button.on {
  color: #fff;
  font-weight: 700;
}
.seg button.on.PRESENT {
  background: #0c8a0c;
}
.seg button.on.LATE {
  background: #c98500;
}
.seg button.on.EARLY_LEAVE {
  background: #c8643e;
}
.seg button.on.ABSENT {
  background: #d03b3b;
}
.seg button.on.EXCUSED {
  background: #5f6782;
}
@media (max-width: 1100px) {
  .layout {
    grid-template-columns: 1fr;
  }
  .roster li {
    grid-template-columns: 34px 1fr;
  }
  .idx {
    display: none;
  }
  .seg,
  .memo {
    grid-column: 1 / -1;
  }
}
</style>

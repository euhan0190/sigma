<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { NButton, NDatePicker, NEmpty, NRadioButton, NRadioGroup, NSkeleton, NTooltip } from 'naive-ui'
import { ChevronLeft, ChevronRight, RefreshCw } from '@lucide/vue'
import { getLessonBoard, type LessonBoard, type LessonBoardStudent } from '@/api/lessonReal'
import type { LessonView } from '@/api/academy'
import { ATTENDANCE } from '@/utils/labels'
import { dayjs } from '@/utils/format'
import { useChartBase } from '@/composables/useChart'

/**
 * 대시보드 > 시간대별 수업·출석 현황
 *  - 하루의 수업을 시작 시각(정시)별로 묶고, 수업마다 학생 이름을 출결 상태 색으로 보여 준다
 *  - 날짜를 바꿔 전날·다음 날도 본다. 오늘이면 1분마다 새로 고친다
 *  - 수업을 누르면 그 수업의 출결 체크 화면으로 간다
 */
const router = useRouter()
// 다른 화면(시간표·출결 체크)과 같은 색: 본수업 파랑, 클리닉 빨강
const { colors } = useChartBase()
const MAIN_COLOR = computed(() => colors.value[0]!)
const CLINIC_COLOR = computed(() => colors.value[7]!)
const day = ref(dayjs().format('YYYY-MM-DD'))
const board = ref<LessonBoard | null>(null)
const loading = ref(false)
const failed = ref(false)
const kind = ref<'ALL' | 'LESSON' | 'CLINIC'>('ALL')
let timer = 0

async function load() {
  loading.value = true
  try {
    board.value = await getLessonBoard(day.value)
    failed.value = false
  } catch {
    failed.value = true
  } finally {
    loading.value = false
  }
}
watch(day, load)
onMounted(() => {
  load()
  timer = window.setInterval(() => isToday.value && load(), 60_000)
})
onBeforeUnmount(() => clearInterval(timer))

const dayTs = computed({
  get: () => dayjs(day.value).valueOf(),
  set: (v: number | null) => (day.value = dayjs(v ?? Date.now()).format('YYYY-MM-DD')),
})
const move = (n: number) => (day.value = dayjs(day.value).add(n, 'day').format('YYYY-MM-DD'))
const isToday = computed(() => dayjs(day.value).isSame(dayjs(), 'day'))
const relative = computed(() => {
  const d = dayjs(day.value).startOf('day').diff(dayjs().startOf('day'), 'day')
  return d === 0 ? '오늘' : d === -1 ? '어제' : d === 1 ? '내일' : d < 0 ? `${-d}일 전` : `${d}일 후`
})

const isClinic = (l: LessonView) => l.kind === 'CLINIC'
const lessons = computed(() =>
  (board.value?.lessons ?? []).filter((x) => (kind.value === 'ALL' ? true : kind.value === 'CLINIC' ? isClinic(x.lesson) : !isClinic(x.lesson))),
)

type Key = 'PRESENT' | 'LATE' | 'EARLY_LEAVE' | 'ABSENT' | 'EXCUSED' | 'UNCHECKED'
const KEYS: Key[] = ['PRESENT', 'LATE', 'EARLY_LEAVE', 'ABSENT', 'EXCUSED', 'UNCHECKED']
const keyOf = (s: LessonBoardStudent): Key => s.status ?? 'UNCHECKED'
function count(students: LessonBoardStudent[]) {
  const c: Record<Key, number> = { PRESENT: 0, LATE: 0, EARLY_LEAVE: 0, ABSENT: 0, EXCUSED: 0, UNCHECKED: 0 }
  students.forEach((s) => c[keyOf(s)]++)
  return c
}
const attended = (c: Record<Key, number>) => c.PRESENT + c.LATE + c.EARLY_LEAVE

const summary = computed(() => {
  const all = lessons.value.flatMap((x) => x.students)
  // 같은 학생이 본수업·클리닉 두 번 나오면 학생 수는 한 번만
  return { lessons: lessons.value.length, students: new Set(all.map((s) => s.studentId)).size, seats: all.length, c: count(all) }
})

/** 시작 시각의 정시로 묶는다 (14:30 시작 → 14시) */
const bands = computed(() => {
  const map = new Map<number, typeof lessons.value>()
  for (const x of lessons.value) {
    const h = Number(x.lesson.startTime.slice(0, 2))
    map.set(h, [...(map.get(h) ?? []), x])
  }
  return [...map.entries()]
    .sort((a, b) => a[0] - b[0])
    .map(([hour, list]) => {
      const c = count(list.flatMap((x) => x.students))
      return { hour, list: list.sort((a, b) => a.lesson.startTime.localeCompare(b.lesson.startTime)), c }
    })
})
const nowHour = computed(() => (isToday.value ? dayjs().hour() : -1))

const STATE: Record<string, string> = { DONE: '완료', ONGOING: '진행 중', UPCOMING: '예정' }
const open = (l: LessonView) => router.push({ path: '/attendance', query: { date: day.value, lesson: l.id } })
</script>

<template>
  <section class="card rise lboard">
    <div class="card-head">
      <div>
        <h3 class="card-title">시간대별 수업·출석 현황</h3>
        <div class="card-sub">
          {{ dayjs(day).format('M월 D일 dddd') }} ({{ relative }}) · 수업 {{ summary.lessons }}개 · 학생 {{ summary.students }}명
        </div>
      </div>
      <div class="tools">
        <NRadioGroup v-model:value="kind" size="small">
          <NRadioButton value="ALL">전체</NRadioButton>
          <NRadioButton value="LESSON">본수업</NRadioButton>
          <NRadioButton value="CLINIC">클리닉</NRadioButton>
        </NRadioGroup>
        <div class="datenav">
          <NButton size="small" quaternary circle aria-label="전날" @click="move(-1)"><template #icon><ChevronLeft :size="16" /></template></NButton>
          <NDatePicker v-model:value="dayTs" type="date" size="small" style="width: 130px" :actions="null" />
          <NButton size="small" quaternary circle aria-label="다음 날" @click="move(1)"><template #icon><ChevronRight :size="16" /></template></NButton>
          <NButton size="small" secondary round :disabled="isToday" @click="day = dayjs().format('YYYY-MM-DD')">오늘</NButton>
          <NTooltip>
            <template #trigger>
              <NButton size="small" quaternary circle aria-label="새로 고침" :loading="loading" @click="load"><template #icon><RefreshCw :size="14" /></template></NButton>
            </template>
            새로 고침 (오늘은 1분마다 자동)
          </NTooltip>
        </div>
      </div>
    </div>

    <!-- 합계 -->
    <div class="totals">
      <span class="kind-legend"><span class="sw" :style="{ background: MAIN_COLOR }" />본수업</span>
      <span class="kind-legend"><span class="sw" :style="{ background: CLINIC_COLOR }" />클리닉</span>
      <span class="sep" />
      <span v-for="k in KEYS" :key="k" class="total" :class="`t-${k}`">
        <span class="dot" />{{ ATTENDANCE[k].label }} <b>{{ summary.c[k] }}</b>
      </span>
      <span v-if="summary.seats" class="muted small rate">
        출석률 {{ Math.round((attended(summary.c) / Math.max(1, summary.seats - summary.c.UNCHECKED)) * 100) }}% (체크한 {{ summary.seats - summary.c.UNCHECKED }}명 기준)
      </span>
    </div>

    <NSkeleton v-if="!board && loading" text :repeat="4" />
    <NEmpty v-else-if="failed" description="수업 현황을 불러오지 못했습니다" style="padding: 24px 0" />
    <NEmpty v-else-if="!bands.length" :description="`${relative}은 수업이 없어요`" style="padding: 24px 0" />
    <div v-else class="bands">
      <div v-for="b in bands" :key="b.hour" class="band" :class="{ now: b.hour === nowHour }">
        <div class="hour">
          <b>{{ b.hour }}시</b>
          <span class="muted tiny">{{ attended(b.c) }}/{{ b.list.reduce((s, x) => s + x.students.length, 0) }}</span>
        </div>
        <div class="lessons">
          <button
            v-for="x in b.list"
            :key="x.lesson.id"
            type="button"
            class="lesson"
            :class="[x.lesson.state, { clinic: isClinic(x.lesson) }]"
            :style="{ '--c': isClinic(x.lesson) ? CLINIC_COLOR : MAIN_COLOR }"
            @click="open(x.lesson)"
          >
            <div class="l-head">
              <span class="l-time">{{ x.lesson.startTime }}–{{ x.lesson.endTime }}</span>
              <strong class="l-kind">{{ x.lesson.className }}</strong>
              <span class="l-state">
                <span v-if="x.lesson.state === 'ONGOING'" class="dot pulse" />{{ STATE[x.lesson.state] ?? '' }}
              </span>
            </div>
            <div class="l-count muted tiny">
              출석 {{ attended(count(x.students)) }}/{{ x.students.length }}
              <template v-if="count(x.students).ABSENT"> · 결석 {{ count(x.students).ABSENT }}</template>
              <template v-if="count(x.students).UNCHECKED && x.lesson.state !== 'UPCOMING'"> · 미체크 {{ count(x.students).UNCHECKED }}</template>
            </div>
            <div class="names">
              <span v-if="!x.students.length" class="muted tiny">대상 학생 없음</span>
              <span v-for="s in x.students" :key="s.studentId" class="name" :class="`n-${keyOf(s)}`" :title="`${s.name}${s.grade ? ` (${s.grade})` : ''} · ${ATTENDANCE[keyOf(s)].label}`">
                {{ s.name }}
              </span>
            </div>
          </button>
        </div>
      </div>
    </div>
  </section>
</template>

<style scoped>
.lboard {
  margin-bottom: 18px;
}
.tools {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}
.datenav {
  display: flex;
  align-items: center;
  gap: 4px;
}
.totals {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 14px;
  margin: 4px 0 12px;
  font-size: 12.5px;
  color: var(--text-2);
}
.total {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}
.total b {
  color: var(--text-1);
  font-variant-numeric: tabular-nums;
}
.total .dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
}
.rate {
  margin-left: auto;
}
.t-PRESENT .dot,
.n-PRESENT::before {
  background: var(--good);
}
.t-LATE .dot,
.n-LATE::before {
  background: var(--warning);
}
.t-EARLY_LEAVE .dot,
.n-EARLY_LEAVE::before {
  background: var(--serious, #e8833a);
}
.t-ABSENT .dot,
.n-ABSENT::before {
  background: var(--critical);
}
.t-EXCUSED .dot,
.n-EXCUSED::before {
  background: #7f88a3;
}
.t-UNCHECKED .dot,
.n-UNCHECKED::before {
  background: var(--border);
}
.bands {
  display: grid;
  gap: 2px;
}
.band {
  display: grid;
  grid-template-columns: 56px 1fr;
  gap: 12px;
  padding: 10px 6px;
  border-bottom: 1px solid var(--border);
  border-radius: 10px;
}
.band:last-child {
  border-bottom: none;
}
.band.now {
  background: color-mix(in srgb, var(--brand) 7%, transparent);
}
.hour {
  display: flex;
  flex-direction: column;
  padding-top: 4px;
  font-variant-numeric: tabular-nums;
}
.hour b {
  font-size: 15px;
}
.tiny {
  font-size: 11.5px;
}
.lessons {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(280px, 1fr));
  gap: 8px;
}
.lesson {
  text-align: left;
  border: 1px solid color-mix(in srgb, var(--c) 35%, var(--border));
  border-left: 5px solid var(--c);
  border-radius: 10px;
  padding: 10px 12px;
  background: color-mix(in srgb, var(--c) 9%, var(--surface));
  color: inherit;
  cursor: pointer;
  font: inherit;
  transition: box-shadow 0.15s;
}
.lesson:hover {
  box-shadow: 0 4px 14px -6px color-mix(in srgb, var(--c) 55%, transparent);
}
.l-kind {
  color: var(--c);
}
.lesson.DONE {
  opacity: 0.78;
}
.lesson.ONGOING {
  box-shadow: 0 0 0 2px color-mix(in srgb, var(--good) 45%, transparent);
}
.l-head {
  display: flex;
  align-items: center;
  gap: 8px;
}
.l-time {
  font-size: 12px;
  font-variant-numeric: tabular-nums;
  color: var(--text-2);
}
.l-head strong {
  font-size: 13.5px;
  font-weight: 800;
}
.l-state {
  margin-left: auto;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 11.5px;
  color: var(--text-3);
}
.lesson.ONGOING .l-state {
  color: var(--good-text);
  font-weight: 700;
}
.l-state .dot {
  background: var(--good);
  color: var(--good);
}
.l-count {
  margin: 2px 0 6px;
}
.names {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 14px;
}
.name {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 16px;
  font-weight: 700;
  line-height: 1.35;
  color: var(--text-1);
}
.name::before {
  content: '';
  width: 10px;
  height: 10px;
  border-radius: 50%;
  flex: none;
}
.kind-legend {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-weight: 600;
}
.sw {
  width: 14px;
  height: 10px;
  border-radius: 3px;
}
.sep {
  width: 1px;
  height: 14px;
  background: var(--border);
}
.n-UNCHECKED {
  color: var(--text-3);
  font-weight: 600;
}
.n-ABSENT {
  color: var(--critical-text, var(--critical));
  font-weight: 600;
}
</style>

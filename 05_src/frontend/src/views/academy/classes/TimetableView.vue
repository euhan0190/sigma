<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { NButton, NButtonGroup, NCheckbox, NRadioButton, NRadioGroup, NSelect, NTooltip } from 'naive-ui'
import { ChevronRight, TriangleAlert } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { getWeekLessons, listClassGroups, listSubjectsAndRooms, type ClassGroupRow, type LessonView } from '@/api/academy'
import { listStudentSchedules, type StudentScheduleRow } from '@/api/studentSchedules'
import LessonStudentsDrawer from './LessonStudentsDrawer.vue'
import { useChartBase } from '@/composables/useChart'
import { dayjs } from '@/utils/format'

/**
 * 주간 시간표 (FR-AC-033). 강사·강의실이 겹치면 경고 표시.
 * '반 시간표'는 반의 요일·시간(고정)으로 그리고, '날짜별 수업'은 실제 수업 회차로 그린다. 둘 다 수강생 이름을 보여 준다.
 */
const weekStart = ref(dayjs().startOf('week').add(1, 'day'))
const lessons = ref<LessonView[]>([])
const classes = ref<ClassGroupRow[]>([])
const mode = ref<'weekly' | 'dated'>('weekly')
const showNames = ref(true)
const view = ref<'all' | 'teacher' | 'room'>('all')
const target = ref<string | null>(null)

// 수업을 누르면 그 회차의 학생 정보 패널을 연다
const selected = ref<LessonView | null>(null)
const showStudents = ref(false)
function openLesson(l: LessonView) {
  if (mode.value === 'weekly') return
  selected.value = l
  showStudents.value = true
}

async function load() {
  lessons.value = await getWeekLessons(weekStart.value.format('YYYY-MM-DD'))
}
/** 강사·강의실 선택지 (이름으로 거른다) */
const teacherOptions = ref<{ label: string; value: string }[]>([])
const roomOptions = ref<{ label: string; value: string }[]>([])
const roomName = ref<Record<string, string>>({})
onMounted(async () => {
  void load()
  const [setup, groups, personal] = await Promise.all([listSubjectsAndRooms(), listClassGroups(), listStudentSchedules().catch(() => [] as StudentScheduleRow[])])
  classes.value = groups.filter((c) => c.status === 'ACTIVE')
  personalRows.value = personal
  teacherOptions.value = setup.teachers.map((t) => ({ label: t.name, value: t.name }))
  roomOptions.value = setup.classrooms.map((r) => ({ label: r.name, value: r.name }))
  roomName.value = Object.fromEntries(setup.classrooms.map((r) => [r.id, r.name]))
})
/** 반 id → 수강생 이름 */
const studentsOf = computed(() => new Map(classes.value.map((c) => [c.id, c.students ?? []])))
/** 개인 수업시간 (오늘 기준, 수업관리) — 같은 종류(본수업/클리닉)·요일·시각끼리 묶는다 */
const personalRows = ref<StudentScheduleRow[]>([])
const slotKey = (kind: string, dow: number, start: string, end: string) => `${kind}|${dow}|${start}|${end}`
const personalOf = computed(() => {
  const m = new Map<string, string[]>()
  for (const r of personalRows.value)
    for (const p of r.personal) {
      const k = slotKey(p.kind, p.dayOfWeek, p.startTime, p.endTime)
      m.set(k, [...(m.get(k) ?? []), r.name])
    }
  return m
})
const names = (l: LessonView) =>
  l.classGroupId
    ? (studentsOf.value.get(l.classGroupId) ?? []).map((s) => s.name)
    : (personalOf.value.get(slotKey(l.kind ?? 'LESSON', ((dayjs(l.date).day() + 6) % 7) + 1, l.startTime, l.endTime)) ?? [])

/** 반 시간표: 반의 요일·시간을 이번 주 날짜 칸에 놓는다 (수업 회차가 없어도 보인다) */
const weeklyItems = computed<LessonView[]>(() =>
  classes.value.flatMap((c) =>
    c.schedule.map((slot, i): LessonView => ({
      id: `${c.id}-${i}`,
      classGroupId: c.id,
      className: c.name,
      subject: c.subject,
      teacher: c.teacher,
      room: (slot.classroomId && roomName.value[slot.classroomId]) || '-',
      date: weekStart.value.add(slot.dayOfWeek - 1, 'day').format('YYYY-MM-DD'),
      startTime: slot.startTime,
      endTime: slot.endTime,
      enrolled: c.enrolled,
      checked: 0,
      state: 'UPCOMING' as LessonView['state'],
      conflict: false,
    })),
  ).concat(
    [...personalOf.value.entries()].map(([k, list]): LessonView => {
      const [kind, dow, startTime, endTime] = k.split('|')
      const clinic = kind === 'CLINIC'
      return {
        id: `personal-${k}`,
        classGroupId: null,
        kind: clinic ? 'CLINIC' : 'LESSON',
        className: clinic ? '클리닉' : '본수업',
        subject: clinic ? '클리닉' : '개인',
        teacher: '-',
        room: '-',
        date: weekStart.value.add(Number(dow) - 1, 'day').format('YYYY-MM-DD'),
        startTime: startTime!,
        endTime: endTime!,
        enrolled: list.length,
        checked: 0,
        state: 'UPCOMING' as LessonView['state'],
        conflict: false,
      }
    }),
  ),
)
function move(weeks: number) {
  weekStart.value = weeks === 0 ? dayjs().startOf('week').add(1, 'day') : weekStart.value.add(weeks, 'week')
  load()
}

const days = computed(() => Array.from({ length: 7 }, (_, i) => weekStart.value.add(i, 'day')))
const toMin = (t: string) => Number(t.slice(0, 2)) * 60 + Number(t.slice(3))

const filtered = computed(() =>
  (mode.value === 'weekly' ? weeklyItems.value : lessons.value).filter((l) => {
    if (view.value === 'teacher' && target.value) return l.teacher === target.value
    if (view.value === 'room' && target.value) return l.room === target.value
    return true
  }),
)

/** 표시 시간대: 수업이 있는 시간만 (수업이 없으면 9시~22시) */
const range = computed(() => {
  const items = filtered.value
  if (!items.length) return { from: 9, to: 22 }
  const from = Math.min(...items.map((l) => Math.floor(toMin(l.startTime) / 60)))
  const to = Math.max(...items.map((l) => Math.ceil(toMin(l.endTime) / 60)))
  return { from, to: Math.max(to, from + 1) }
})
const hours = computed(() => Array.from({ length: range.value.to - range.value.from }, (_, i) => range.value.from + i))

/** 시간이 겹치는 수업 묶음끼리만 폭을 나눠 나란히 배치: 수업마다 줄(lane)과 그 묶음의 줄 수 */
function lanesOf(dayIso: string) {
  const items = filtered.value.filter((l) => l.date === dayIso).sort((a, b) => a.startTime.localeCompare(b.startTime))
  const result: { l: LessonView; lane: number; width: number }[] = []
  let cluster: { l: LessonView; lane: number }[] = []
  let lanes: number[] = []
  let clusterEnd = -1
  const flush = () => {
    const width = Math.max(1, lanes.length)
    for (const { l, lane } of cluster) result.push({ l, lane, width })
    cluster = []
    lanes = []
    clusterEnd = -1
  }
  for (const l of items) {
    const st = toMin(l.startTime)
    if (cluster.length && st >= clusterEnd) flush()
    let lane = lanes.findIndex((end) => end <= st)
    if (lane === -1) {
      lane = lanes.length
      lanes.push(0)
    }
    lanes[lane] = toMin(l.endTime)
    clusterEnd = Math.max(clusterEnd, toMin(l.endTime))
    cluster.push({ l, lane })
  }
  flush()
  return result
}
const placed = computed(() => new Map(days.value.map((d) => [d.format('YYYY-MM-DD'), lanesOf(d.format('YYYY-MM-DD'))])))

// ---- 세로 크기: 30분 칸마다 높이를 따로 정해 학생 이름이 잘리지 않게 한다 (모든 요일이 같은 줄을 쓴다)
const SEG_MIN = 30
const SEG_BASE_PX = 42 // 내용이 적을 때 30분 칸 높이
const NAME_FONT_PX = 15
const NAME_LINE_PX = NAME_FONT_PX * 1.3
const BLOCK_PAD_PX = 10 + 4 + 2 // 위아래 여백 + 블록 사이 틈 + 여유
/** 요일 칸 너비 (화면 크기에 따라 바뀜) */
const colWidth = ref(160)
const ttEl = ref<HTMLElement | null>(null)
let ro: ResizeObserver | null = null
onMounted(() => {
  ro = new ResizeObserver(() => {
    const body = ttEl.value?.querySelector('.day-body') as HTMLElement | null
    if (body) colWidth.value = body.clientWidth
  })
  if (ttEl.value) ro.observe(ttEl.value)
})
onBeforeUnmount(() => ro?.disconnect())
let ctx: CanvasRenderingContext2D | null = null
function textLines(text: string, maxWidth: number): number {
  if (!ctx) {
    ctx = document.createElement('canvas').getContext('2d')
    if (!ctx) return 1
  }
  ctx.font = `700 ${NAME_FONT_PX}px ${getComputedStyle(document.body).fontFamily}`
  const space = ctx.measureText(' ').width
  let lines = 1
  let w = 0
  for (const word of text.split(' ')) {
    const ww = ctx.measureText(word).width
    if (w > 0 && w + space + ww > maxWidth) {
      lines += Math.max(1, Math.ceil(ww / maxWidth))
      w = ww % maxWidth
    } else {
      w += (w > 0 ? space : 0) + ww
    }
  }
  return lines
}
/** 블록 내용이 필요로 하는 높이 */
function needPx(l: LessonView, width: number): number {
  const inner = Math.max(40, colWidth.value / width - 6 - 16 - 3)
  const ns = names(l)
  if (showNames.value && ns.length) return textLines(ns.join(' · '), inner) * NAME_LINE_PX + BLOCK_PAD_PX
  return 12 * 1.4 + 11 * 1.4 + BLOCK_PAD_PX
}
/** 30분 칸별 높이 */
const segPx = computed(() => {
  const n = (range.value.to - range.value.from) * (60 / SEG_MIN)
  const arr = Array.from({ length: n }, () => SEG_BASE_PX)
  const base = range.value.from * 60
  for (const list of placed.value.values()) {
    for (const { l, width } of list) {
      const a = Math.max(0, Math.floor((toMin(l.startTime) - base) / SEG_MIN))
      const b = Math.min(n, Math.ceil((toMin(l.endTime) - base) / SEG_MIN))
      if (b <= a) continue
      // 이미 그 칸들이 가진 높이로 모자라는 만큼만 칸마다 고르게 늘린다
      const have = arr.slice(a, b).reduce((x, y) => x + y, 0)
      const need = needPx(l, width)
      if (need > have) {
        const add = (need - have) / (b - a)
        for (let i = a; i < b; i++) arr[i] = arr[i]! + add
      }
    }
  }
  return arr
})
const segTop = computed(() => {
  const tops = [0]
  for (const h of segPx.value) tops.push(tops[tops.length - 1]! + h)
  return tops
})
/** 시각(분) → 세로 위치(px) */
function yOf(m: number): number {
  const rel = (m - range.value.from * 60) / SEG_MIN
  const i = Math.max(0, Math.min(segPx.value.length - 1, Math.floor(rel)))
  if (rel >= segPx.value.length) return segTop.value[segPx.value.length]!
  return segTop.value[i]! + (rel - i) * segPx.value[i]!
}
const hourPx = (h: number) => yOf((h + 1) * 60) - yOf(h * 60)
const totalPx = computed(() => segTop.value[segTop.value.length - 1]!)

function layout(dayIso: string) {
  return (placed.value.get(dayIso) ?? []).map(({ l, lane, width }) => ({
    l,
    style: {
      top: `${yOf(toMin(l.startTime))}px`,
      height: `${yOf(toMin(l.endTime)) - yOf(toMin(l.startTime)) - 4}px`,
      left: `calc(${(lane / width) * 100}% + 3px)`,
      width: `calc(${100 / width}% - 6px)`,
    },
  }))
}

const { colors } = useChartBase()
const SUBJECT_SLOT: Record<string, number> = { 수학: 0, 영어: 1, 국어: 2, 과학: 3 }
const color = (s: string) => colors.value[SUBJECT_SLOT[s] ?? 6]!
/** 본수업과 클리닉은 색을 나눈다: 개인 본수업은 본수업 색, 클리닉은 클리닉 색, 반 수업은 과목 색 */
const MAIN_COLOR = computed(() => colors.value[0]!)
const CLINIC_COLOR = computed(() => colors.value[7]!) // 빨강 (대시보드·출결 체크와 같은 색)
const blockColor = (l: LessonView) => (l.kind === 'CLINIC' ? CLINIC_COLOR.value : l.kind === 'LESSON' ? MAIN_COLOR.value : color(l.subject))
const conflicts = computed(() => filtered.value.filter((l) => l.conflict).length)
const nowLine = computed(() => {
  const now = dayjs()
  const m = now.hour() * 60 + now.minute()
  if (m < range.value.from * 60 || m > range.value.to * 60) return null
  return { day: now.format('YYYY-MM-DD'), top: yOf(m) }
})
</script>

<template>
  <div class="page">
    <PageHeader title="시간표" :description="mode === 'weekly' ? '반·학생별 요일·시간 (고정 시간표) — 본수업과 클리닉은 색으로 구분' : `${weekStart.format('YYYY년 M월 D일')} ~ ${weekStart.add(6, 'day').format('M월 D일')}`">
      <NRadioGroup v-model:value="mode">
        <NRadioButton value="weekly">주간 시간표</NRadioButton>
        <NRadioButton value="dated">날짜별 수업</NRadioButton>
      </NRadioGroup>
      <NButtonGroup v-if="mode === 'dated'">
        <NButton @click="move(-1)">이전 주</NButton>
        <NButton @click="move(0)">이번 주</NButton>
        <NButton @click="move(1)">다음 주 <ChevronRight :size="14" /></NButton>
      </NButtonGroup>
    </PageHeader>

    <div class="toolbar card rise">
      <NRadioGroup v-model:value="view" @update:value="target = null">
        <NRadioButton value="all">전체</NRadioButton>
        <NRadioButton value="teacher">강사별</NRadioButton>
        <NRadioButton value="room">강의실별</NRadioButton>
      </NRadioGroup>
      <NSelect
        v-if="view !== 'all'"
        v-model:value="target"
        :options="view === 'teacher' ? teacherOptions : roomOptions"
        :placeholder="view === 'teacher' ? '강사 선택' : '강의실 선택'"
        clearable
        style="width: 180px"
      />
      <NCheckbox v-model:checked="showNames">학생 이름</NCheckbox>
      <div class="legend">
        <span><span class="dot" :style="{ background: MAIN_COLOR }" />본수업</span>
        <span><span class="dot clinic" :style="{ background: CLINIC_COLOR }" />클리닉</span>
        <span v-for="s in ['수학', '영어', '국어', '과학'].filter((x) => filtered.some((l) => l.subject === x))" :key="s"><span class="dot" :style="{ background: color(s) }" />{{ s }}</span>
      </div>
      <StatusBadge v-if="conflicts" tone="warning" :label="`겹치는 수업 ${conflicts}건`" />
    </div>

    <section class="card rise tt-wrap">
      <div ref="ttEl" class="tt">
        <div class="hours">
          <div class="corner" />
          <div v-for="h in hours" :key="h" class="hour" :style="{ height: `${hourPx(h)}px` }">{{ h }}:00</div>
        </div>
        <div v-for="d in days" :key="d.format('YYYY-MM-DD')" class="day" :class="{ today: d.isSame(dayjs(), 'day') }">
          <div class="day-head">
            <b>{{ d.format('dd') }}</b>
            <span v-if="mode === 'dated'">{{ d.format('M/D') }}</span>
          </div>
          <div class="day-body" :style="{ height: `${totalPx}px` }">
            <div v-for="h in hours" :key="h" class="slot" :style="{ height: `${hourPx(h)}px` }" />
            <div v-if="mode === 'dated' && nowLine && nowLine.day === d.format('YYYY-MM-DD')" class="now" :style="{ top: `${nowLine.top}px` }" />
            <NTooltip v-for="{ l, style } in layout(d.format('YYYY-MM-DD'))" :key="l.id">
              <template #trigger>
                <div class="block" :class="[l.state, { conflict: l.conflict, clinic: l.kind === 'CLINIC' }]" :style="{ ...style, '--c': blockColor(l) }" role="button" tabindex="0" @click="openLesson(l)" @keydown.enter="openLesson(l)">
                  <!-- 학생 이름만 표시 (수업 종류·시간은 색과 위치, 자세한 내용은 말풍선) -->
                  <span v-if="showNames && names(l).length" class="names">{{ names(l).join(' · ') }}</span>
                  <template v-else>
                    <strong>{{ l.className }}</strong>
                    <span>{{ l.startTime }}–{{ l.endTime }} · {{ names(l).length || l.enrolled }}명</span>
                  </template>
                  <TriangleAlert v-if="l.conflict" :size="13" class="warn-icon" />
                </div>
              </template>
              {{ l.className }} {{ l.startTime }}–{{ l.endTime }} · {{ names(l).length || l.enrolled }}명{{ l.teacher !== '-' ? ` · ${l.teacher}` : '' }}{{ l.room !== '-' ? ` · ${l.room}` : '' }}{{ mode === 'dated' ? ' (눌러서 학생 보기)' : '' }}
              <template v-if="names(l).length"><br />{{ names(l).join(', ') }}</template>
              <template v-if="l.conflict"><br />⚠ 같은 시간에 강의실 또는 강사가 겹칩니다</template>
            </NTooltip>
          </div>
        </div>
      </div>
    </section>
    <LessonStudentsDrawer v-model:show="showStudents" :lesson="selected" />
  </div>
</template>

<style scoped>
.block {
  cursor: pointer;
}
.toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 16px;
  padding: 12px 16px;
  flex-wrap: wrap;
}
.legend {
  display: flex;
  gap: 12px;
  font-size: 12.5px;
  color: var(--text-2);
  margin-left: auto;
}
.legend span {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}
.tt-wrap {
  padding: 0;
  overflow: auto;
}
.tt {
  display: grid;
  grid-template-columns: 56px repeat(7, minmax(140px, 1fr));
  min-width: 920px;
}
.corner {
  height: 52px;
}
.hours {
  border-right: 1px solid var(--border);
}
.hour {
  font-size: 11px;
  color: var(--text-3);
  text-align: right;
  padding-right: 8px;
  transform: translateY(-7px);
}
.day {
  border-right: 1px solid var(--border);
}
.day:last-child {
  border-right: none;
}
.day-head {
  height: 52px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  border-bottom: 1px solid var(--border);
  position: sticky;
  top: 0;
  background: var(--surface);
  z-index: 2;
}
.day-head span {
  font-size: 11.5px;
  color: var(--text-3);
}
.day.today .day-head b {
  color: #fff;
  background: var(--brand-grad);
  padding: 1px 9px;
  border-radius: 999px;
}
.day.today .day-body {
  background: color-mix(in srgb, var(--brand) 4%, transparent);
}
.day-body {
  position: relative;
}
.slot {
  border-bottom: 1px solid var(--border);
}
.now {
  position: absolute;
  left: 0;
  right: 0;
  height: 2px;
  background: #e5484d;
  z-index: 3;
}
.now::before {
  content: '';
  position: absolute;
  left: -4px;
  top: -3px;
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: #e5484d;
}
.block {
  position: absolute;
  border-radius: 10px;
  padding: 5px 8px;
  font-size: 11px;
  display: flex;
  flex-direction: column;
  gap: 1px;
  overflow: hidden;
  color: var(--text-1);
  background: color-mix(in srgb, var(--c) 20%, var(--surface));
  border-left: 3px solid var(--c);
  cursor: default;
  transition: transform 0.15s;
}
.block:hover {
  transform: scale(1.02);
  z-index: 4;
}
.block .names {
  white-space: normal;
  color: var(--text-1);
  font-size: 15px;
  font-weight: 700;
  line-height: 1.3;
  overflow: hidden;
}
.block strong {
  font-size: 12px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.block span {
  color: var(--text-2);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.block.clinic {
  border-left-style: dashed;
  background: repeating-linear-gradient(135deg, color-mix(in srgb, var(--c) 22%, var(--surface)) 0 8px, color-mix(in srgb, var(--c) 14%, var(--surface)) 8px 16px);
}
.block.DONE {
  opacity: 0.6;
}
.block.ONGOING {
  box-shadow: 0 0 0 2px var(--c);
}
.block.conflict {
  outline: 2px solid var(--warning);
  outline-offset: -2px;
}
.warn-icon {
  position: absolute;
  right: 6px;
  top: 6px;
  color: var(--warning);
}
</style>

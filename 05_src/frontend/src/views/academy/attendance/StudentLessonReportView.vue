<script setup lang="ts">
import { computed, h, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { NButton, NDataTable, NDatePicker, NRadioButton, NRadioGroup, NSelect, NTag, useMessage, type DataTableColumns } from 'naive-ui'
import { BookOpenCheck, CalendarCheck, CalendarDays, CalendarX, DoorOpen, List, Search } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatCard from '@/components/StatCard.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { listStudents, type StudentRow } from '@/api/academy'
import { getStudentLessonReport, type StudentLessonDay, type StudentLessonReport, type StudentLessonRow } from '@/api/studentLessons'
import { ATTENDANCE, STUDENT_STATUS } from '@/utils/labels'
import { dayjs } from '@/utils/format'

/** 출결 관리 > 출결현황(학생) — 기간 동안 한 학생이 받은 수업 횟수와 기본 스케줄·회차별 출결·등하원 기록 */
const route = useRoute()
const router = useRouter()
const message = useMessage()

const students = ref<StudentRow[]>([])
const studentId = ref<string | null>((route.query.studentId as string) || null)
const range = ref<[number, number]>([
  route.query.from ? dayjs(String(route.query.from)).valueOf() : dayjs().startOf('month').valueOf(),
  route.query.to ? dayjs(String(route.query.to)).valueOf() : dayjs().valueOf(),
])
const report = ref<StudentLessonReport | null>(null)
const loading = ref(false)
const filter = ref<'ALL' | 'LESSON' | 'OFF'>('ALL')
/** 달력(기본) / 리스트 */
const view = ref<'calendar' | 'list'>(route.query.view === 'list' ? 'list' : 'calendar')

const options = computed(() =>
  students.value.map((s) => ({
    label: `${s.name} (${s.grade || '-'}) · ${s.studentNo}${s.status === 'ENROLLED' ? '' : ` · ${STUDENT_STATUS[s.status]?.label ?? s.status}`}`,
    value: s.id,
  })),
)

onMounted(async () => {
  students.value = await listStudents().catch(() => [])
  if (studentId.value) void load()
})

function preset(kind: 'thisMonth' | 'lastMonth' | 'last30') {
  const now = dayjs()
  if (kind === 'thisMonth') range.value = [now.startOf('month').valueOf(), now.valueOf()]
  else if (kind === 'lastMonth') range.value = [now.subtract(1, 'month').startOf('month').valueOf(), now.subtract(1, 'month').endOf('month').valueOf()]
  else range.value = [now.subtract(29, 'day').valueOf(), now.valueOf()]
  if (studentId.value) void load()
}

async function load() {
  if (!studentId.value) {
    message.warning('학생을 선택하세요.')
    return
  }
  const from = dayjs(range.value[0]).format('YYYY-MM-DD')
  const to = dayjs(range.value[1]).format('YYYY-MM-DD')
  loading.value = true
  try {
    report.value = await getStudentLessonReport(studentId.value, from, to)
    void router.replace({ query: { ...route.query, studentId: studentId.value, from, to } })
  } catch (e) {
    message.error(e instanceof Error ? e.message : '수업 현황을 불러오지 못했습니다.')
  } finally {
    loading.value = false
  }
}

const DOW = ['', '월', '화', '수', '목', '금', '토', '일']
const WEEK_HEAD = DOW.slice(1)
const TYPE: Record<string, string> = { MAKEUP: '보강', EXTRA: '추가' }
const METHOD: Record<string, string> = { KEYPAD: '출결 앱', MANUAL: '직접', QR: 'QR' }

function hm(iso: string) {
  return dayjs(iso).format('HH:mm')
}
function lessonBadge(l: StudentLessonRow) {
  if (l.state === 'CANCELED') return { tone: 'neutral' as const, label: '휴강' }
  if (l.attendance) return { tone: ATTENDANCE[l.attendance].tone, label: ATTENDANCE[l.attendance].label }
  if (l.state === 'DONE') return { tone: 'neutral' as const, label: '미체크' }
  return { tone: 'info' as const, label: l.state === 'ONGOING' ? '진행 중' : '예정' }
}
const hasLesson = (d: StudentLessonDay) => d.lessons.some((l) => l.state !== 'CANCELED')

const rows = computed(() =>
  (report.value?.days ?? []).filter((d) => filter.value === 'ALL' || (filter.value === 'LESSON' ? hasLesson(d) : !hasLesson(d) && d.checkins.length > 0)),
)

const columns: DataTableColumns<StudentLessonDay> = [
  {
    title: '날짜',
    key: 'date',
    width: 110,
    render: (d) => {
      const day = dayjs(d.date)
      const dow = day.day()
      return h('span', { class: ['num', dow === 0 ? 'sun' : dow === 6 ? 'sat' : ''] }, `${day.format('MM.DD')} (${day.format('dd')})`)
    },
  },
  {
    title: '수업 · 출결',
    key: 'lessons',
    minWidth: 320,
    render: (d) =>
      d.lessons.length
        ? h(
            'div',
            { class: 'lessons' },
            d.lessons.map((l) => {
              const b = lessonBadge(l)
              return h('div', { class: ['lesson', l.state === 'CANCELED' ? 'canceled' : ''] }, [
                h('span', { class: 'num time' }, `${l.startTime}~${l.endTime}`),
                h('span', { class: 'cls' }, l.className),
                TYPE[l.type] ? h(NTag, { size: 'tiny', bordered: false, type: 'warning' }, { default: () => TYPE[l.type] }) : null,
                h(StatusBadge, { tone: b.tone, label: b.label }),
                l.memo ? h('span', { class: 'muted small' }, l.memo) : null,
              ])
            }),
          )
        : h(NTag, { size: 'small', bordered: false }, { default: () => '수업 없는 날' }),
  },
  {
    title: '등원',
    key: 'in',
    width: 80,
    render: (d) => {
      const first = d.checkins.find((c) => c.direction === 'IN')
      return h('span', { class: 'num' }, first ? hm(first.checkedAt) : '-')
    },
  },
  {
    title: '하원',
    key: 'out',
    width: 80,
    render: (d) => {
      const last = [...d.checkins].reverse().find((c) => c.direction === 'OUT')
      return h('span', { class: 'num' }, last ? hm(last.checkedAt) : '-')
    },
  },
  {
    title: '등하원 기록',
    key: 'checkins',
    minWidth: 200,
    render: (d) =>
      d.checkins.length
        ? h(
            'div',
            { class: 'checkins' },
            d.checkins.map((c) =>
              h('span', { class: ['chip', c.direction] }, `${c.direction === 'IN' ? '등원' : '하원'} ${hm(c.checkedAt)}${METHOD[c.method] ? ` · ${METHOD[c.method]}` : ''}`),
            ),
          )
        : h('span', { class: 'muted small' }, hasLesson(d) ? '기록 없음' : '-'),
  },
]

function setView(v: 'calendar' | 'list') {
  view.value = v
  void router.replace({ query: { ...route.query, view: v } })
}

interface CalCell {
  date: string
  day: number
  dow: number
  inMonth: boolean
  inRange: boolean
  data?: StudentLessonDay
}
/** 달력: 기간이 걸친 달마다 월요일 시작 주 단위 칸. 기간 밖 날짜는 흐리게 */
const months = computed(() => {
  if (!report.value) return []
  const byDate = new Map(report.value.days.map((d) => [d.date, d]))
  const from = dayjs(report.value.from)
  const to = dayjs(report.value.to)
  const result: { key: string; title: string; weeks: CalCell[][] }[] = []
  for (let m = from.startOf('month'); !m.isAfter(to, 'month'); m = m.add(1, 'month')) {
    let cur = m.subtract((m.day() + 6) % 7, 'day')
    const end = m.endOf('month')
    const weeks: CalCell[][] = []
    while (!cur.isAfter(end, 'day')) {
      const week: CalCell[] = []
      for (let i = 0; i < 7; i++, cur = cur.add(1, 'day')) {
        const date = cur.format('YYYY-MM-DD')
        week.push({ date, day: cur.date(), dow: cur.day(), inMonth: cur.month() === m.month(), inRange: !cur.isBefore(from, 'day') && !cur.isAfter(to, 'day'), data: byDate.get(date) })
      }
      weeks.push(week)
    }
    result.push({ key: m.format('YYYY-MM'), title: m.format('YYYY년 M월'), weeks })
  }
  return result
})
const todayStr = dayjs().format('YYYY-MM-DD')
function firstIn(d: StudentLessonDay) {
  const c = d.checkins.find((x) => x.direction === 'IN')
  return c ? hm(c.checkedAt) : null
}
function lastOut(d: StudentLessonDay) {
  const c = [...d.checkins].reverse().find((x) => x.direction === 'OUT')
  return c ? hm(c.checkedAt) : null
}
const offDay = (c: CalCell) => !!c.data && !hasLesson(c.data) && c.data.checkins.length > 0

const s = computed(() => report.value?.summary)
const periodLabel = computed(() => (report.value ? `${dayjs(report.value.from).format('YYYY.MM.DD')} ~ ${dayjs(report.value.to).format('YYYY.MM.DD')}` : ''))
</script>

<template>
  <div class="page">
    <PageHeader title="출결현황(학생)" description="기간 동안 학생이 수업을 몇 회 받았는지, 기본 스케줄과 회차별 출결, 등하원 기록(수업 없는 날 포함)을 함께 봅니다." />

    <section class="card rise filters">
      <label class="field">
        <span class="muted small">학생</span>
        <NSelect v-model:value="studentId" :options="options" filterable clearable placeholder="학생 이름으로 검색" class="student" @update:value="(v: string | null) => v && load()" />
      </label>
      <label class="field">
        <span class="muted small">기간</span>
        <NDatePicker v-model:value="range" type="daterange" :clearable="false" />
      </label>
      <div class="presets">
        <NButton size="small" quaternary @click="preset('thisMonth')">이번 달</NButton>
        <NButton size="small" quaternary @click="preset('lastMonth')">지난 달</NButton>
        <NButton size="small" quaternary @click="preset('last30')">최근 30일</NButton>
      </div>
      <NButton type="primary" :loading="loading" :disabled="!studentId" @click="load"><template #icon><Search :size="16" /></template>조회</NButton>
    </section>

    <template v-if="report && s">
      <div class="who">
        <strong class="link" @click="router.push(`/students/${report.student.id}`)">{{ report.student.name }}</strong>
        <span class="muted">{{ report.student.grade ?? '' }} · {{ report.student.studentNo }}번</span>
        <StatusBadge v-if="STUDENT_STATUS[report.student.status as keyof typeof STUDENT_STATUS]" :tone="STUDENT_STATUS[report.student.status as keyof typeof STUDENT_STATUS].tone" :label="STUDENT_STATUS[report.student.status as keyof typeof STUDENT_STATUS].label" />
        <span class="muted small">{{ periodLabel }}</span>
      </div>

      <div class="grid grid-4 kpis">
        <StatCard label="받은 수업" :value="s.attended" unit="회" :icon="BookOpenCheck" accent="#22d3ee" :hint="`예정 회차 ${s.scheduled}회 중 (출석·지각·조퇴)`" />
        <StatCard label="출석률" :value="s.rate" :decimals="1" unit="%" :icon="CalendarCheck" accent="#3ccf8e" hint="출결을 체크한 회차 기준" />
        <StatCard label="결석" :value="s.absent + s.excused" unit="회" :icon="CalendarX" accent="#e66767" :hint="s.excused ? `사유결석 ${s.excused}회 포함` : ''" />
        <StatCard label="등원한 날" :value="s.checkinDays" unit="일" :icon="DoorOpen" accent="#7c74ff" :hint="s.offScheduleDays ? `수업 없는 날 ${s.offScheduleDays}일 포함` : ''" />
      </div>

      <div class="badges">
        <StatusBadge :tone="ATTENDANCE.PRESENT.tone" :label="`출석 ${s.present}`" />
        <StatusBadge :tone="ATTENDANCE.LATE.tone" :label="`지각 ${s.late}`" />
        <StatusBadge :tone="ATTENDANCE.EARLY_LEAVE.tone" :label="`조퇴 ${s.earlyLeave}`" />
        <StatusBadge :tone="ATTENDANCE.ABSENT.tone" :label="`결석 ${s.absent}`" />
        <StatusBadge :tone="ATTENDANCE.EXCUSED.tone" :label="`${ATTENDANCE.EXCUSED.label} ${s.excused}`" />
        <StatusBadge tone="neutral" :label="`미체크 ${s.unchecked}`" />
        <StatusBadge v-if="s.upcoming" tone="info" :label="`예정 ${s.upcoming}`" />
        <StatusBadge v-if="s.canceled" tone="neutral" :label="`휴강 ${s.canceled}`" />
      </div>

      <div class="layout">
        <section class="card rise">
          <div class="toolbar">
            <h3 class="card-title">일자별 출결 · 등하원</h3>
            <NRadioGroup :value="view" size="small" @update:value="setView">
              <NRadioButton value="calendar"><span class="seg"><CalendarDays :size="14" />달력</span></NRadioButton>
              <NRadioButton value="list"><span class="seg"><List :size="14" />리스트</span></NRadioButton>
            </NRadioGroup>
          </div>

          <div v-if="view === 'calendar'" class="calendars">
            <div class="legend muted small">
              <span><i class="dot IN" />등원</span>
              <span><i class="dot OUT" />하원</span>
              <span><i class="dot off" />수업 없이 등원한 날</span>
            </div>
            <div v-for="mo in months" :key="mo.key" class="month">
              <h4>{{ mo.title }}</h4>
              <div class="cal-head">
                <span v-for="(d, i) in WEEK_HEAD" :key="d" :class="{ sat: i === 5, sun: i === 6 }">{{ d }}</span>
              </div>
              <div class="cal-body">
                <div v-for="(week, wi) in mo.weeks" :key="wi" class="cal-week">
                  <div v-for="c in week" :key="c.date" class="cell" :class="{ out: !c.inMonth, dim: !c.inRange, today: c.date === todayStr, off: c.inMonth && offDay(c) }">
                    <template v-if="c.inMonth">
                      <div class="cell-day num" :class="{ sun: c.dow === 0, sat: c.dow === 6 }">{{ c.day }}</div>
                      <template v-if="c.data">
                        <div
                          v-for="l in c.data.lessons"
                          :key="l.lessonId"
                          class="cal-lesson"
                          :class="{ canceled: l.state === 'CANCELED', clinic: l.className === '클리닉' }"
                          :title="`${l.startTime}~${l.endTime} ${l.className}${l.memo ? ' · ' + l.memo : ''}`"
                        >
                          <StatusBadge :tone="lessonBadge(l).tone" :label="lessonBadge(l).label" />
                          <span class="cal-cls">{{ l.className }}</span>
                        </div>
                        <div v-if="c.data.checkins.length" class="cal-io num">
                          <span v-if="firstIn(c.data)" class="io IN">{{ firstIn(c.data) }}</span>
                          <span v-if="lastOut(c.data)" class="io OUT">{{ lastOut(c.data) }}</span>
                        </div>
                      </template>
                    </template>
                  </div>
                </div>
              </div>
            </div>
          </div>

          <template v-else>
          <div class="toolbar">
            <NRadioGroup v-model:value="filter" size="small">
              <NRadioButton value="ALL">전체</NRadioButton>
              <NRadioButton value="LESSON">수업 있는 날</NRadioButton>
              <NRadioButton value="OFF">수업 없이 등원</NRadioButton>
            </NRadioGroup>
            <span class="muted small">{{ rows.length }}일</span>
          </div>
          <NDataTable :columns="columns" :data="rows" :loading="loading" :pagination="{ pageSize: 31 }" :scroll-x="820" size="small" :row-key="(r: StudentLessonDay) => r.date" />
          </template>
        </section>

        <section class="card rise">
          <h3 class="card-title">기본 스케줄</h3>
          <div class="card-sub">기간 중 수강한 반과 주간 시간표</div>
          <p v-if="!report.schedules.length" class="muted empty">기간 중 수강한 반·등록된 수업시간이 없습니다.</p>
          <div v-for="sc in report.schedules" :key="(sc.classGroupId ?? sc.className) + sc.startDate" class="schedule" :class="{ clinic: sc.className === '클리닉' }">
            <div class="between">
              <strong>{{ sc.className }}</strong>
              <span class="muted small">{{ sc.classGroupId ? `${sc.subject} · ${sc.teacher}` : '수업관리에서 지정' }}</span>
            </div>
            <div class="muted small">{{ sc.classGroupId ? '수강' : '적용' }} {{ dayjs(sc.startDate).format('YY.MM.DD') }} ~ {{ sc.endDate ? dayjs(sc.endDate).format('YY.MM.DD') : sc.classGroupId ? '수강 중' : '' }}</div>
            <ul>
              <li v-for="(sl, i) in sc.slots" :key="i">
                <b>{{ DOW[sl.dayOfWeek] }}</b>
                <span class="num">{{ sl.startTime }}~{{ sl.endTime }}</span>
                <span v-if="sl.room !== '-'" class="muted small">{{ sl.room }}</span>
              </li>
              <li v-if="!sc.slots.length" class="muted small">등록된 시간표 없음</li>
            </ul>
          </div>
        </section>
      </div>
    </template>
    <section v-else-if="!loading" class="card rise empty-state muted">학생과 기간을 선택한 뒤 조회하세요.</section>
  </div>
</template>

<style scoped>
.filters {
  display: flex;
  align-items: flex-end;
  gap: 14px;
  flex-wrap: wrap;
  margin-bottom: 18px;
}
.field {
  display: grid;
  gap: 4px;
}
.student {
  width: 300px;
  max-width: 100%;
}
.presets {
  display: flex;
  gap: 2px;
}
.who {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 12px;
  font-size: 15px;
}
.link {
  cursor: pointer;
  font-size: 18px;
}
.kpis {
  margin-bottom: 12px;
}
.badges {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
  margin-bottom: 18px;
}
.layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 320px;
  gap: 18px;
  align-items: start;
}
.toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.toolbar .card-title {
  margin: 0;
  margin-right: auto;
}
.small {
  font-size: 12px;
}
.num {
  font-variant-numeric: tabular-nums;
}
:deep(.sun) {
  color: var(--critical, #e66767);
}
:deep(.sat) {
  color: #2f6fd6;
}
:deep(.lessons) {
  display: grid;
  gap: 4px;
}
:deep(.lesson) {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
:deep(.lesson.canceled .cls),
:deep(.lesson.canceled .time) {
  text-decoration: line-through;
  color: var(--text-2);
}
:deep(.lesson .time) {
  color: var(--text-2);
  font-size: 12.5px;
}
:deep(.lesson .cls) {
  font-weight: 600;
}
:deep(.checkins) {
  display: flex;
  gap: 4px;
  flex-wrap: wrap;
}
:deep(.chip) {
  font-size: 12px;
  padding: 1px 8px;
  border-radius: 10px;
  color: #fff;
  font-variant-numeric: tabular-nums;
}
:deep(.chip.IN) {
  background: #0c8a5a;
}
:deep(.chip.OUT) {
  background: #2f6fd6;
}
.schedule {
  padding: 12px 0;
  border-bottom: 1px solid var(--border);
}
.schedule.clinic {
  border-left: 3px dashed #f59e0b;
  padding-left: 8px;
}
.schedule:last-child {
  border-bottom: none;
}
.schedule ul {
  list-style: none;
  margin: 6px 0 0;
  padding: 0;
  display: grid;
  gap: 3px;
}
.schedule li {
  display: flex;
  gap: 8px;
  align-items: center;
  font-size: 13px;
}
.empty {
  margin: 20px 0;
  text-align: center;
  font-size: 13px;
}
.empty-state {
  text-align: center;
  padding: 48px 16px;
}
.seg {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
.legend {
  display: flex;
  gap: 14px;
  margin-bottom: 8px;
}
.legend span {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}
.dot {
  width: 10px;
  height: 10px;
  border-radius: 3px;
  display: inline-block;
}
.dot.IN,
.io.IN {
  background: #0c8a5a;
}
.dot.OUT,
.io.OUT {
  background: #2f6fd6;
}
.dot.off {
  background: rgba(124, 116, 255, 0.18);
  border: 1px solid #7c74ff;
}
.month + .month {
  margin-top: 18px;
}
.month h4 {
  margin: 0 0 6px;
  font-size: 14px;
}
.cal-head,
.cal-week {
  display: grid;
  grid-template-columns: repeat(7, minmax(0, 1fr));
}
.cal-head span {
  text-align: center;
  font-size: 12px;
  color: var(--text-2);
  padding: 4px 0;
}
.cal-body {
  border-top: 1px solid var(--border);
  border-left: 1px solid var(--border);
}
.cell {
  min-height: 92px;
  padding: 4px 5px;
  border-right: 1px solid var(--border);
  border-bottom: 1px solid var(--border);
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 0;
}
.cell.out {
  background: var(--surface-2);
}
.cell.dim:not(.out) {
  opacity: 0.4;
}
.cell.off {
  background: rgba(124, 116, 255, 0.08);
}
.cell.today .cell-day {
  background: #3987e5;
  color: #fff;
  border-radius: 10px;
  padding: 0 6px;
  align-self: flex-start;
}
.cell-day {
  font-size: 12px;
  font-weight: 600;
}
.cal-lesson {
  display: flex;
  align-items: center;
  gap: 4px;
  min-width: 0;
  font-size: 11.5px;
}
.cal-lesson.canceled .cal-cls {
  text-decoration: line-through;
  color: var(--text-2);
}
.cal-cls {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.cal-io {
  display: flex;
  gap: 3px;
  flex-wrap: wrap;
  margin-top: auto;
}
.io {
  font-size: 11px;
  padding: 0 5px;
  border-radius: 8px;
  color: #fff;
}
.sun {
  color: var(--critical, #e66767);
}
.sat {
  color: #2f6fd6;
}
@media (max-width: 700px) {
  .cell {
    min-height: 64px;
    padding: 2px;
  }
  .cal-cls {
    display: none;
  }
}
@media (max-width: 1100px) {
  .layout {
    grid-template-columns: 1fr;
  }
}
.cal-lesson.clinic .cal-cls {
  color: #b45309;
}
</style>

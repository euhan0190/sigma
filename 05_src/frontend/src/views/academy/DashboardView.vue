<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import VueApexCharts from '@/components/apex'
import { NButton, NEmpty, NSkeleton, NTooltip } from 'naive-ui'
import {
  ArrowUpRight,
  Banknote,
  CalendarCheck,
  CircleAlert,
  Clock,
  CreditCard,
  DoorOpen,
  Megaphone,
  Send,
  Settings2,
  Sparkles,
  TriangleAlert,
  UserPlus,
  Users,
  Wallet,
  Zap,
} from '@lucide/vue'
import StatCard from '@/components/StatCard.vue'
import ChartCard from '@/components/ChartCard.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import DashboardLessonBoard from './DashboardLessonBoard.vue'
import CountUp from '@/components/CountUp.vue'
import { getDashboard, type DashboardData } from '@/api/academy'
import { DEFAULT_SHORTCUTS, getDashboardShortcuts, resolveShortcuts, type ResolvedShortcut } from '@/api/shortcuts'
import { academy } from '@/api/mock/db'
import { useAppStore } from '@/stores/app'
import { useChartBase } from '@/composables/useChart'
import { status as statusColor } from '@/theme/palette'
import { dayjs, fromNow, num, percent, wonCompact } from '@/utils/format'
import { ATTENDANCE } from '@/utils/labels'

const router = useRouter()
const data = ref<DashboardData | null>(null)
// 설정을 불러오기 전·실패 시에는 기본 바로가기를 보여 준다
const shortcuts = ref<ResolvedShortcut[]>(resolveShortcuts({ configured: false, shortcuts: DEFAULT_SHORTCUTS.map((code) => ({ code, label: null })) }))
getDashboardShortcuts()
  .then((s) => (shortcuts.value = resolveShortcuts(s)))
  .catch(() => undefined)
const clock = ref(dayjs())
let timer = 0

async function load() {
  data.value = await getDashboard()
}
onMounted(() => {
  load()
  timer = window.setInterval(() => (clock.value = dayjs()), 1000 * 30)
})
onBeforeUnmount(() => clearInterval(timer))

const greeting = computed(() => {
  const h = clock.value.hour()
  if (h < 6) return '늦은 시간까지 수고 많으세요'
  if (h < 12) return '좋은 아침이에요'
  if (h < 18) return '좋은 오후예요'
  return '오늘도 수고 많으셨어요'
})

const { base, colors, mode } = useChartBase()
const SUBJECT_SLOT: Record<string, number> = { 수학: 0, 영어: 1, 국어: 2, 과학: 3 }
const subjectColor = (subject: string) => colors.value[SUBJECT_SLOT[subject] ?? 6]!

// ---- KPI
const months = computed(() => data.value?.monthlyStudents.map((m) => `${Number(m.month.slice(5))}월`) ?? [])

// ---- 오늘 출결 (부분-전체, 6개 이하 → 도넛)
const ATT_KEYS = ['PRESENT', 'LATE', 'EARLY_LEAVE', 'ABSENT', 'EXCUSED', 'UNCHECKED'] as const
const attColors = computed(() => [statusColor.good, statusColor.warning, statusColor.serious, statusColor.critical, '#7f88a3', mode.value === 'dark' ? '#2a3550' : '#dfe3ec'])
const attSeries = computed(() => ATT_KEYS.map((k) => data.value?.attendanceToday[k] ?? 0))
const attTable = computed(() => [['상태', '인원'], ...ATT_KEYS.map((k, i) => [ATTENDANCE[k].label, attSeries.value[i] ?? 0])])
const attTotal = computed(() => attSeries.value.reduce((a, b) => a + b, 0))
const attOptions = computed(() =>
  base({
    chart: { type: 'donut', height: 230 },
    labels: ATT_KEYS.map((k) => ATTENDANCE[k].label),
    colors: attColors.value,
    stroke: { width: 2, colors: [mode.value === 'dark' ? '#121a2e' : '#ffffff'] },
    legend: { show: false },
    plotOptions: { pie: { expandOnClick: false, donut: { size: '74%', labels: { show: false } } } },
    tooltip: { y: { formatter: (v: number) => `${v}명` } },
  }),
)

// ---- 재원생 변동 (신규·퇴원, 같은 단위)
const studentOptions = computed(() =>
  base({
    chart: { type: 'bar', height: 240 },
    plotOptions: { bar: { columnWidth: '52%', borderRadius: 4, borderRadiusApplication: 'end' } },
    stroke: { show: true, width: 2, colors: ['transparent'] },
    xaxis: { categories: months.value },
    yaxis: { labels: { formatter: (v: number) => `${Math.round(v)}` } },
    tooltip: { shared: true, intersect: false, y: { formatter: (v: number) => `${v}명` } },
    legend: { position: 'top', horizontalAlign: 'right' },
  }),
)
const studentSeries = computed(() => [
  { name: '신규 등록', data: data.value?.monthlyStudents.map((m) => m.joined) ?? [] },
  { name: '퇴원', data: data.value?.monthlyStudents.map((m) => m.left) ?? [] },
])
const studentTable = computed(() => [['월', '재원생', '신규', '퇴원'], ...(data.value?.monthlyStudents.map((m) => [m.month, m.enrolled, m.joined, m.left]) ?? [])])

// ---- 오늘 수업
const lessonSummary = computed(() => {
  const list = data.value?.todayLessons ?? []
  return { total: list.length, ongoing: list.filter((l) => l.state === 'ONGOING').length, done: list.filter((l) => l.state === 'DONE').length }
})
const dayProgress = computed(() => {
  const list = data.value?.todayLessons ?? []
  if (!list.length) return 0
  const toMin = (t: string) => Number(t.slice(0, 2)) * 60 + Number(t.slice(3))
  const start = toMin(list[0]!.startTime)
  const end = Math.max(...list.map((l) => toMin(l.endTime)))
  const nowMin = clock.value.hour() * 60 + clock.value.minute()
  return Math.min(100, Math.max(0, ((nowMin - start) / (end - start)) * 100))
})

const activityIcon = { PAYMENT: CreditCard, STUDENT: UserPlus, CONSULT: Megaphone, ATTENDANCE: TriangleAlert, MESSAGE: Send }
// 인사말: 로그인한 직원 이름과 역할 (예시 모드는 예시 원장)
const appStore = useAppStore()
const ROLE_TITLE: Record<string, string> = { OWNER: '원장님', MANAGER: '실장님', STAFF: '선생님', TEACHER: '선생님' }
const userName = computed(() => appStore.me?.member?.displayName ?? academy.owner)
const userTitle = computed(() => ROLE_TITLE[appStore.me?.member?.roleCode ?? 'OWNER'] ?? '님')
</script>

<template>
  <div class="page">
    <!-- 히어로 -->
    <section class="hero rise">
      <div class="mesh" aria-hidden="true"><span /><span /><span /></div>
      <div class="hero-main">
        <div class="eyebrow"><Sparkles :size="14" /> {{ clock.format('YYYY년 M월 D일 dddd · A h:mm') }}</div>
        <h1>{{ greeting }}, {{ userName }} {{ userTitle }}</h1>
        <p v-if="data">
          오늘 수업 <b>{{ lessonSummary.total }}개</b> 중 <b>{{ lessonSummary.ongoing }}개</b> 진행 중이고, 상담 예약
          <b>{{ data.upcomingConsults.filter((c) => dayjs(c.scheduledAt).isSame(clock, 'day')).length }}건</b>, 미납 보호자
          <b>{{ data.unpaidCount }}명</b>이 있어요.
        </p>
        <!-- 바로가기: 학원 설정 > 대시보드 바로가기에서 정한 순서대로 (첫 번째는 강조) -->
        <div v-if="shortcuts.length" class="quick">
          <template v-for="(sc, i) in shortcuts" :key="sc.code">
            <NButton v-if="i === 0" type="primary" round @click="router.push(sc.to)"><template #icon><component :is="sc.icon" :size="16" /></template>{{ sc.label }}</NButton>
            <NButton v-else round color="rgba(255,255,255,0.16)" text-color="#ffffff" @click="router.push(sc.to)"><template #icon><component :is="sc.icon" :size="16" /></template>{{ sc.label }}</NButton>
          </template>
          <NTooltip>
            <template #trigger>
              <NButton circle quaternary class="edit-shortcuts" aria-label="바로가기 편집" @click="router.push({ path: '/settings', query: { tab: 'shortcuts' } })"><template #icon><Settings2 :size="16" /></template></NButton>
            </template>
            바로가기 편집 (학원 설정)
          </NTooltip>
        </div>
      </div>
      <div class="hero-side" v-if="data">
        <div class="ring" :style="{ '--p': dayProgress }">
          <div class="ring-inner">
            <strong><CountUp :value="dayProgress" :decimals="0" />%</strong>
            <span>오늘 수업 진행</span>
          </div>
        </div>
        <div class="hero-stats">
          <div><span>완료</span><b>{{ lessonSummary.done }}</b></div>
          <div><span>진행 중</span><b>{{ lessonSummary.ongoing }}</b></div>
          <div><span>예정</span><b>{{ lessonSummary.total - lessonSummary.done - lessonSummary.ongoing }}</b></div>
        </div>
      </div>
    </section>

    <!-- KPI -->
    <div v-if="data" class="grid grid-4 kpis">
      <StatCard
        label="재원생"
        :value="data.enrolled"
        unit="명"
        :icon="Users"
        accent="#7c74ff"
        :delta="`${data.enrolledDelta >= 0 ? '+' : ''}${data.enrolledDelta}명`"
        :delta-tone="data.enrolledDelta >= 0 ? 'good' : 'bad'"
        hint="이번 달 순증"
        :trend="data.enrolledTrend"
        :trend-labels="months"
        trend-name="재원생"
      />
      <StatCard
        label="오늘 출석률"
        :value="data.attendanceRateToday"
        :decimals="1"
        unit="%"
        :icon="CalendarCheck"
        accent="#22d3ee"
        :delta="`결석 ${data.attendanceToday.ABSENT}명`"
        :delta-tone="data.attendanceToday.ABSENT > 3 ? 'bad' : 'neutral'"
        :hint="`미체크 ${data.attendanceToday.UNCHECKED}명`"
        :trend="data.attendanceRateTrend"
        trend-name="출석률(%)"
        :series-slot="2"
      />
      <StatCard
        label="이번 달 수납률"
        :value="data.collectionRate"
        :decimals="1"
        unit="%"
        :icon="Wallet"
        accent="#3987e5"
        :hint="`${wonCompact(data.paidThisMonth)} / ${wonCompact(data.billedThisMonth)}원`"
        :trend="data.collectionTrend"
        trend-name="수납률(%)"
      >
        <div class="progress"><div :style="{ width: `${data.collectionRate}%` }" /></div>
      </StatCard>
      <StatCard
        label="미납 금액"
        :value="data.unpaidAmount"
        :format="(v: number) => wonCompact(v)"
        unit="원"
        :icon="Banknote"
        accent="#e66767"
        :delta="`${data.unpaidCount}명`"
        delta-tone="bad"
        :hint="`30일 이상 ${data.overdueLongCount}명`"
      >
        <div class="unpaid-foot">
          <StatusBadge v-if="data.overdueLongCount" tone="critical" :label="`장기 미납 ${data.overdueLongCount}명`" />
          <NButton text type="primary" size="small" @click="router.push('/billing/collect?tab=overdue')">미납 관리 <ArrowUpRight :size="14" /></NButton>
        </div>
      </StatCard>
    </div>
    <div v-else class="grid grid-4 kpis">
      <div v-for="i in 4" :key="i" class="card"><NSkeleton text :repeat="3" /></div>
    </div>

    <!-- 시간대별 수업·출석 현황 (날짜 이동 가능) -->
    <DashboardLessonBoard v-if="data" />

    <!-- 오늘 수업 + 재원생 변동 + 충원율 -->
    <div v-if="data" class="grid grid-3">
      <section class="card rise lessons">
        <div class="card-head">
          <div>
            <h3 class="card-title">오늘의 수업</h3>
            <div class="card-sub">{{ clock.format('M월 D일 dddd') }} · {{ lessonSummary.total }}개 수업</div>
          </div>
          <NButton size="small" secondary round @click="router.push('/timetable')">시간표</NButton>
        </div>
        <NEmpty v-if="!data.todayLessons.length" description="오늘은 수업이 없어요" />
        <ol class="timeline">
          <li v-for="l in data.todayLessons" :key="l.id" :class="l.state">
            <div class="time">
              <b>{{ l.startTime }}</b>
              <span>{{ l.endTime }}</span>
            </div>
            <div class="bar" :style="{ background: subjectColor(l.subject) }" />
            <div class="body">
              <div class="between">
                <strong>{{ l.className }}</strong>
                <span v-if="l.state === 'ONGOING'" class="live"><span class="dot pulse" />진행 중</span>
                <StatusBadge v-else-if="l.state === 'DONE'" :tone="l.checked >= l.enrolled ? 'good' : 'warning'" :label="l.checked >= l.enrolled ? '출결 완료' : `출결 ${l.checked}/${l.enrolled}`" />
                <span v-else class="muted small">예정</span>
              </div>
              <div class="meta muted">
                {{ l.teacher }} · {{ l.room }} · {{ l.enrolled }}명
                <NTooltip v-if="l.conflict">
                  <template #trigger><span class="conflict"><TriangleAlert :size="13" /> 충돌</span></template>
                  같은 시간에 강의실 또는 강사가 겹치는 수업이 있습니다.
                </NTooltip>
              </div>
              <div v-if="l.state === 'ONGOING'" class="mini-progress">
                <div :style="{ width: `${(l.checked / Math.max(1, l.enrolled)) * 100}%` }" />
              </div>
            </div>
          </li>
        </ol>
      </section>

      <ChartCard title="재원생 변동" subtitle="최근 6개월 신규 등록과 퇴원" :table="studentTable">
        <VueApexCharts type="bar" height="240" :options="studentOptions" :series="studentSeries" />
        <div class="mini-stats">
          <div><span class="muted">현재 재원생</span><b>{{ num(data.enrolled) }}명</b></div>
          <div><span class="muted">6개월 신규</span><b>{{ num(data.monthlyStudents.reduce((s, m) => s + m.joined, 0)) }}명</b></div>
          <div><span class="muted">6개월 퇴원</span><b>{{ num(data.monthlyStudents.reduce((s, m) => s + m.left, 0)) }}명</b></div>
        </div>
      </ChartCard>

      <ChartCard title="반별 충원율" subtitle="정원 대비 현재 수강생" :table="[['반', '수강생', '정원', '충원율'], ...data.classFill.map((c) => [c.name, c.enrolled, c.capacity, percent(c.rate, 0)])]">
        <ul class="fill-list">
          <li v-for="c in data.classFill.slice(0, 8)" :key="c.id">
            <div class="between">
              <span class="fill-name"><span class="dot" :style="{ background: subjectColor(c.subject) }" />{{ c.name }}</span>
              <span class="num small"><b>{{ c.enrolled }}</b><span class="muted">/{{ c.capacity }}</span></span>
            </div>
            <div class="fill-track">
              <div class="fill-bar" :style="{ width: `${Math.min(100, c.rate)}%`, background: subjectColor(c.subject) }" />
            </div>
            <StatusBadge v-if="c.rate >= 100" tone="critical" label="정원 마감" class="fill-tag" />
            <StatusBadge v-else-if="c.rate >= 90" tone="warning" label="마감 임박" class="fill-tag" />
          </li>
        </ul>
        <div class="legend-inline muted">
          <span v-for="s in ['수학', '영어', '국어', '과학']" :key="s"><span class="dot" :style="{ background: subjectColor(s) }" />{{ s }}</span>
        </div>
      </ChartCard>
    </div>

    <!-- 오늘 출결·상담·활동 -->
    <div v-if="data" class="grid grid-3">
      <ChartCard title="오늘 출결 현황" :subtitle="`체크 대상 ${num(attTotal)}명 (시작된 수업 기준)`" :table="attTable">
        <div class="donut">
          <VueApexCharts type="donut" height="230" :options="attOptions" :series="attSeries" />
          <div class="donut-center">
            <strong>{{ percent(data.attendanceRateToday) }}</strong>
            <span>출석률</span>
          </div>
        </div>
        <ul class="att-legend">
          <li v-for="(k, i) in ATT_KEYS" :key="k">
            <span class="dot" :style="{ background: attColors[i] }" />
            <span>{{ ATTENDANCE[k].label }}</span>
            <b class="num">{{ attSeries[i] }}</b>
          </li>
        </ul>
      </ChartCard>
      <section class="card rise">
        <div class="card-head">
          <div>
            <h3 class="card-title">다가오는 상담</h3>
            <div class="card-sub">예약된 상담 {{ data.upcomingConsults.length }}건</div>
          </div>
          <NButton size="small" secondary round @click="router.push('/consultations')">상담 보드</NButton>
        </div>
        <NEmpty v-if="!data.upcomingConsults.length" description="예정된 상담이 없어요" />
        <div v-for="c in data.upcomingConsults" :key="c.id" class="list-row">
          <div class="date-chip" :class="{ today: dayjs(c.scheduledAt).isSame(clock, 'day') }">
            <small>{{ dayjs(c.scheduledAt).format('M/D') }}</small>
            <b>{{ dayjs(c.scheduledAt).format('HH:mm') }}</b>
          </div>
          <div class="grow">
            <strong>{{ c.studentName }}</strong> <span class="muted small">{{ c.grade }} · {{ c.school }}</span>
            <div class="muted small">{{ c.interest }} · {{ c.source }} · 담당 {{ c.assignee }}</div>
          </div>
        </div>
      </section>


      <section class="card rise">
        <div class="card-head">
          <div>
            <h3 class="card-title">최근 활동</h3>
            <div class="card-sub">학원에서 방금 일어난 일</div>
          </div>
          <span class="live small"><Zap :size="13" /> 실시간</span>
        </div>
        <ul class="feed">
          <li v-for="a in data.activities" :key="a.id">
            <span class="feed-icon" :class="a.kind"><component :is="activityIcon[a.kind]" :size="14" /></span>
            <div class="grow">
              <div class="small">{{ a.text }}</div>
              <div class="muted tiny"><Clock :size="11" /> {{ fromNow(a.at) }}</div>
            </div>
          </li>
        </ul>
        <div class="points">
          <DoorOpen :size="14" /> 메시지 포인트 <b>{{ num(data.messagePoints) }}P</b>
          <CircleAlert v-if="data.messagePoints < 1000" :size="14" class="warn" />
        </div>
      </section>
    </div>
  </div>
</template>

<style scoped>
/* ---------- 히어로 ---------- */
.hero {
  position: relative;
  overflow: hidden;
  border-radius: 24px;
  padding: 28px 32px;
  display: flex;
  justify-content: space-between;
  gap: 24px;
  margin-bottom: 18px;
  color: #fff;
  /* 색상 테마(학원 설정 > UI 관리)의 대표색·보조색을 따른다 */
  background: linear-gradient(
    120deg,
    color-mix(in srgb, var(--brand) 55%, #000) 0%,
    color-mix(in srgb, var(--brand) 85%, #000) 38%,
    color-mix(in srgb, var(--brand) 50%, var(--brand-2)) 70%,
    color-mix(in srgb, var(--brand-2) 85%, #000) 100%
  );
  box-shadow: 0 30px 60px -30px color-mix(in srgb, var(--brand) 70%, transparent);
}
.mesh {
  position: absolute;
  inset: 0;
  overflow: hidden;
  pointer-events: none;
}
.mesh span {
  position: absolute;
  border-radius: 50%;
  filter: blur(50px);
  opacity: 0.55;
  animation: drift 14s ease-in-out infinite alternate;
}
.mesh span:nth-child(1) {
  width: 320px;
  height: 320px;
  background: color-mix(in srgb, var(--brand) 70%, #fff);
  top: -140px;
  left: 30%;
}
.mesh span:nth-child(2) {
  width: 260px;
  height: 260px;
  background: var(--brand-2);
  bottom: -150px;
  right: 18%;
  animation-delay: -4s;
}
.mesh span:nth-child(3) {
  width: 200px;
  height: 200px;
  background: color-mix(in srgb, var(--brand) 50%, var(--brand-2));
  top: 10%;
  right: -60px;
  opacity: 0.35;
  animation-delay: -8s;
}
@keyframes drift {
  to {
    transform: translate(40px, 20px) scale(1.15);
  }
}
.hero-main,
.hero-side {
  position: relative;
  z-index: 1;
}
.eyebrow {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
  padding: 5px 12px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.16);
  backdrop-filter: blur(6px);
}
.hero h1 {
  margin: 14px 0 8px;
  font-size: 28px;
  font-weight: 800;
  letter-spacing: -0.03em;
}
.hero p {
  margin: 0;
  opacity: 0.92;
  font-size: 14.5px;
  line-height: 1.6;
}
.hero p b {
  color: #fff;
  font-weight: 800;
}
.quick {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 18px;
}
.edit-shortcuts {
  color: rgba(255, 255, 255, 0.75);
}
.hero-side {
  display: flex;
  align-items: center;
  gap: 20px;
}
.ring {
  --p: 0;
  width: 132px;
  height: 132px;
  border-radius: 50%;
  display: grid;
  place-items: center;
  background: conic-gradient(#fff calc(var(--p) * 1%), rgba(255, 255, 255, 0.18) 0);
  box-shadow: 0 0 40px rgba(255, 255, 255, 0.25);
}
.ring-inner {
  width: 108px;
  height: 108px;
  border-radius: 50%;
  background: rgba(20, 22, 80, 0.55);
  backdrop-filter: blur(8px);
  display: grid;
  place-items: center;
  align-content: center;
  text-align: center;
}
.ring-inner strong {
  font-size: 26px;
  font-weight: 800;
}
.ring-inner span {
  font-size: 11.5px;
  opacity: 0.8;
}
.hero-stats {
  display: grid;
  gap: 8px;
}
.hero-stats div {
  display: flex;
  justify-content: space-between;
  gap: 18px;
  padding: 7px 12px;
  border-radius: 10px;
  background: rgba(255, 255, 255, 0.12);
  font-size: 12.5px;
}
.hero-stats b {
  font-size: 15px;
}
@media (max-width: 1100px) {
  .hero {
    flex-direction: column;
  }
}

/* ---------- 공통 ---------- */
.kpis {
  margin-bottom: 18px;
}
.grid + .grid {
  margin-top: 18px;
}
.grow {
  flex: 1;
  min-width: 0;
}
.small {
  font-size: 12.5px;
}
.tiny {
  font-size: 11.5px;
  display: inline-flex;
  align-items: center;
  gap: 3px;
}
.link {
  cursor: pointer;
}
.link:hover {
  color: var(--brand);
}
.progress {
  height: 6px;
  border-radius: 6px;
  background: var(--surface-2);
  overflow: hidden;
  margin-top: 10px;
}
.progress div {
  height: 100%;
  border-radius: 6px;
  background: var(--brand-grad);
  transition: width 1.2s cubic-bezier(0.2, 0.7, 0.2, 1);
}
.unpaid-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 14px;
}

/* ---------- 도넛 ---------- */
.donut {
  position: relative;
}
.donut-center {
  position: absolute;
  inset: 0;
  display: grid;
  place-items: center;
  align-content: center;
  pointer-events: none;
}
.donut-center strong {
  font-size: 26px;
  font-weight: 800;
}
.donut-center span {
  font-size: 12px;
  color: var(--text-3);
}
.att-legend {
  list-style: none;
  padding: 0;
  margin: 8px 0 0;
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 6px 14px;
}
.att-legend li {
  display: flex;
  align-items: center;
  gap: 7px;
  font-size: 12.5px;
  color: var(--text-2);
}
.att-legend b {
  margin-left: auto;
  color: var(--text-1);
}

/* ---------- 수업 타임라인 ---------- */
.lessons {
  max-height: 560px;
  display: flex;
  flex-direction: column;
}
.timeline {
  list-style: none;
  margin: 0;
  padding: 0 4px 0 0;
  overflow-y: auto;
}
.timeline li {
  display: grid;
  grid-template-columns: 48px 4px 1fr;
  gap: 12px;
  padding: 10px 0;
  border-bottom: 1px solid var(--border);
}
.timeline li:last-child {
  border-bottom: none;
}
.timeline li.DONE {
  opacity: 0.62;
}
.timeline li.ONGOING .body {
  background: color-mix(in srgb, var(--brand) 9%, transparent);
  border-radius: 10px;
  padding: 6px 8px;
  margin: -6px 0;
}
.time {
  display: flex;
  flex-direction: column;
  font-variant-numeric: tabular-nums;
}
.time b {
  font-size: 13px;
}
.time span {
  font-size: 11.5px;
  color: var(--text-3);
}
.bar {
  border-radius: 4px;
}
.body strong {
  font-size: 13.5px;
}
.meta {
  font-size: 12px;
  margin-top: 2px;
  display: flex;
  align-items: center;
  gap: 6px;
}
.conflict {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  color: var(--warning);
  font-weight: 700;
}
.live {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--good-text);
  font-weight: 700;
  font-size: 12px;
}
.live .dot {
  background: var(--good);
  color: var(--good);
}
.mini-progress {
  height: 4px;
  border-radius: 4px;
  background: var(--surface-2);
  margin-top: 6px;
  overflow: hidden;
}
.mini-progress div {
  height: 100%;
  background: var(--good);
  border-radius: 4px;
}

/* ---------- 재원생 ---------- */
.mini-stats {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 8px;
  margin-top: 6px;
}
.mini-stats div {
  display: flex;
  flex-direction: column;
  padding: 10px 12px;
  border-radius: 12px;
  background: var(--surface-2);
  font-size: 12px;
}
.mini-stats b {
  font-size: 16px;
  margin-top: 2px;
}

/* ---------- 충원율 ---------- */
.fill-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: grid;
  gap: 12px;
}
.fill-list li {
  position: relative;
}
.fill-name {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  font-size: 13px;
  font-weight: 600;
}
.fill-track {
  height: 8px;
  border-radius: 8px;
  background: var(--surface-2);
  margin-top: 6px;
  overflow: hidden;
}
.fill-bar {
  height: 100%;
  border-radius: 8px;
  animation: grow 1.1s cubic-bezier(0.2, 0.7, 0.2, 1) both;
  transform-origin: left;
}
@keyframes grow {
  from {
    transform: scaleX(0);
  }
}
.fill-tag {
  position: absolute;
  right: 52px;
  top: -2px;
  transform: scale(0.88);
  transform-origin: right;
}
.legend-inline {
  display: flex;
  gap: 14px;
  font-size: 12px;
  margin-top: 14px;
}
.legend-inline span {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

/* ---------- 리스트 ---------- */
.date-chip {
  width: 52px;
  padding: 6px 0;
  text-align: center;
  border-radius: 12px;
  background: var(--surface-2);
  display: flex;
  flex-direction: column;
  line-height: 1.2;
}
.date-chip small {
  font-size: 11px;
  color: var(--text-3);
}
.date-chip b {
  font-size: 13px;
}
.date-chip.today {
  background: var(--brand-grad);
  color: #fff;
}
.date-chip.today small {
  color: rgba(255, 255, 255, 0.85);
}
.feed {
  list-style: none;
  padding: 0;
  margin: 0;
  display: grid;
  gap: 12px;
}
.feed li {
  display: flex;
  gap: 10px;
  align-items: flex-start;
}
.feed-icon {
  width: 28px;
  height: 28px;
  border-radius: 9px;
  display: grid;
  place-items: center;
  flex: none;
  background: var(--surface-2);
  color: var(--text-2);
}
.feed-icon.PAYMENT {
  color: var(--good-text);
}
.feed-icon.ATTENDANCE {
  color: var(--warning);
}
.feed-icon.STUDENT,
.feed-icon.MESSAGE {
  color: var(--brand);
}
.points {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-top: 16px;
  padding-top: 12px;
  border-top: 1px solid var(--border);
  font-size: 12.5px;
  color: var(--text-2);
}
.warn {
  color: var(--warning);
}
</style>

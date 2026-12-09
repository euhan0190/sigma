<script setup lang="ts">
import { computed, h, ref, watch } from 'vue'
import { RouterLink, useRouter } from 'vue-router'
import { NButton, NDataTable, NDrawer, NDrawerContent, NEmpty, NSpin, type DataTableColumns } from 'naive-ui'
import { CalendarCheck, Clock, DoorOpen, UserRound, Users } from '@lucide/vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { getClassRoster, getLessonAttendance, type LessonView } from '@/api/academy'
import type { AttendanceStatus } from '@/api/types'
import { ATTENDANCE } from '@/utils/labels'
import { date, dayjs, percent } from '@/utils/format'

/**
 * 시간표에서 수업을 누르면 그 회차에 수업받는 학생 정보를 보여 준다.
 * 회차 출결 명단(이번 수업 출결·메모·누적 출석률)과 반 명단(학교·수강 시작일)을 합친다.
 */
const show = defineModel<boolean>('show', { required: true })
const props = defineProps<{ lesson: LessonView | null }>()
const router = useRouter()

interface Row {
  id: string
  name: string
  grade: string
  schoolName: string
  startDate: string | null
  status: AttendanceStatus | null
  memo: string
  rate: number
}
const rows = ref<Row[]>([])
const loading = ref(false)
const error = ref<string | null>(null)

watch(
  () => [show.value, props.lesson?.id],
  async () => {
    const l = props.lesson
    if (!show.value || !l) return
    loading.value = true
    error.value = null
    rows.value = []
    try {
      const [sheet, roster] = await Promise.all([getLessonAttendance(l.id), l.classGroupId ? getClassRoster(l.classGroupId) : Promise.resolve([])])
      const byId = new Map(roster.map((r) => [r.id, r]))
      rows.value = sheet
        .map((s) => {
          const r = byId.get(s.studentId)
          return { id: s.studentId, name: s.name, grade: s.grade, schoolName: r?.schoolName ?? '', startDate: r?.startDate ?? null, status: s.status, memo: s.memo, rate: s.rate || r?.attendanceRate || 0 }
        })
        .sort((a, b) => a.name.localeCompare(b.name, 'ko'))
    } catch (e) {
      error.value = e instanceof Error ? e.message : '학생 명단을 불러오지 못했습니다.'
    } finally {
      loading.value = false
    }
  },
  { immediate: true },
)

const STATE = { DONE: { tone: 'neutral', label: '종료' }, ONGOING: { tone: 'good', label: '진행 중' }, UPCOMING: { tone: 'info', label: '예정' }, CANCELED: { tone: 'critical', label: '휴강' } } as const
const summary = computed(() => {
  const checked = rows.value.filter((r) => r.status)
  const count = (s: AttendanceStatus) => checked.filter((r) => r.status === s).length
  return { total: rows.value.length, checked: checked.length, present: count('PRESENT') + count('LATE') + count('EARLY_LEAVE'), absent: count('ABSENT') + count('EXCUSED') }
})

const columns: DataTableColumns<Row> = [
  {
    title: '이름',
    key: 'name',
    render: (r) => h(RouterLink, { to: `/students/${r.id}`, class: 'name-link', onClick: () => (show.value = false) }, () => r.name),
  },
  { title: '학년', key: 'grade', width: 64 },
  { title: '학교', key: 'schoolName', render: (r) => r.schoolName || '-' },
  {
    title: '이번 수업',
    key: 'status',
    width: 96,
    render: (r) =>
      r.status
        ? h(StatusBadge, { tone: ATTENDANCE[r.status].tone, label: ATTENDANCE[r.status].label })
        : h('span', { class: 'muted small' }, props.lesson?.state === 'UPCOMING' ? '예정' : '미체크'),
  },
  { title: '출석률', key: 'rate', width: 76, align: 'right', render: (r) => (r.rate ? percent(r.rate, 0) : '-') },
  { title: '수강 시작', key: 'startDate', width: 96, render: (r) => (r.startDate ? date(r.startDate, 'YY.MM.DD') : '-') },
  { title: '메모', key: 'memo', ellipsis: { tooltip: true }, render: (r) => r.memo || '' },
]
</script>

<template>
  <NDrawer v-model:show="show" :width="620" placement="right">
    <NDrawerContent v-if="lesson" closable>
      <template #header>
        <div class="head">
          <strong>{{ lesson.className }}</strong>
          <StatusBadge :tone="STATE[lesson.state].tone" :label="STATE[lesson.state].label" />
        </div>
      </template>
      <div class="meta">
        <span><Clock :size="14" /> {{ dayjs(lesson.date).format('M월 D일 (dd)') }} {{ lesson.startTime }}–{{ lesson.endTime }}</span>
        <span><UserRound :size="14" /> {{ lesson.teacher }} 강사</span>
        <span><DoorOpen :size="14" /> {{ lesson.room }}</span>
      </div>
      <div class="kpis">
        <div><span class="muted">수강 학생</span><b><Users :size="15" /> {{ summary.total }}명</b></div>
        <div><span class="muted">출결 체크</span><b>{{ summary.checked }} / {{ summary.total }}</b></div>
        <div><span class="muted">출석</span><b class="good">{{ summary.present }}</b></div>
        <div><span class="muted">결석</span><b :class="{ bad: summary.absent }">{{ summary.absent }}</b></div>
      </div>
      <NSpin :show="loading">
        <p v-if="error" class="error">{{ error }}</p>
        <NEmpty v-else-if="!loading && !rows.length" description="이 수업에 배정된 학생이 없습니다" />
        <NDataTable v-else size="small" :bordered="false" :columns="columns" :data="rows" :row-key="(r: Row) => r.id" />
      </NSpin>
      <template #footer>
        <NButton secondary @click="router.push('/classes')">반 관리</NButton>
        <NButton v-if="lesson.state !== 'CANCELED'" type="primary" style="margin-left: 8px" @click="router.push('/attendance')">
          <template #icon><CalendarCheck :size="15" /></template>출결 체크
        </NButton>
      </template>
    </NDrawerContent>
  </NDrawer>
</template>

<style scoped>
.head {
  display: flex;
  align-items: center;
  gap: 8px;
}
.meta {
  display: flex;
  flex-wrap: wrap;
  gap: 14px;
  font-size: 13px;
  color: var(--text-2);
}
.meta span {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
.kpis {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 8px;
  margin: 14px 0;
}
.kpis div {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 10px 12px;
  border: 1px solid var(--border);
  border-radius: 12px;
  font-size: 12px;
}
.kpis b {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 17px;
}
.good {
  color: var(--good-text);
}
.bad {
  color: var(--critical-text);
}
.error {
  color: var(--critical-text);
}
.small {
  font-size: 12px;
}
:deep(.name-link) {
  font-weight: 600;
  color: var(--brand);
}
</style>

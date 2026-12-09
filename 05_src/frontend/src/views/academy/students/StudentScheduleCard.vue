<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { NButton, NEmpty } from 'naive-ui'
import { ArrowUpRight, ChevronDown, ChevronUp } from '@lucide/vue'
import { getStudentSchedule, slotText, type ClassSchedule, type PersonalSchedule, type StudentScheduleDetail } from '@/api/studentSchedules'
import { useChartBase } from '@/composables/useChart'
import { dayjs } from '@/utils/format'

/**
 * 학생 상세 > 수업시간 (수업관리에서 지정한 개인 본수업·클리닉 + 반 시간표)
 *  - 지금 적용 중인 기간과 앞으로 적용될 기간을 위에, 지난 기간은 이력으로 아래에 접어 둔다
 *  - 기간은 적용 시작일 기준으로 묶는다 (신규 기입하면 이전 기간이 전날로 끝난다)
 */
const props = defineProps<{ studentId: string }>()
const router = useRouter()
const { colors } = useChartBase()
const data = ref<StudentScheduleDetail | null>(null)
const failed = ref(false)
const showHistory = ref(false)

watch(
  () => props.studentId,
  async (id) => {
    data.value = null
    showHistory.value = false
    try {
      data.value = await getStudentSchedule(id)
      failed.value = false
    } catch {
      failed.value = true
    }
  },
  { immediate: true },
)

interface Period {
  key: string
  from: string
  to: string | null
  lessons: PersonalSchedule[]
  clinics: PersonalSchedule[]
  state: 'CURRENT' | 'UPCOMING' | 'PAST'
}
const today = dayjs().format('YYYY-MM-DD')
const periods = computed<Period[]>(() => {
  const map = new Map<string, Period>()
  for (const r of data.value?.personal ?? []) {
    const key = `${r.validFrom}~${r.validTo ?? ''}`
    const state = r.validTo && r.validTo < today ? 'PAST' : r.validFrom > today ? 'UPCOMING' : 'CURRENT'
    const p = map.get(key) ?? { key, from: r.validFrom, to: r.validTo, lessons: [], clinics: [], state }
    ;(r.kind === 'CLINIC' ? p.clinics : p.lessons).push(r)
    map.set(key, p)
  }
  return [...map.values()].sort((a, b) => b.from.localeCompare(a.from))
})
const active = computed(() => periods.value.filter((p) => p.state !== 'PAST').reverse())
const past = computed(() => periods.value.filter((p) => p.state === 'PAST'))
/** 지금 수강 중인 반의 시간표 */
const classes = computed<ClassSchedule[]>(() => (data.value?.classes ?? []).filter((c) => !c.validTo || c.validTo >= today))
const classGroups = computed(() => {
  const map = new Map<string, ClassSchedule[]>()
  classes.value.forEach((c) => map.set(c.className, [...(map.get(c.className) ?? []), c]))
  return [...map.entries()]
})

const fmt = (d: string) => dayjs(d).format('YYYY.MM.DD')
const range = (p: Period) => `${fmt(p.from)} ~ ${p.to ? fmt(p.to) : ''}`
const STATE_LABEL = { CURRENT: '적용 중', UPCOMING: '예정', PAST: '' }
const mainColor = computed(() => colors.value[0])
const clinicColor = computed(() => colors.value[7])
const empty = computed(() => !periods.value.length && !classes.value.length)
</script>

<template>
  <section v-if="!failed" class="card rise sched" :style="{ '--main': mainColor, '--clinic': clinicColor }">
    <div class="head">
      <h3 class="card-title">수업시간</h3>
      <NButton text title="수업관리에서 지정·변경" @click="router.push('/student-schedules')">수업관리 <ArrowUpRight :size="14" /></NButton>
    </div>
    <NEmpty v-if="data && empty" description="지정된 수업시간이 없습니다" size="small" />

    <div v-for="p in active" :key="p.key" class="period" :class="p.state">
      <div class="period-head">
        <span class="range">{{ range(p) }}</span>
        <span class="state">{{ STATE_LABEL[p.state] }}</span>
      </div>
      <div v-if="p.lessons.length" class="row main"><span class="tag">본수업</span><span>{{ slotText(p.lessons) }}</span></div>
      <div v-if="p.clinics.length" class="row clinic"><span class="tag">클리닉</span><span>{{ slotText(p.clinics) }}</span></div>
    </div>

    <div v-for="[name, list] in classGroups" :key="name" class="period">
      <div class="row main"><span class="tag">{{ name }}</span><span>{{ slotText(list) }}</span></div>
    </div>

    <template v-if="past.length">
      <button type="button" class="history-toggle" @click="showHistory = !showHistory">
        이력 {{ past.length }}건
        <ChevronUp v-if="showHistory" :size="14" />
        <ChevronDown v-else :size="14" />
      </button>
      <div v-if="showHistory" class="history">
        <div v-for="p in past" :key="p.key" class="period PAST">
          <div class="period-head"><span class="range">{{ range(p) }}</span></div>
          <div v-if="p.lessons.length" class="row main"><span class="tag">본수업</span><span>{{ slotText(p.lessons) }}</span></div>
          <div v-if="p.clinics.length" class="row clinic"><span class="tag">클리닉</span><span>{{ slotText(p.clinics) }}</span></div>
        </div>
      </div>
    </template>
  </section>
</template>

<style scoped>
.head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 6px;
}
.head .card-title {
  margin: 0;
}
.period {
  padding: 8px 0;
  border-top: 1px solid var(--border);
}
.period:first-of-type {
  border-top: none;
}
.period-head {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  margin-bottom: 4px;
}
.range {
  font-variant-numeric: tabular-nums;
  color: var(--text-2);
}
.state {
  font-weight: 700;
  color: var(--good-text);
}
.period.UPCOMING .state {
  color: var(--brand);
}
.row {
  display: flex;
  align-items: baseline;
  gap: 8px;
  font-size: 13px;
  line-height: 1.6;
  font-variant-numeric: tabular-nums;
}
.tag {
  flex: none;
  font-size: 11.5px;
  font-weight: 700;
  padding: 0 7px;
  border-radius: 6px;
}
.row.main .tag {
  color: var(--main);
  background: color-mix(in srgb, var(--main) 13%, transparent);
}
.row.clinic .tag {
  color: var(--clinic);
  background: color-mix(in srgb, var(--clinic) 13%, transparent);
}
.history-toggle {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  margin-top: 6px;
  padding: 4px 0;
  border: none;
  background: none;
  color: var(--text-3);
  font: inherit;
  font-size: 12px;
  cursor: pointer;
}
.history .period {
  opacity: 0.75;
}
</style>

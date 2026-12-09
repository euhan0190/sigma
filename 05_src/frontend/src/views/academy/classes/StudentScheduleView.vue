<script setup lang="ts">
import { computed, h, onMounted, ref } from 'vue'
import { NButton, NDataTable, NDatePicker, NDrawer, NDrawerContent, NEmpty, NInput, NModal, NPopconfirm, NRadioButton, NRadioGroup, NSelect, NSpin, NTimePicker, useMessage, type DataTableColumns } from 'naive-ui'
import { CalendarClock, Pencil, Plus, Trash2, X } from '@lucide/vue'
import dayjs from 'dayjs'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import {
  DAY_LABEL,
  KIND_LABEL,
  applyStudentSchedule,
  deleteStudentSchedule,
  getStudentSchedule,
  listStudentSchedules,
  minutes,
  slotText,
  updateStudentSchedule,
  type PersonalSchedule,
  type ScheduleKind,
  type ScheduleSlot,
  type StudentScheduleDetail,
  type StudentScheduleRow,
} from '@/api/studentSchedules'

/**
 * 수업 관리 > 수업관리 (예전 이름: 수업시간관리). 학생마다 요일·시간을 '수업(본수업)'과 '클리닉'으로 바로 지정한다 (반을 만들 필요 없음).
 * 클리닉은 본수업 앞뒤에 붙는 개인 시간으로, 반 관리가 아니라 여기서만 관리한다.
 * 반에 배정된 학생은 반 시간표도 함께 보인다 (반 시간표는 반 관리에서 바꾼다).
 * 수업일이 바뀌면 '적용 시작일'부터 새 수업시간을 넣는다: 이전 수업시간은 전날까지로 정리되어 이력에 남는다.
 */
const message = useMessage()
const today = dayjs().format('YYYY-MM-DD')
const fmt = (d: string | null) => (d ? d.replaceAll('-', '.') : '')
const period = (from: string, to: string | null) => `${fmt(from)} ~ ${to ? fmt(to) : ''}`

// ---------------------------------------------------------------- 목록
const baseDate = ref<string>(today)
const rows = ref<StudentScheduleRow[]>([])
const loading = ref(false)
const keyword = ref('')
const filter = ref<'all' | 'personal' | 'clinic' | 'class' | 'none'>('all')

async function load() {
  loading.value = true
  try {
    rows.value = await listStudentSchedules(baseDate.value)
  } catch (e) {
    message.error(e instanceof Error ? e.message : '수업시간을 불러오지 못했습니다.')
  } finally {
    loading.value = false
  }
}
onMounted(load)

const counts = computed(() => ({
  all: rows.value.length,
  personal: rows.value.filter((r) => r.personal.length).length,
  clinic: rows.value.filter((r) => r.personal.some((p) => p.kind === 'CLINIC')).length,
  class: rows.value.filter((r) => r.classes.length).length,
  none: rows.value.filter((r) => !r.personal.length && !r.classes.length).length,
}))
const shown = computed(() => {
  const k = keyword.value.trim()
  return rows.value.filter((r) => {
    if (k && !r.name.includes(k) && !(r.schoolName ?? '').includes(k) && !r.studentNo.includes(k)) return false
    if (filter.value === 'personal') return r.personal.length > 0
    if (filter.value === 'clinic') return r.personal.some((p) => p.kind === 'CLINIC')
    if (filter.value === 'class') return r.classes.length > 0
    if (filter.value === 'none') return !r.personal.length && !r.classes.length
    return true
  })
})
function personalCell(r: StudentScheduleRow, kind: ScheduleKind) {
  const list = r.personal.filter((p) => p.kind === kind)
  if (!list.length) return h('span', { class: 'muted' }, '-')
  const ranges = [...new Set(list.map((p) => period(p.validFrom, p.validTo)))]
  return h('div', { class: ['cell', kind === 'CLINIC' ? 'clinic-text' : ''] }, [h('span', slotText(list)), h('span', { class: 'muted small' }, ranges.join(', '))])
}
const weeklyHours = (r: StudentScheduleRow) => [...r.personal, ...r.classes].reduce((sum, s) => sum + minutes(s), 0) / 60

const columns: DataTableColumns<StudentScheduleRow> = [
  {
    title: '학생',
    key: 'name',
    width: 170,
    sorter: (a, b) => a.name.localeCompare(b.name, 'ko'),
    render: (r) => h('div', { class: 'who' }, [h('strong', r.name), h('span', { class: 'muted small' }, [r.grade, r.schoolName].filter(Boolean).join(' · ') || r.studentNo)]),
  },
  {
    title: '수업',
    key: 'personal',
    render: (r) => personalCell(r, 'LESSON'),
  },
  {
    title: '클리닉',
    key: 'clinic',
    render: (r) => personalCell(r, 'CLINIC'),
  },
  {
    title: '반 수업 (반 관리)',
    key: 'classes',
    render: (r) => {
      if (!r.classes.length) return h('span', { class: 'muted' }, '-')
      const byClass = new Map<string, ScheduleSlot[]>()
      r.classes.forEach((c) => byClass.set(c.className, [...(byClass.get(c.className) ?? []), c]))
      return h(
        'div',
        { class: 'cell' },
        [...byClass.entries()].map(([name, slots]) => h('span', [h('b', `${name} `), slotText(slots)])),
      )
    },
  },
  { title: '주간', key: 'hours', width: 80, align: 'right', render: (r) => (weeklyHours(r) ? `${weeklyHours(r).toFixed(1)}시간` : '-') },
  {
    title: '상태',
    key: 'state',
    width: 110,
    render: (r) =>
      r.upcoming
        ? h(StatusBadge, { tone: 'info', label: '변경 예정' })
        : !r.personal.length && !r.classes.length
          ? h(StatusBadge, { tone: 'warning', label: '미지정' })
          : h(StatusBadge, { tone: 'good', label: '지정' }),
  },
  {
    title: '',
    key: 'actions',
    width: 120,
    align: 'right',
    render: (r) => h(NButton, { size: 'small', onClick: () => openStudent(r.id) }, { default: () => (r.personal.length ? '변경·이력' : '수업시간 지정'), icon: () => h(CalendarClock, { size: 14 }) }),
  },
]

// ---------------------------------------------------------------- 학생 상세 (이력 + 변경)
const show = ref(false)
const detail = ref<StudentScheduleDetail | null>(null)
const detailLoading = ref(false)

async function openStudent(id: string) {
  show.value = true
  detail.value = null
  detailLoading.value = true
  try {
    detail.value = await getStudentSchedule(id)
    resetForm()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '학생 수업시간을 불러오지 못했습니다.')
    show.value = false
  } finally {
    detailLoading.value = false
  }
}

/** 유효기간별로 묶은 개인 수업시간 이력 (최근 시작 먼저) */
const periods = computed(() => {
  const groups = new Map<string, { from: string; to: string | null; rows: PersonalSchedule[] }>()
  for (const p of detail.value?.personal ?? []) {
    const key = `${p.validFrom}|${p.validTo ?? ''}`
    if (!groups.has(key)) groups.set(key, { from: p.validFrom, to: p.validTo, rows: [] })
    groups.get(key)!.rows.push(p)
  }
  return [...groups.values()]
    .map((g) => ({ ...g, rows: g.rows.sort((a, b) => a.dayOfWeek - b.dayOfWeek || a.startTime.localeCompare(b.startTime)) }))
    .sort((a, b) => b.from.localeCompare(a.from))
})
function periodText(rows: PersonalSchedule[]) {
  return (['LESSON', 'CLINIC'] as ScheduleKind[])
    .map((k) => [k, rows.filter((r) => r.kind === k)] as const)
    .filter(([, list]) => list.length)
    .map(([k, list]) => `${KIND_LABEL[k]} ${slotText(list)}`)
    .join(' · ')
}
function periodState(from: string, to: string | null): { tone: 'good' | 'info' | 'neutral'; label: string } {
  if (from > today) return { tone: 'info', label: '예정' }
  if (to && to < today) return { tone: 'neutral', label: '종료' }
  return { tone: 'good', label: '적용 중' }
}

// 변경 적용 폼: 적용 시작일 기준으로 유효한 수업시간을 미리 채운다
interface Draft {
  kind: ScheduleKind
  dayOfWeek: number
  startTime: string | null
  endTime: string | null
}
const form = ref<{ validFrom: string; memo: string; slots: Draft[] }>({ validFrom: today, memo: '', slots: [] })
const saving = ref(false)
const dayOptions = [1, 2, 3, 4, 5, 6, 7].map((d) => ({ label: `${DAY_LABEL[d]}요일`, value: d }))
const kindOptions = (['LESSON', 'CLINIC'] as ScheduleKind[]).map((k) => ({ label: KIND_LABEL[k], value: k }))
const KIND_ORDER = (k: ScheduleKind) => (k === 'LESSON' ? 0 : 1)

function slotsOn(day: string): Draft[] {
  return (detail.value?.personal ?? [])
    .filter((p) => p.validFrom <= day && (!p.validTo || p.validTo >= day))
    .sort((a, b) => a.dayOfWeek - b.dayOfWeek || a.startTime.localeCompare(b.startTime))
    .map((p) => ({ kind: p.kind, dayOfWeek: p.dayOfWeek, startTime: p.startTime, endTime: p.endTime }))
}
function resetForm() {
  form.value = { validFrom: today, memo: '', slots: slotsOn(today) }
  if (!form.value.slots.length) addSlot()
}
function prefill() {
  form.value.slots = slotsOn(form.value.validFrom)
}
function addSlot() {
  const last = [...form.value.slots].reverse().find((s) => s.kind === 'LESSON')
  form.value.slots.push({ kind: 'LESSON', dayOfWeek: last ? Math.min(last.dayOfWeek + 1, 7) : 1, startTime: last?.startTime ?? '15:00', endTime: last?.endTime ?? '17:00' })
}
/** 클리닉 추가: 마지막 수업 바로 뒤 30분을 기본값으로 */
function addClinic() {
  const last = [...form.value.slots].reverse().find((s) => s.kind === 'LESSON' && s.endTime)
  const start = last?.endTime ?? '17:00'
  form.value.slots.push({ kind: 'CLINIC', dayOfWeek: last?.dayOfWeek ?? 1, startTime: start, endTime: dayjs(`2000-01-01 ${start}`).add(30, 'minute').format('HH:mm') })
}
/** 요일 → 종류 → 시각 순으로 정렬 */
function sortSlots() {
  form.value.slots.sort((a, b) => a.dayOfWeek - b.dayOfWeek || (a.startTime ?? '').localeCompare(b.startTime ?? '') || KIND_ORDER(a.kind) - KIND_ORDER(b.kind))
}
/** 시작 시각을 바꾸면 끝 시각을 같은 수업 길이만큼 옮긴다 */
function changeStart(s: Draft, v: string | null) {
  if (v && s.startTime && s.endTime) {
    const len = minutes({ dayOfWeek: 1, startTime: s.startTime, endTime: s.endTime })
    if (len > 0) {
      const end = dayjs(`2000-01-01 ${v}`).add(len, 'minute')
      if (end.isSame(dayjs('2000-01-01'), 'day')) s.endTime = end.format('HH:mm')
    }
  }
  s.startTime = v
}

async function apply(endAll = false) {
  const d = detail.value
  if (!d) return
  const f = form.value
  if (!f.validFrom) return message.warning('적용 시작일을 넣으세요.')
  const slots = endAll ? [] : f.slots
  for (const s of slots) {
    if (!s.startTime || !s.endTime) return message.warning('시작·끝 시각을 모두 넣으세요.')
    if (s.endTime <= s.startTime) return message.warning(`${DAY_LABEL[s.dayOfWeek]}요일: 끝 시각이 시작 시각보다 늦어야 합니다.`)
  }
  if (!endAll && !slots.length) return message.warning('수업시간을 하나 이상 넣거나 [이날부터 개인 수업 없음]을 누르세요.')
  saving.value = true
  try {
    detail.value = await applyStudentSchedule(d.id, {
      validFrom: f.validFrom,
      memo: f.memo.trim() || null,
      slots: slots.map((s) => ({ kind: s.kind, dayOfWeek: s.dayOfWeek, startTime: s.startTime!, endTime: s.endTime! })),
    })
    message.success(endAll ? `${fmt(f.validFrom)}부터 개인 수업을 없앴습니다.` : `${fmt(f.validFrom)}부터 새 수업시간을 적용했습니다.`)
    resetForm()
    void load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    saving.value = false
  }
}

// 한 줄 직접 수정 (유효기간 조정)
const editing = ref<{ id: string; kind: ScheduleKind; dayOfWeek: number; startTime: string | null; endTime: string | null; validFrom: string; validTo: string | null; memo: string } | null>(null)
function openEdit(p: PersonalSchedule) {
  editing.value = { id: p.id, kind: p.kind, dayOfWeek: p.dayOfWeek, startTime: p.startTime, endTime: p.endTime, validFrom: p.validFrom, validTo: p.validTo, memo: p.memo ?? '' }
}
async function saveEdit() {
  const e = editing.value!
  if (!e.startTime || !e.endTime || !e.validFrom) return message.warning('시각과 시작일을 넣으세요.')
  if (e.endTime <= e.startTime) return message.warning('끝 시각이 시작 시각보다 늦어야 합니다.')
  if (e.validTo && e.validTo < e.validFrom) return message.warning(`종료일(${fmt(e.validTo)})보다 늦은 시작일은 넣을 수 없습니다.`)
  saving.value = true
  try {
    detail.value = await updateStudentSchedule(e.id, { kind: e.kind, dayOfWeek: e.dayOfWeek, startTime: e.startTime, endTime: e.endTime, validFrom: e.validFrom, memo: e.memo.trim() || null })
    editing.value = null
    message.success('수정했습니다.')
    void load()
  } catch (err) {
    message.error(err instanceof Error ? err.message : '수정하지 못했습니다.')
  } finally {
    saving.value = false
  }
}
async function remove(p: PersonalSchedule) {
  try {
    await deleteStudentSchedule(p.id)
    detail.value = await getStudentSchedule(detail.value!.id)
    message.success('삭제했습니다.')
    void load()
  } catch (err) {
    message.error(err instanceof Error ? err.message : '삭제하지 못했습니다.')
  }
}
</script>

<template>
  <div class="page">
    <PageHeader title="수업관리" description="학생마다 수업·클리닉 요일·시간을 지정합니다. 반을 만들지 않아도 되고, 수업일이 바뀌면 적용 시작일부터 새 시간으로 바꿔 이력을 남깁니다." />

    <section class="card rise">
      <div class="toolbar">
        <label class="base">
          기준일
          <NDatePicker v-model:formatted-value="baseDate" value-format="yyyy-MM-dd" type="date" style="width: 150px" @update:formatted-value="load" />
        </label>
        <NRadioGroup v-model:value="filter" size="small">
          <NRadioButton value="all">전체 {{ counts.all }}</NRadioButton>
          <NRadioButton value="personal">개인 지정 {{ counts.personal }}</NRadioButton>
          <NRadioButton value="clinic">클리닉 {{ counts.clinic }}</NRadioButton>
          <NRadioButton value="class">반 수업 {{ counts.class }}</NRadioButton>
          <NRadioButton value="none">미지정 {{ counts.none }}</NRadioButton>
        </NRadioGroup>
        <NInput v-model:value="keyword" clearable placeholder="이름·학교·번호 검색" style="width: 200px; margin-left: auto" />
      </div>
      <NDataTable :columns="columns" :data="shown" :loading="loading" :bordered="false" :row-key="(r: StudentScheduleRow) => r.id" :pagination="{ pageSize: 50 }" size="small" />
    </section>

    <NDrawer v-model:show="show" :width="620" placement="right">
      <NDrawerContent :title="detail ? `${detail.name} 수업시간` : '수업시간'" closable>
        <NSpin :show="detailLoading">
          <template v-if="detail">
            <!-- 변경·추가 -->
            <section class="block">
              <h4>수업시간 지정·변경</h4>
              <div class="dates">
                <label>
                  적용 시작일
                  <NDatePicker v-model:formatted-value="form.validFrom" value-format="yyyy-MM-dd" type="date" style="width: 150px" />
                </label>
                <NButton size="small" quaternary @click="prefill">시작일 기준 현재 시간 불러오기</NButton>
              </div>
              <div class="slots">
                <div v-for="(s, i) in form.slots" :key="i" class="slot-row" :class="{ clinic: s.kind === 'CLINIC' }">
                  <NSelect v-model:value="s.kind" :options="kindOptions" style="width: 92px" />
                  <NSelect v-model:value="s.dayOfWeek" :options="dayOptions" style="width: 100px" />
                  <NTimePicker :formatted-value="s.startTime" value-format="HH:mm" format="HH:mm" :minutes="5" placeholder="시작" style="width: 110px" @update:formatted-value="(v: string | null) => changeStart(s, v)" />
                  <span>~</span>
                  <NTimePicker v-model:formatted-value="s.endTime" value-format="HH:mm" format="HH:mm" :minutes="5" placeholder="끝" style="width: 110px" />
                  <NButton quaternary circle size="small" aria-label="빼기" @click="form.slots.splice(i, 1)"><X :size="14" /></NButton>
                </div>
                <div class="add-row">
                  <NButton dashed size="small" @click="addSlot"><Plus :size="14" /> 수업 추가</NButton>
                  <NButton dashed size="small" @click="addClinic"><Plus :size="14" /> 클리닉 추가</NButton>
                  <NButton quaternary size="small" @click="sortSlots">요일순 정렬</NButton>
                </div>
              </div>
              <NInput v-model:value="form.memo" placeholder="메모 (예: 시험 기간 시간 변경)" :maxlength="200" size="small" />
              <p class="muted small help">
                적용 시작일부터 위 수업시간으로 바뀝니다 (종료일은 넣지 않습니다).
                이전 수업시간은 시작일 전날로 자동 종료되어 아래 이력에 남습니다.
              </p>
              <div class="actions">
                <NPopconfirm @positive-click="apply(true)">
                  <template #trigger><NButton size="small" :disabled="saving">이날부터 개인 수업 없음</NButton></template>
                  {{ fmt(form.validFrom) }}부터 개인 수업을 없앨까요? (이전 수업시간은 전날로 종료됩니다)
                </NPopconfirm>
                <NButton type="primary" size="small" :loading="saving" @click="apply()">적용</NButton>
              </div>
            </section>

            <!-- 반 수업 -->
            <section v-if="detail.classes.length" class="block">
              <h4>반 수업 <span class="muted small">(반 관리에서 변경)</span></h4>
              <ul class="plain">
                <li v-for="(c, i) in detail.classes" :key="i">
                  <b>{{ c.className }}</b> {{ DAY_LABEL[c.dayOfWeek] }} {{ c.startTime }}-{{ c.endTime }}
                  <span class="muted small">{{ period(c.validFrom, c.validTo) }}</span>
                </li>
              </ul>
            </section>

            <!-- 개인 수업시간 이력 -->
            <section class="block">
              <h4>개인 수업시간 이력</h4>
              <NEmpty v-if="!periods.length" description="지정한 개인 수업시간이 없습니다" />
              <div v-for="g in periods" :key="g.from + (g.to ?? '')" class="period">
                <div class="period-head">
                  <StatusBadge v-bind="periodState(g.from, g.to)" />
                  <strong>{{ period(g.from, g.to) }}</strong>
                  <span class="muted small">{{ periodText(g.rows) }}</span>
                </div>
                <div v-for="p in g.rows" :key="p.id" class="period-row">
                  <span class="kind" :class="p.kind">{{ KIND_LABEL[p.kind] }}</span>
                  <span class="day">{{ DAY_LABEL[p.dayOfWeek] }}</span>
                  <span>{{ p.startTime }} - {{ p.endTime }}</span>
                  <span class="muted small memo">{{ p.memo ?? '' }}</span>
                  <NButton quaternary circle size="tiny" aria-label="수정" @click="openEdit(p)"><Pencil :size="13" /></NButton>
                  <NPopconfirm @positive-click="remove(p)">
                    <template #trigger><NButton quaternary circle size="tiny" aria-label="삭제"><Trash2 :size="13" /></NButton></template>
                    {{ DAY_LABEL[p.dayOfWeek] }} {{ p.startTime }} {{ KIND_LABEL[p.kind] }}을(를) 이력에서 지울까요? (출결 기록은 남습니다)
                  </NPopconfirm>
                </div>
              </div>
            </section>
          </template>
        </NSpin>
      </NDrawerContent>
    </NDrawer>

    <NModal :show="!!editing" preset="card" title="수업시간 수정" style="max-width: 440px" @update:show="(v: boolean) => !v && (editing = null)">
      <div v-if="editing" class="edit">
        <div class="slot-row">
          <NSelect v-model:value="editing.kind" :options="kindOptions" style="width: 92px" />
          <NSelect v-model:value="editing.dayOfWeek" :options="dayOptions" style="width: 100px" />
          <NTimePicker v-model:formatted-value="editing.startTime" value-format="HH:mm" format="HH:mm" :minutes="5" style="width: 110px" />
          <span>~</span>
          <NTimePicker v-model:formatted-value="editing.endTime" value-format="HH:mm" format="HH:mm" :minutes="5" style="width: 110px" />
        </div>
        <div class="dates">
          <label>시작일 <NDatePicker v-model:formatted-value="editing.validFrom" value-format="yyyy-MM-dd" type="date" style="width: 150px" /></label>
          <span v-if="editing.validTo" class="muted small">종료일 {{ fmt(editing.validTo) }} (신규 기입으로 자동 종료됨)</span>
        </div>
        <NInput v-model:value="editing.memo" placeholder="메모" :maxlength="200" />
      </div>
      <template #footer>
        <div class="actions">
          <NButton @click="editing = null">취소</NButton>
          <NButton type="primary" :loading="saving" @click="saveEdit">저장</NButton>
        </div>
      </template>
    </NModal>
  </div>
</template>

<style scoped>
.toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
  margin-bottom: 12px;
}
.base,
.dates label {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
}
:deep(.who),
:deep(.cell) {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.small,
:deep(.small) {
  font-size: 12px;
}
.block {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding-bottom: 18px;
  margin-bottom: 18px;
  border-bottom: 1px solid var(--border, #e5e7eb);
}
.block:last-child {
  border-bottom: 0;
}
.block h4 {
  margin: 0;
  font-size: 14px;
}
.dates {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
}
.slots {
  display: flex;
  flex-direction: column;
  gap: 8px;
  align-items: flex-start;
}
.slot-row {
  display: flex;
  align-items: center;
  gap: 8px;
}
.help {
  margin: 0;
  line-height: 1.5;
}
.actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
.plain {
  margin: 0;
  padding-left: 18px;
  line-height: 1.8;
}
.period {
  border: 1px solid var(--border, #e5e7eb);
  border-radius: 10px;
  padding: 10px 12px;
  margin-bottom: 8px;
}
.period-head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 6px;
}
.period-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 2px 0;
}
.period-row .kind {
  font-size: 11px;
  padding: 1px 6px;
  border-radius: 6px;
  background: color-mix(in srgb, var(--brand, #3b82f6) 14%, transparent);
}
.period-row .kind.CLINIC {
  background: color-mix(in srgb, #f59e0b 22%, transparent);
}
.slot-row.clinic {
  padding-left: 6px;
  border-left: 3px dashed #f59e0b;
}
.add-row {
  display: flex;
  gap: 8px;
}
:deep(.clinic-text) {
  color: #b45309;
}
.period-row .day {
  width: 20px;
  font-weight: 600;
}
.period-row .memo {
  flex: 1;
}
.edit {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
</style>

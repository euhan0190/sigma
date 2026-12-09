<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { NButton, NDatePicker, NInput, NModal, NPopconfirm, NSelect, useMessage } from 'naive-ui'
import { ChevronLeft, ChevronRight, Plus } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import { EVENT_CATEGORY, createEvent, deleteEvent, listEvents, updateEvent, type AcademyEvent, type EventCategory } from '@/api/progress'
import { dayjs } from '@/utils/format'

/** 학원 일정 (월별 일정표): 방학·휴원, 시험기간, 특강·행사, 현금영수증 같은 업무 */
const message = useMessage()
const month = ref(dayjs().startOf('month'))
const events = ref<AcademyEvent[]>([])
const WEEK = ['일', '월', '화', '수', '목', '금', '토']
const CATEGORY_OPTIONS = (Object.keys(EVENT_CATEGORY) as EventCategory[]).map((k) => ({ label: EVENT_CATEGORY[k].label, value: k }))

const days = computed(() => {
  const start = month.value.startOf('week')
  const end = month.value.endOf('month').endOf('week')
  const list: dayjs.Dayjs[] = []
  for (let d = start; !d.isAfter(end, 'day'); d = d.add(1, 'day')) list.push(d)
  return list
})
async function load() {
  const from = days.value[0].format('YYYY-MM-DD')
  const to = days.value[days.value.length - 1].format('YYYY-MM-DD')
  events.value = await listEvents(from, to)
}
onMounted(load)
function go(n: number) {
  month.value = n === 0 ? dayjs().startOf('month') : month.value.add(n, 'month')
  load()
}
const on = (d: dayjs.Dayjs) => {
  const k = d.format('YYYY-MM-DD')
  return events.value.filter((e) => e.startsOn <= k && e.endsOn >= k)
}
const monthEvents = computed(() => {
  const a = month.value.format('YYYY-MM-DD')
  const b = month.value.endOf('month').format('YYYY-MM-DD')
  return events.value.filter((e) => e.startsOn <= b && e.endsOn >= a)
})
const dateText = (e: AcademyEvent) =>
  e.startsOn === e.endsOn ? dayjs(e.startsOn).format('M/D(dd)') : `${dayjs(e.startsOn).format('M/D(dd)')} ~ ${dayjs(e.endsOn).format('M/D(dd)')}`

// ------------------------------------------------------------ 등록·수정
const editing = ref<AcademyEvent | null>(null)
const open = ref(false)
const form = ref({ range: [Date.now(), Date.now()] as [number, number], title: '', category: 'EVENT' as EventCategory, target: '', memo: '' })
function openNew(d?: dayjs.Dayjs) {
  const t = (d ?? dayjs()).valueOf()
  editing.value = null
  form.value = { range: [t, t], title: '', category: 'EVENT', target: '', memo: '' }
  open.value = true
}
function openEdit(e: AcademyEvent) {
  editing.value = e
  form.value = { range: [dayjs(e.startsOn).valueOf(), dayjs(e.endsOn).valueOf()], title: e.title, category: e.category, target: e.target ?? '', memo: e.memo ?? '' }
  open.value = true
}
async function save() {
  const f = form.value
  if (!f.title.trim()) return message.warning('일정 이름을 입력하세요.')
  const body = {
    startsOn: dayjs(f.range[0]).format('YYYY-MM-DD'),
    endsOn: dayjs(f.range[1]).format('YYYY-MM-DD'),
    title: f.title.trim(),
    category: f.category,
    target: f.target.trim() || null,
    memo: f.memo.trim() || null,
  }
  try {
    if (editing.value) await updateEvent(editing.value.id, body)
    else await createEvent(body)
    open.value = false
    await load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  }
}
async function remove() {
  try {
    await deleteEvent(editing.value!.id)
    open.value = false
    await load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '삭제하지 못했습니다.')
  }
}
</script>

<template>
  <div class="page">
    <PageHeader title="학원 일정" description="방학·휴원, 시험기간, 특강·행사, 업무 일정을 월별 일정표로 관리합니다.">
      <NButton type="primary" @click="openNew()"><template #icon><Plus :size="15" /></template>일정 등록</NButton>
    </PageHeader>

    <div class="layout">
      <section class="card rise">
        <div class="between head">
          <div class="row">
            <NButton quaternary circle size="small" aria-label="이전 달" @click="go(-1)"><ChevronLeft :size="16" /></NButton>
            <h3 class="card-title month">{{ month.format('YYYY년 M월') }}</h3>
            <NButton quaternary circle size="small" aria-label="다음 달" @click="go(1)"><ChevronRight :size="16" /></NButton>
            <NButton size="tiny" secondary @click="go(0)">이번 달</NButton>
          </div>
          <div class="legend">
            <span v-for="(c, k) in EVENT_CATEGORY" :key="k"><i :style="{ background: c.color }" />{{ c.label }}</span>
          </div>
        </div>
        <div class="cal">
          <div v-for="(w, i) in WEEK" :key="w" class="dow" :class="{ sun: i === 0, sat: i === 6 }">{{ w }}</div>
          <div
            v-for="d in days"
            :key="d.valueOf()"
            class="day"
            :class="{ out: d.month() !== month.month(), today: d.isSame(dayjs(), 'day'), sun: d.day() === 0, sat: d.day() === 6, holiday: on(d).some((e) => e.category === 'HOLIDAY') }"
            @click="openNew(d)"
          >
            <span class="date">{{ d.date() }}</span>
            <button v-for="e in on(d)" :key="e.id" class="ev" :style="{ '--c': EVENT_CATEGORY[e.category].color }" :title="e.title" @click.stop="openEdit(e)">{{ e.title }}</button>
          </div>
        </div>
      </section>

      <aside class="card rise list">
        <h3 class="card-title">{{ month.format('M월') }} 일정 {{ monthEvents.length }}건</h3>
        <ul>
          <li v-for="e in monthEvents" :key="e.id" @click="openEdit(e)">
            <i :style="{ background: EVENT_CATEGORY[e.category].color }" />
            <div>
              <div class="t">{{ e.title }}<span v-if="e.target" class="muted small"> · {{ e.target }}</span></div>
              <div class="muted small">{{ dateText(e) }} · {{ EVENT_CATEGORY[e.category].label }}</div>
            </div>
          </li>
          <li v-if="!monthEvents.length" class="muted small">등록된 일정이 없습니다.</li>
        </ul>
      </aside>
    </div>

    <NModal :show="open" preset="card" :title="editing ? '일정 수정' : '일정 등록'" style="max-width: 460px" @update:show="(v: boolean) => (open = v)">
      <div class="form">
        <NDatePicker v-model:value="form.range" type="daterange" />
        <NInput v-model:value="form.title" placeholder="일정 이름 (예: 중간고사, 겨울방학 특강 시작)" maxlength="100" />
        <div class="row">
          <NSelect v-model:value="form.category" :options="CATEGORY_OPTIONS" />
          <NInput v-model:value="form.target" placeholder="대상 (선택, 예: 월수금반 · 중3)" maxlength="50" />
        </div>
        <NInput v-model:value="form.memo" type="textarea" :rows="2" placeholder="메모 (선택)" maxlength="1000" />
      </div>
      <template #footer>
        <div class="between">
          <NPopconfirm v-if="editing" @positive-click="remove">
            <template #trigger><NButton type="error" quaternary>삭제</NButton></template>
            이 일정을 삭제할까요?
          </NPopconfirm>
          <span v-else />
          <div class="row">
            <NButton @click="open = false">취소</NButton>
            <NButton type="primary" @click="save">저장</NButton>
          </div>
        </div>
      </template>
    </NModal>
  </div>
</template>

<style scoped>
.layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 280px;
  gap: 18px;
  align-items: start;
}
.head {
  margin-bottom: 12px;
  flex-wrap: wrap;
  gap: 8px;
}
.month {
  min-width: 120px;
  text-align: center;
}
.legend {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
  font-size: 12px;
  color: var(--text-2);
}
.legend i,
.list i {
  display: inline-block;
  width: 8px;
  height: 8px;
  border-radius: 50%;
  margin-right: 4px;
  flex: none;
}
.cal {
  display: grid;
  grid-template-columns: repeat(7, minmax(0, 1fr));
  border-top: 1px solid var(--border);
  border-left: 1px solid var(--border);
}
.dow {
  text-align: center;
  font-size: 12px;
  font-weight: 600;
  padding: 6px 0;
  border-right: 1px solid var(--border);
  border-bottom: 1px solid var(--border);
  background: var(--surface-2);
}
.day {
  min-height: 96px;
  padding: 4px;
  border-right: 1px solid var(--border);
  border-bottom: 1px solid var(--border);
  display: flex;
  flex-direction: column;
  gap: 2px;
  cursor: pointer;
  min-width: 0;
}
.day:hover {
  background: var(--surface-2);
}
.day.out {
  opacity: 0.4;
}
.date {
  font-size: 12px;
  font-weight: 600;
}
.sun .date,
.holiday .date,
.dow.sun {
  color: #dc2626;
}
.sat .date,
.dow.sat {
  color: #2563eb;
}
.today .date {
  background: var(--brand);
  color: #fff;
  border-radius: 999px;
  padding: 0 6px;
  align-self: flex-start;
}
.ev {
  border: none;
  text-align: left;
  font: inherit;
  font-size: 11px;
  padding: 2px 5px;
  border-radius: 4px;
  background: color-mix(in srgb, var(--c) 16%, transparent);
  color: var(--text);
  border-left: 3px solid var(--c);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  cursor: pointer;
}
.list ul {
  list-style: none;
  margin: 10px 0 0;
  padding: 0;
}
.list li {
  display: flex;
  gap: 6px;
  align-items: baseline;
  padding: 8px 0;
  border-bottom: 1px solid var(--border);
  cursor: pointer;
}
.t {
  font-size: 14px;
}
.small {
  font-size: 12px;
}
.form {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
@media (max-width: 960px) {
  .layout {
    grid-template-columns: 1fr;
  }
  .day {
    min-height: 64px;
  }
}
</style>

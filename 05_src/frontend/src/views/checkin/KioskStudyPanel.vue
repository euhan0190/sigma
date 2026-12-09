<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { NSelect } from 'naive-ui'
import { Check } from '@lucide/vue'
import { getKioskStudy, saveKioskStudy, type KioskStudy, type StudyEntry, type StudyStatus } from '@/api/progress'

/**
 * 출결 등록 앱 > 오늘 학습: 학생이 하원 전에 오늘 공부한 진도를 직접 등록한다.
 *  - 학생 학년(이번 학기) 진도표가 기본으로 나오고, 다른 진도표도 고를 수 있다
 *  - 전에 등록한 항목은 체크된 채로 나온다(지울 수 없고 문제집·상태는 바꿀 수 있음 → 바꾸면 오늘 기록이 된다)
 *  - 전에 '진행중'으로 남긴 항목은 오늘도 체크할 수 있다(며칠에 걸쳐 한 단원을 공부) → 오늘 기록이 된다
 *  - 항목마다 문제집(목록에서 선택)과 진행중·완료를 고른다
 */
const props = defineProps<{ studentNo: string }>()
const emit = defineEmits<{ saved: [count: number]; touch: [] }>()

interface Row {
  checked: boolean
  workbookId: string | null
  status: StudyStatus
  /** 전에 등록한 항목 (오늘 기록이 아닌 것) */
  past: boolean
  /** 오늘 기록 (이미 저장된 것 포함) */
  today: boolean
  /** 전에 진행중으로 남긴 항목을 오늘도 공부함으로 체크 */
  again: boolean
  /** 전 기록의 상태·마지막 공부한 날 */
  pastStatus: StudyStatus | null
  pastOn: string | null
  initial: string
}
const data = ref<KioskStudy | null>(null)
const rows = ref<Record<string, Row>>({})
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const savedCount = ref(0)

const key = (r: Pick<Row, 'workbookId' | 'status'>) => `${r.workbookId ?? ''}|${r.status}`
async function load(grade?: string | null, semester?: number | null) {
  loading.value = true
  error.value = ''
  try {
    const d = await getKioskStudy(props.studentNo, grade, semester)
    data.value = d
    const progress = new Map(d.progress.map((p) => [p.lessonId, p]))
    const today = new Map(d.today.map((t) => [t.lessonId, t]))
    savedCount.value = d.today.length
    const next: Record<string, Row> = {}
    for (const u of d.units)
      for (const l of u.lessons) {
        const t = today.get(l.id)
        const p = progress.get(l.id)
        const base = t ?? p
        const row: Row = {
          checked: !!base,
          workbookId: base?.workbookId ?? null,
          status: (base?.status as StudyStatus) ?? 'IN_PROGRESS',
          past: !!p && !t,
          today: !!t,
          again: false,
          pastStatus: p && !t ? p.status : null,
          pastOn: p && !t ? p.doneOn : null,
          initial: '',
        }
        row.initial = key(row)
        next[l.id] = row
      }
    rows.value = next
    emit('saved', savedCount.value)
  } catch (e) {
    error.value = e instanceof Error ? e.message : '진도를 불러오지 못했습니다.'
  } finally {
    loading.value = false
  }
}
watch(() => props.studentNo, () => load(), { immediate: true })

const planValue = computed(() => (data.value?.grade ? `${data.value.grade}|${data.value.semester ?? ''}` : null))
const planOptions = computed(() => (data.value?.plans ?? []).map((p) => ({ label: p.label, value: `${p.grade}|${p.semester ?? ''}` })))
function changePlan(v: string) {
  emit('touch')
  const [g, s] = v.split('|')
  void load(g, s ? Number(s) : null)
}
const bookOptions = computed(() => (data.value?.workbooks ?? []).map((w) => ({ label: w.name, value: w.id })))

/** 오늘 저장할 항목: 오늘 기록 + 새로 체크한 것 + 전 진행중 항목을 오늘도 체크한 것 + 전 기록 중 문제집·상태를 바꾼 것 */
const entries = computed<StudyEntry[]>(() =>
  Object.entries(rows.value)
    .filter(([, r]) => r.checked && (r.today || !r.past || r.again || key(r) !== r.initial))
    .map(([lessonId, r]) => ({ lessonId, workbookId: r.workbookId, status: r.status, note: null })),
)
const dirty = computed(() => {
  const saved = new Set(data.value?.today.map((t) => `${t.lessonId}|${t.workbookId ?? ''}|${t.status}`) ?? [])
  return entries.value.length !== saved.size || entries.value.some((e) => !saved.has(`${e.lessonId}|${e.workbookId ?? ''}|${e.status}`))
})
const lastBook = ref<string | null>(null)
function toggle(id: string) {
  emit('touch')
  const r = rows.value[id]!
  if (r.past) {
    // 전에 등록한 항목은 지우지 않는다. 진행중이던 항목만 '오늘도 공부함'을 켜고 끈다
    if (r.pastStatus === 'IN_PROGRESS') {
      r.again = !r.again
      if (!r.again) {
        const [book, status] = r.initial.split('|')
        r.workbookId = book || null
        r.status = status as StudyStatus
      }
    }
    return
  }
  r.checked = !r.checked
  if (r.checked && !r.workbookId) r.workbookId = lastBook.value
}
function setBook(id: string, v: string | null) {
  emit('touch')
  const r = rows.value[id]!
  r.workbookId = v
  if (r.past) r.again = true
  lastBook.value = v
}
function setStatus(id: string, s: StudyStatus) {
  emit('touch')
  const r = rows.value[id]!
  r.status = s
  if (r.past) r.again = true
}
const md = (d: string | null) => (d ? `${Number(d.slice(5, 7))}/${Number(d.slice(8, 10))}` : '')
const unitCount = (u: KioskStudy['units'][number]) => u.lessons.filter((l) => rows.value[l.id]?.checked).length

async function save(): Promise<boolean> {
  saving.value = true
  error.value = ''
  try {
    await saveKioskStudy(props.studentNo, entries.value)
    const g = data.value?.grade
    const s = data.value?.semester
    await load(g, s)
    return true
  } catch (e) {
    error.value = e instanceof Error ? e.message : '저장하지 못했습니다.'
    return false
  } finally {
    saving.value = false
  }
}
/** 진도표가 없는 학원·학년이면 하원을 막지 않는다. 불러오는 중에는 막고(바로 하원 누름 방지), 불러오지 못하면 막지 않는다 */
const hasPlan = computed(() => (data.value ? data.value.units.length > 0 : !error.value))
defineExpose({ save, dirty, savedCount, hasPlan, entries })
</script>

<template>
  <div class="kstudy">
    <div v-if="loading && !data" class="muted">불러오는 중…</div>
    <template v-else-if="data">
      <div class="plan">
        <span class="muted">진도표</span>
        <NSelect :value="planValue" :options="planOptions" size="large" style="flex: 1" @update:value="changePlan" />
      </div>
      <p v-if="!hasPlan" class="muted">등록된 진도표가 없습니다. 선생님께 말씀해 주세요.</p>
      <div class="units">
        <section v-for="u in data.units" :key="u.id" class="unit">
          <div class="unit-head">
            <strong>{{ u.title }}</strong>
            <span class="muted">{{ unitCount(u) }}/{{ u.lessons.length }}</span>
          </div>
          <div
            v-for="l in u.lessons"
            :key="l.id"
            class="row"
            :class="{ on: rows[l.id]?.checked, past: rows[l.id]?.past && !rows[l.id]?.again, again: rows[l.id]?.again, open: rows[l.id]?.pastStatus === 'IN_PROGRESS' }"
          >
            <button
              class="check"
              :class="{ on: rows[l.id]?.checked }"
              :aria-pressed="rows[l.id]?.past ? rows[l.id]?.again : rows[l.id]?.checked"
              :aria-label="`${l.content} ${rows[l.id]?.past ? '오늘도 ' : ''}공부함`"
              @click="toggle(l.id)"
            >
              <Check v-if="rows[l.id]?.checked" :size="20" />
            </button>
            <div class="text" @click="toggle(l.id)">
              <span v-if="l.section" class="sec">{{ l.section }}</span>
              <span>{{ l.content }}</span>
              <span v-if="rows[l.id]?.past" class="hist">
                <template v-if="rows[l.id]!.again">오늘도 공부함 · 지난 기록 {{ md(rows[l.id]!.pastOn) }}</template>
                <template v-else-if="rows[l.id]!.pastStatus === 'IN_PROGRESS'">{{ md(rows[l.id]!.pastOn) }} 진행중 · 오늘도 공부했으면 눌러 주세요</template>
                <template v-else>{{ md(rows[l.id]!.pastOn) }} 완료</template>
              </span>
            </div>
            <template v-if="rows[l.id]?.checked">
              <NSelect :value="rows[l.id]!.workbookId" :options="bookOptions" placeholder="문제집" clearable class="book" @update:value="(v: string | null) => setBook(l.id, v)" />
              <div class="seg">
                <button :class="{ sel: rows[l.id]!.status === 'IN_PROGRESS' }" @click="setStatus(l.id, 'IN_PROGRESS')">진행중</button>
                <button :class="{ sel: rows[l.id]!.status === 'DONE', done: true }" @click="setStatus(l.id, 'DONE')">완료</button>
              </div>
            </template>
          </div>
        </section>
      </div>
    </template>
    <p v-if="error" class="err" role="alert">{{ error }}</p>
  </div>
</template>

<style scoped>
.kstudy {
  text-align: left;
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-height: 0;
}
.plan {
  display: flex;
  align-items: center;
  gap: 10px;
}
.units {
  overflow: auto;
  max-height: min(56vh, 620px);
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding-right: 2px;
}
.unit {
  flex: none;
  border: 1px solid var(--border);
  border-radius: 16px;
  overflow: hidden;
}
.unit-head {
  display: flex;
  justify-content: space-between;
  padding: 10px 14px;
  background: var(--surface-2);
  font-size: 15px;
}
.row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 12px;
  border-top: 1px solid var(--border);
  flex-wrap: wrap;
}
.row.on {
  background: color-mix(in srgb, var(--brand) 8%, transparent);
}
.check {
  flex: none;
  width: 36px;
  height: 36px;
  border-radius: 10px;
  border: 2px solid var(--border-strong);
  background: var(--surface);
  display: grid;
  place-items: center;
  color: #fff;
  cursor: pointer;
}
.check.on {
  background: var(--brand);
  border-color: var(--brand);
}
.row.past .check {
  opacity: 0.45;
  cursor: default;
}
.row.past {
  background: transparent;
}
.row.past.open .check,
.row.past.open .text {
  cursor: pointer;
}
.row.again {
  background: color-mix(in srgb, var(--brand) 8%, transparent);
}
.hist {
  font-size: 12.5px;
  color: var(--text-3);
  margin-top: 2px;
}
.row.past.open .hist {
  color: #b45309;
}
.row.again .hist {
  color: var(--brand);
  font-weight: 600;
}
.text {
  flex: 1;
  min-width: 180px;
  font-size: 16px;
  cursor: pointer;
  display: flex;
  flex-direction: column;
}
.sec {
  font-size: 12px;
  font-weight: 700;
  color: var(--brand);
}
.book {
  width: 150px;
}
.seg {
  display: inline-flex;
  border: 1px solid var(--border-strong);
  border-radius: 12px;
  overflow: hidden;
}
.seg button {
  border: none;
  background: var(--surface);
  color: var(--text-2);
  font: inherit;
  font-size: 15px;
  padding: 8px 14px;
  cursor: pointer;
}
.seg button.sel {
  background: #f59e0b;
  color: #fff;
  font-weight: 700;
}
.seg button.sel.done {
  background: #16a34a;
}
.err {
  color: var(--critical-text);
}
.muted {
  color: var(--text-3);
}
</style>

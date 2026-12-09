<script setup lang="ts">
/**
 * 그리드 입력 — 스프레드시트처럼 여러 행을 한 번에 입력·수정하고, 엑셀에서 복사한 범위를 붙여넣는다.
 * SigmaERP(hcm) components/app/grid-editor.tsx 를 Vue 로 옮긴 것으로 조작법이 같다.
 *
 *  - 엑셀 범위를 원하는 셀에 Ctrl+V (헤더 행이 섞여 있어도 자동으로 건너뜀, 금액·날짜·목록 값 자동 정규화)
 *  - Enter: 아래 셀로 이동(마지막 행이면 새 행), ↑↓: 위아래 셀 이동
 *  - 행 번호 앞 ▶ 클릭: 라인 선택 (Shift+클릭 범위, Ctrl+클릭 추가/해제) → Ctrl+C 복사 → Ctrl+V 마지막 라인에 붙여넣기
 *  - 저장은 행마다 독립 처리. 서버 검증 오류는 그 셀(빨간 테두리)과 행 아래 목록에 표시
 */
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { useMessage } from 'naive-ui'
import { CircleAlert, CircleCheck, ChevronRight, ClipboardPaste, Plus, Save, Trash2, Undo2, X } from '@lucide/vue'

export interface GridOption {
  label: string
  value: string
}
export interface GridColumn {
  name: string
  label: string
  type?: 'text' | 'number' | 'date' | 'select' | 'yn'
  options?: GridOption[]
  required?: boolean
  /** 최소 너비(px) */
  width?: number
  placeholder?: string
}
export interface GridInitialRow {
  id: string
  vals: Record<string, string>
  /** 읽기 전용(파생) 칸 표시값 */
  ro?: Record<string, string>
}
export interface GridSaveRow {
  id?: string
  delete?: boolean
  [name: string]: unknown
}
export interface GridBulkResult {
  total: number
  success: number
  failed: number
  results: { index: number; ok: boolean; id?: string | null; error?: string | null; fieldErrors?: Record<string, string> | null }[]
}

type State = 'clean' | 'dirty' | 'new' | 'saved'
interface GRow {
  key: number
  id?: string
  orig?: Record<string, string>
  vals: Record<string, string>
  ro: Record<string, string>
  del?: boolean
  state: State
  error?: string
  fieldErrors?: Record<string, string>
}

const props = defineProps<{
  columns: GridColumn[]
  roColumns?: { name: string; label: string }[]
  rows: GridInitialRow[]
  defaults?: Record<string, string>
  loading?: boolean
  readonly?: boolean
  /** 한 칸이 바뀔 때 같은 행의 다른 값을 맞춰 준다 (예: 결제수단 → 증빙 종류) */
  onCellChange?: (vals: Record<string, string>, name: string) => void
  save: (rows: GridSaveRow[]) => Promise<GridBulkResult>
}>()
const emit = defineEmits<{ close: []; saved: [] }>()
const message = useMessage()

const cols = computed(() => props.columns)
const roCols = computed(() => props.roColumns ?? [])
const rows = ref<GRow[]>([])
const saving = ref(false)
let seq = 1
const refs = new Map<string, HTMLInputElement | HTMLSelectElement>()
const sel = ref<number[]>([])
let anchor: number | null = null
const gridRef = ref<HTMLDivElement | null>(null)
const isSel = (ri: number) => sel.value.includes(ri)

const pad = (n: number) => String(n).padStart(2, '0')
const defVal = (c: GridColumn) => props.defaults?.[c.name] ?? (c.type === 'yn' ? 'Y' : '')

/** 엑셀에서 붙여넣은 문자열을 컬럼 타입에 맞게 정규화한다 */
function normalizeCell(col: GridColumn, raw: string): string {
  const t = raw.replace(/ /g, ' ').trim()
  if (t === '') return ''
  switch (col.type) {
    case 'number':
      return t.replace(/[,\s원₩%]/g, '')
    case 'yn': {
      const u = t.toLowerCase()
      if (['y', 'yes', 'true', '1', '예', '사용', 'o', '○', '✔'].includes(u)) return 'Y'
      if (['n', 'no', 'false', '0', '아니오', '아니요', '미사용', 'x', '×'].includes(u)) return 'N'
      return t
    }
    case 'select': {
      const lo = t.toLowerCase()
      const hit = col.options?.find((o) => o.value.toLowerCase() === lo || o.label.toLowerCase() === lo || o.label.replace(/\s*✓.*$/, '').toLowerCase() === lo)
      return hit ? hit.value : t
    }
    case 'date': {
      if (/^\d{5}$/.test(t)) {
        // 엑셀 날짜 일련번호
        const d = new Date(Date.UTC(1899, 11, 30) + Number(t) * 86400000)
        return `${d.getUTCFullYear()}-${pad(d.getUTCMonth() + 1)}-${pad(d.getUTCDate())}`
      }
      const m = t.match(/^(\d{4})[-./\s]?(\d{1,2})[-./\s]?(\d{1,2})\.?$/)
      return m ? `${m[1]}-${pad(Number(m[2]))}-${pad(Number(m[3]))}` : t
    }
    default:
      return t
  }
}

function parseClipboard(text: string): string[][] {
  const lines = text.replace(/\r\n/g, '\n').replace(/\r/g, '\n').split('\n')
  while (lines.length > 1 && lines[lines.length - 1] === '') lines.pop()
  return lines.map((l) => l.split('\t'))
}

function blank(): GRow {
  const vals: Record<string, string> = {}
  cols.value.forEach((c) => (vals[c.name] = defVal(c)))
  return { key: seq++, vals, ro: {}, state: 'new' }
}

// 부모가 목록을 (다시) 넘기면 그리드를 새로 채운다. 끝에는 항상 빈 입력 행 하나
watch(
  () => props.rows,
  (list) => {
    rows.value = [
      ...list.map((r) => {
        const vals: Record<string, string> = {}
        cols.value.forEach((c) => (vals[c.name] = r.vals[c.name] ?? ''))
        return { key: seq++, id: r.id, orig: { ...vals }, vals, ro: { ...(r.ro ?? {}) }, state: 'clean' as State }
      }),
      blank(),
    ]
    sel.value = []
  },
  { immediate: true },
)

const isBlank = (r: GRow) => cols.value.every((c) => (r.vals[c.name] ?? '') === defVal(c))
const isDirty = (r: GRow) => r.id !== undefined && !!r.orig && cols.value.some((c) => (r.vals[c.name] ?? '') !== (r.orig?.[c.name] ?? ''))
const restate = (r: GRow) => (r.state = r.id === undefined ? 'new' : isDirty(r) ? 'dirty' : 'clean')

function setCell(ri: number, name: string, v: string) {
  const r = rows.value[ri]
  if (!r) return
  r.vals[name] = v
  props.onCellChange?.(r.vals, name)
  if (r.fieldErrors) delete r.fieldErrors[name]
  restate(r)
}

function setRef(ri: number, ci: number, el: unknown) {
  const k = `${ri}:${ci}`
  if (el) refs.set(k, el as HTMLInputElement)
  else refs.delete(k)
}

function focusCell(ri: number, ci: number) {
  const el = refs.get(`${ri}:${ci}`)
  if (el) {
    el.focus()
    if (el instanceof HTMLInputElement) el.select()
  }
}

function onPaste(e: ClipboardEvent, ri: number, ci: number) {
  const text = e.clipboardData?.getData('text') ?? ''
  if (!/[\t\n\r]/.test(text.replace(/[\r\n]+$/, ''))) return // 단일 셀 값은 기본 동작
  e.preventDefault()
  pasteAt(text, ri, ci)
}

function pasteAt(text: string, ri: number, ci: number) {
  let grid = parseClipboard(text)
  if (!grid.length) return
  // 헤더 행 자동 인식: 첫 줄이 컬럼 라벨과 절반 이상 일치하면 건너뛴다
  const labels = new Set([...cols.value.map((c) => c.label), ...roCols.value.map((c) => c.label)])
  if (grid.length > 1 && grid[0]!.filter((x) => labels.has(x.trim())).length >= Math.max(1, Math.ceil(grid[0]!.length / 2))) grid = grid.slice(1)
  while (rows.value.length < ri + grid.length + 1) rows.value.push(blank()) // 붙여넣은 뒤에도 마지막에 빈 입력 행을 남긴다
  grid.forEach((line, i) => {
    const row = rows.value[ri + i]!
    line.forEach((cell, j) => {
      const col = cols.value[ci + j]
      if (!col) return
      row.vals[col.name] = normalizeCell(col, cell)
    })
    restate(row)
    row.fieldErrors = undefined
    row.error = undefined
  })
  message.success(`${grid.length}행 × ${Math.min(grid[0]?.length ?? 0, cols.value.length - ci)}열을 붙여넣었습니다.`)
}

/** 마지막 라인(끝에 남은 빈 신규 행들의 시작) 위치 */
function appendIndex(rs: GRow[]) {
  let i = rs.length
  while (i > 0 && rs[i - 1]!.id === undefined && isBlank(rs[i - 1]!)) i--
  return i
}

/** 인디케이터 클릭: 단일 / Shift 범위 / Ctrl 토글 */
function clickIndicator(e: MouseEvent, ri: number) {
  ;(e.currentTarget as HTMLButtonElement).focus()
  if (e.shiftKey && anchor !== null) {
    const a = Math.min(anchor, ri)
    const b = Math.max(anchor, ri)
    sel.value = Array.from({ length: b - a + 1 }, (_, i) => a + i)
    return
  }
  if (e.ctrlKey || e.metaKey) {
    anchor = ri
    sel.value = sel.value.includes(ri) ? sel.value.filter((x) => x !== ri) : [...sel.value, ri].sort((x, y) => x - y)
    return
  }
  anchor = ri
  sel.value = sel.value.length === 1 && sel.value[0] === ri ? [] : [ri]
}

// 행 선택 상태의 복사·붙여넣기: 셀(입력칸)에 포커스가 없을 때 문서 레벨에서 처리한다
function inOtherInput() {
  const a = document.activeElement
  return (a instanceof HTMLInputElement || a instanceof HTMLTextAreaElement || a instanceof HTMLSelectElement) && !a.closest('[data-grid-indicator]')
}
function onCopyDoc(e: ClipboardEvent) {
  if (e.defaultPrevented || inOtherInput()) return
  if (window.getSelection()?.toString()) return // 화면 글자를 드래그해 복사하는 경우는 기본 동작
  const picked = sel.value.map((i) => rows.value[i]).filter((r): r is GRow => !!r && !r.del && !isBlank(r))
  if (!picked.length) return
  const tsv = picked.map((r) => cols.value.map((c) => (r.vals[c.name] ?? '').replace(/[\t\r\n]+/g, ' ')).join('\t')).join('\n')
  e.preventDefault()
  e.clipboardData?.setData('text/plain', tsv)
  message.success(`${picked.length}행을 복사했습니다. Ctrl+V 하면 마지막 라인에 붙여넣습니다.`)
}
function onPasteDoc(e: ClipboardEvent) {
  if (e.defaultPrevented || inOtherInput()) return // 셀·검색칸 등의 붙여넣기는 건드리지 않는다
  const text = e.clipboardData?.getData('text') ?? ''
  if (!text) return
  e.preventDefault()
  const rs = rows.value
  const s = sel.value
  // 빈 신규 행 하나만 선택했으면 그 행부터, 아니면 마지막 라인 뒤에 추가
  const target = s.length === 1 && rs[s[0]!] && rs[s[0]!]!.id === undefined && isBlank(rs[s[0]!]!) ? s[0]! : appendIndex(rs)
  const n = parseClipboard(text).length
  pasteAt(text, target, 0)
  anchor = target
  sel.value = Array.from({ length: n }, (_, i) => target + i)
  void nextTick(() => refs.get(`${target}:0`)?.scrollIntoView({ block: 'nearest' }))
}
function onKeyDoc(e: KeyboardEvent) {
  if (e.key === 'Escape') sel.value = []
}
function onMouseDownDoc(e: MouseEvent) {
  if (gridRef.value && !gridRef.value.contains(e.target as Node)) sel.value = []
}
const hasSel = computed(() => sel.value.length > 0)
function bindDoc(on: boolean) {
  const f = on ? document.addEventListener.bind(document) : document.removeEventListener.bind(document)
  f('copy', onCopyDoc as EventListener)
  f('paste', onPasteDoc as EventListener)
  f('keydown', onKeyDoc as EventListener)
  f('mousedown', onMouseDownDoc as EventListener)
}
watch(hasSel, (on) => bindDoc(on))
onBeforeUnmount(() => bindDoc(false))

function onKey(e: KeyboardEvent, ri: number, ci: number, isSelect: boolean) {
  if (e.isComposing) return // 한글 조합 중 Enter 는 글자 확정
  if (e.key === 'Enter' && !e.shiftKey) {
    e.preventDefault()
    if (ri + 1 >= rows.value.length) rows.value.push(blank())
    void nextTick(() => focusCell(ri + 1, ci))
  } else if (!isSelect && e.key === 'ArrowDown') {
    e.preventDefault()
    focusCell(ri + 1, ci)
  } else if (!isSelect && e.key === 'ArrowUp') {
    e.preventDefault()
    focusCell(ri - 1, ci)
  }
}

function onBlurCell(ri: number, c: GridColumn, e: FocusEvent) {
  const v = (e.target as HTMLInputElement).value
  const n = normalizeCell(c, v)
  if (n !== v) setCell(ri, c.name, n)
}

const addRows = (n: number) => rows.value.push(...Array.from({ length: n }, () => blank()))
function removeRow(ri: number) {
  const r = rows.value[ri]!
  if (r.id === undefined) rows.value.splice(ri, 1)
  else r.del = !r.del
  if (!rows.value.length || rows.value[rows.value.length - 1]!.id !== undefined) rows.value.push(blank())
}

const pending = computed(() => rows.value.filter((r) => r.del || r.state === 'dirty' || (r.state === 'new' && !isBlank(r))))
const cnt = computed(() => ({
  created: pending.value.filter((r) => !r.del && r.id === undefined).length,
  updated: pending.value.filter((r) => !r.del && r.id !== undefined).length,
  deleted: pending.value.filter((r) => r.del).length,
}))
const hasError = (r: GRow) => !!r.error || !!(r.fieldErrors && Object.keys(r.fieldErrors).length)
function tone(r: GRow) {
  if (r.del) return 'is-del'
  if (hasError(r)) return 'is-bad'
  if (r.state === 'dirty') return 'is-dirty'
  if (r.state === 'new' && !isBlank(r)) return 'is-new'
  return ''
}

async function save() {
  const list = pending.value
  if (!list.length) {
    message.error('저장할 변경 사항이 없습니다.')
    return
  }
  saving.value = true
  try {
    const body: GridSaveRow[] = list.map((r) => {
      if (r.del) return { id: r.id, delete: true }
      const o: GridSaveRow = {}
      cols.value.forEach((c) => (o[c.name] = r.vals[c.name] ?? ''))
      if (r.id !== undefined) o.id = r.id
      return o
    })
    const res = await props.save(body)
    const byKey = new Map<number, GridBulkResult['results'][number]>()
    list.forEach((r, i) => byKey.set(r.key, res.results[i]!))
    rows.value = rows.value
      .map((r) => {
        const out = byKey.get(r.key)
        if (!out) return r
        if (out.ok) {
          if (r.del) return null
          return { ...r, id: out.id ?? r.id, orig: { ...r.vals }, state: 'saved' as State, error: undefined, fieldErrors: undefined }
        }
        return { ...r, error: out.error ?? undefined, fieldErrors: out.fieldErrors ?? undefined }
      })
      .filter((r): r is GRow => r !== null)
    if (res.failed === 0) message.success(`저장 완료: ${res.success}건`)
    else message.error(`저장 ${res.success}건 성공 / ${res.failed}건 실패 — 빨간 행을 확인하세요.`)
    if (res.success > 0) emit('saved')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    saving.value = false
  }
}

function close() {
  if (pending.value.length > 0 && !window.confirm('저장하지 않은 변경 사항이 있습니다. 그리드 입력을 닫을까요?')) return
  emit('close')
}

defineExpose({ pendingCount: () => pending.value.length })
</script>

<template>
  <section class="card grid-editor">
    <div class="ge-head">
      <ClipboardPaste :size="16" class="ge-brand" />
      <p class="ge-help">
        <b>그리드 입력</b> — 엑셀에서 범위를 복사해 원하는 셀에 <kbd>Ctrl</kbd>+<kbd>V</kbd> 하세요. 헤더 행이 포함되어도 됩니다. Enter 로 아래 셀 이동.
        행 번호 앞 <ChevronRight :size="13" class="ge-inline" /> 을 눌러 라인 선택(Shift+클릭 다중 선택, Ctrl+클릭 추가) → <kbd>Ctrl</kbd>+<kbd>C</kbd> 복사 →
        <kbd>Ctrl</kbd>+<kbd>V</kbd> 하면 마지막 라인에 붙여넣습니다.
        <span v-if="sel.length" class="ge-badge info">{{ sel.length }}행 선택</span>
      </p>
      <div class="ge-actions">
        <span v-if="cnt.created" class="ge-badge success">신규 {{ cnt.created }}</span>
        <span v-if="cnt.updated" class="ge-badge warning">수정 {{ cnt.updated }}</span>
        <span v-if="cnt.deleted" class="ge-badge danger">삭제 {{ cnt.deleted }}</span>
        <button type="button" class="ge-btn" :disabled="readonly" @click="addRows(1)"><Plus :size="15" /> 행</button>
        <button type="button" class="ge-btn" :disabled="readonly" @click="addRows(10)"><Plus :size="15" /> 10행</button>
        <button type="button" class="ge-btn primary" :disabled="readonly || saving || !pending.length" @click="save">
          <Save :size="15" /> {{ saving ? '저장 중...' : `저장 (${pending.length})` }}
        </button>
        <button type="button" class="ge-btn ghost" @click="close"><X :size="15" /> 닫기</button>
      </div>
    </div>

    <div v-if="loading" class="ge-loading muted">불러오는 중…</div>
    <div v-else ref="gridRef" class="ge-scroll">
      <table class="ge-table">
        <thead>
          <tr>
            <th class="ge-ind sticky0" aria-label="행 선택" />
            <th class="ge-no sticky1">#</th>
            <th v-for="c in roCols" :key="'ro-' + c.name">{{ c.label }}</th>
            <th v-for="c in cols" :key="c.name" :style="{ minWidth: (c.width ?? 96) + 'px' }">
              {{ c.label }}<span v-if="c.required" class="req"> *</span>
            </th>
            <th class="ge-state">상태</th>
            <th class="ge-del" />
          </tr>
        </thead>
        <tbody>
          <tr v-for="(r, ri) in rows" :key="r.key" :class="[tone(r), { 'is-sel': isSel(ri) }]">
            <td class="ge-ind sticky0">
              <button
                type="button"
                data-grid-indicator
                :aria-label="`${ri + 1}행 선택 (Shift+클릭 다중 선택, Ctrl+C 복사, Ctrl+V 마지막 라인에 붙여넣기)`"
                :aria-pressed="isSel(ri)"
                title="클릭: 라인 선택 · Shift+클릭: 범위 선택 · Ctrl+클릭: 추가/해제 · Ctrl+C 복사 · Ctrl+V 마지막 라인에 붙여넣기"
                @mousedown="(e: MouseEvent) => e.shiftKey && e.preventDefault()"
                @click="(e: MouseEvent) => clickIndicator(e, ri)"
              >
                <ChevronRight :size="15" />
              </button>
            </td>
            <td class="ge-no sticky1">{{ ri + 1 }}</td>
            <td v-for="c in roCols" :key="'ro-' + c.name" class="ge-ro">{{ r.ro[c.name] || '-' }}</td>
            <td v-for="(c, ci) in cols" :key="c.name" class="ge-cell">
              <select
                v-if="c.type === 'select' || c.type === 'yn'"
                :ref="(el) => setRef(ri, ci, el)"
                :value="c.type === 'yn' ? r.vals[c.name] || 'N' : r.vals[c.name]"
                :class="{ bad: r.fieldErrors?.[c.name] }"
                :title="r.fieldErrors?.[c.name]"
                :aria-label="`${ri + 1}행 ${c.label}`"
                :disabled="r.del || readonly"
                @change="(e: Event) => setCell(ri, c.name, (e.target as HTMLSelectElement).value)"
                @keydown="(e: KeyboardEvent) => onKey(e, ri, ci, true)"
                @paste="(e: ClipboardEvent) => onPaste(e, ri, ci)"
                @focus="sel = []"
              >
                <template v-if="c.type === 'yn'">
                  <option value="Y">예</option>
                  <option value="N">아니오</option>
                </template>
                <template v-else>
                  <option value="" />
                  <option v-if="r.vals[c.name] && !c.options?.some((o) => o.value === r.vals[c.name])" :value="r.vals[c.name]">{{ r.vals[c.name] }}</option>
                  <option v-for="o in c.options" :key="o.value" :value="o.value">{{ o.label }}</option>
                </template>
              </select>
              <input
                v-else
                :ref="(el) => setRef(ri, ci, el)"
                type="text"
                :inputmode="c.type === 'number' ? 'decimal' : undefined"
                autocomplete="off"
                :placeholder="c.placeholder ?? (c.type === 'date' ? 'YYYY-MM-DD' : undefined)"
                :value="r.vals[c.name]"
                :class="{ bad: r.fieldErrors?.[c.name], num: c.type === 'number' }"
                :title="r.fieldErrors?.[c.name]"
                :aria-label="`${ri + 1}행 ${c.label}`"
                :disabled="r.del || readonly"
                @input="(e: Event) => setCell(ri, c.name, (e.target as HTMLInputElement).value)"
                @blur="(e: FocusEvent) => onBlurCell(ri, c, e)"
                @keydown="(e: KeyboardEvent) => onKey(e, ri, ci, false)"
                @paste="(e: ClipboardEvent) => onPaste(e, ri, ci)"
                @focus="sel = []"
              />
            </td>
            <td class="ge-state">
              <span v-if="hasError(r)" class="st bad" :title="r.error"><CircleAlert :size="13" /> 오류</span>
              <span v-else-if="r.del" class="st bad">삭제</span>
              <span v-else-if="r.state === 'saved'" class="st good"><CircleCheck :size="13" /> 저장됨</span>
              <span v-else-if="r.state === 'dirty'" class="st warn">수정</span>
              <span v-else-if="r.state === 'new' && !isBlank(r)" class="st good">신규</span>
            </td>
            <td class="ge-del">
              <button type="button" :aria-label="r.del ? '삭제 취소' : '행 삭제'" :disabled="readonly" @click="removeRow(ri)">
                <Undo2 v-if="r.del" :size="15" />
                <Trash2 v-else :size="15" />
              </button>
            </td>
          </tr>
        </tbody>
      </table>
      <ul v-if="rows.some((r) => r.error)" class="ge-errors">
        <template v-for="(r, i) in rows" :key="r.key">
          <li v-if="r.error">
            {{ i + 1 }}행: {{ r.error }}<template v-if="r.fieldErrors && Object.keys(r.fieldErrors).length"> — {{ Object.entries(r.fieldErrors).map(([k, v]) => `${cols.find((c) => c.name === k)?.label ?? k}: ${v}`).join(', ') }}</template>
          </li>
        </template>
      </ul>
    </div>
  </section>
</template>

<style scoped>
.grid-editor {
  overflow: hidden;
  padding: 0;
}
.ge-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  padding: 12px;
  border-bottom: 1px solid var(--border);
  background: color-mix(in srgb, var(--brand, #4f46e5) 6%, transparent);
}
.ge-brand {
  color: var(--brand, #4f46e5);
}
.ge-help {
  margin: 0;
  font-size: 13px;
  flex: 1 1 520px;
  line-height: 1.6;
}
.ge-inline {
  vertical-align: text-bottom;
  color: var(--brand, #4f46e5);
}
kbd {
  border: 1px solid var(--border);
  border-radius: 4px;
  background: var(--surface-2, #f1f5f9);
  padding: 0 4px;
  font-size: 11.5px;
}
.ge-actions {
  margin-left: auto;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}
.ge-badge {
  display: inline-flex;
  align-items: center;
  border-radius: 999px;
  padding: 1px 8px;
  font-size: 12px;
  font-weight: 600;
  margin-left: 6px;
}
.ge-badge.info {
  background: color-mix(in srgb, var(--brand, #4f46e5) 14%, transparent);
  color: var(--brand, #4f46e5);
}
.ge-badge.success {
  background: color-mix(in srgb, #16a34a 14%, transparent);
  color: #15803d;
}
.ge-badge.warning {
  background: color-mix(in srgb, #d97706 16%, transparent);
  color: #b45309;
}
.ge-badge.danger {
  background: color-mix(in srgb, #dc2626 14%, transparent);
  color: #b91c1c;
}
.ge-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 30px;
  padding: 0 10px;
  border-radius: 8px;
  border: 1px solid var(--border);
  background: var(--surface, #fff);
  color: inherit;
  font: inherit;
  font-size: 13px;
  cursor: pointer;
}
.ge-btn:hover:not(:disabled) {
  border-color: var(--brand, #4f46e5);
  color: var(--brand, #4f46e5);
}
.ge-btn.primary {
  background: var(--brand, #4f46e5);
  border-color: var(--brand, #4f46e5);
  color: #fff;
}
.ge-btn.primary:hover:not(:disabled) {
  color: #fff;
  filter: brightness(1.08);
}
.ge-btn.ghost {
  border-color: transparent;
  background: transparent;
}
.ge-btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}
.ge-loading {
  padding: 24px;
  font-size: 13px;
}
.ge-scroll {
  max-height: 60vh;
  overflow: auto;
}
.ge-table {
  width: 100%;
  border-collapse: separate;
  border-spacing: 0;
  font-size: 13px;
}
.ge-table thead {
  position: sticky;
  top: 0;
  z-index: 20;
}
.ge-table th {
  background: var(--surface-2, #f1f5f9);
  color: var(--text-2, #64748b);
  font-size: 12px;
  font-weight: 600;
  text-align: left;
  white-space: nowrap;
  padding: 8px 10px;
  border-bottom: 1px solid var(--border);
}
.ge-table td {
  border-bottom: 1px solid var(--border);
  background: var(--surface, #fff);
}
.req {
  color: #dc2626;
}
.sticky0 {
  position: sticky;
  left: 0;
  z-index: 10;
}
.sticky1 {
  position: sticky;
  left: 28px;
  z-index: 10;
}
thead .sticky0,
thead .sticky1 {
  z-index: 30;
}
.ge-ind {
  width: 28px;
  min-width: 28px;
  padding: 0 !important;
}
.ge-ind button {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 100%;
  height: 36px;
  border: 0;
  background: transparent;
  color: color-mix(in srgb, var(--text-2, #64748b) 45%, transparent);
  cursor: pointer;
}
.ge-ind button:hover,
.is-sel .ge-ind button {
  color: var(--brand, #4f46e5);
  background: color-mix(in srgb, var(--brand, #4f46e5) 10%, transparent);
}
.ge-no {
  width: 40px;
  text-align: center !important;
  color: var(--text-2, #64748b);
  font-size: 12px;
  padding: 4px 8px;
}
.ge-ro {
  white-space: nowrap;
  padding: 4px 10px;
  color: var(--text-2, #64748b);
}
.ge-cell {
  padding: 2px;
}
.ge-cell input,
.ge-cell select {
  width: 100%;
  height: 32px;
  border: 1px solid transparent;
  border-radius: 6px;
  background: transparent;
  padding: 0 8px;
  font: inherit;
  font-size: 13px;
  color: inherit;
  outline: none;
}
.ge-cell input:hover:not(:disabled),
.ge-cell select:hover:not(:disabled) {
  border-color: var(--border);
}
.ge-cell input:focus,
.ge-cell select:focus {
  border-color: var(--brand, #4f46e5);
  box-shadow: 0 0 0 2px color-mix(in srgb, var(--brand, #4f46e5) 25%, transparent);
}
.ge-cell input.num {
  text-align: right;
  font-variant-numeric: tabular-nums;
}
.ge-cell .bad {
  border-color: #dc2626 !important;
  box-shadow: 0 0 0 1px #dc2626;
}
.ge-state {
  width: 84px;
  text-align: center !important;
  font-size: 12px;
}
.st {
  display: inline-flex;
  align-items: center;
  gap: 3px;
}
.st.bad {
  color: #dc2626;
}
.st.good {
  color: #16a34a;
}
.st.warn {
  color: #d97706;
}
.ge-del {
  width: 40px;
  text-align: center;
}
.ge-del button {
  border: 0;
  background: transparent;
  color: var(--text-2, #64748b);
  border-radius: 6px;
  padding: 4px;
  cursor: pointer;
}
.ge-del button:hover:not(:disabled) {
  color: #dc2626;
  background: var(--surface-2, #f1f5f9);
}
tr.is-new td {
  background: color-mix(in srgb, #16a34a 5%, var(--surface, #fff));
}
tr.is-dirty td {
  background: color-mix(in srgb, #d97706 9%, var(--surface, #fff));
}
tr.is-bad td {
  background: color-mix(in srgb, #dc2626 6%, var(--surface, #fff));
}
tr.is-del td {
  background: color-mix(in srgb, #dc2626 10%, var(--surface, #fff));
  opacity: 0.6;
  text-decoration: line-through;
}
tr.is-sel td {
  background: color-mix(in srgb, var(--brand, #4f46e5) 10%, var(--surface, #fff));
}
tr.is-sel td:first-child {
  box-shadow: inset 2px 0 0 var(--brand, #4f46e5);
}
.ge-errors {
  list-style: none;
  margin: 0;
  padding: 10px 12px;
  border-top: 1px solid var(--border);
  background: color-mix(in srgb, #dc2626 5%, transparent);
  color: #b91c1c;
  font-size: 12px;
  display: grid;
  gap: 4px;
}
</style>

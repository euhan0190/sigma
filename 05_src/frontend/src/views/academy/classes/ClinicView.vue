<script setup lang="ts">
import { computed, h, onMounted, ref, watch } from 'vue'
import {
  NButton,
  NCheckbox,
  NDataTable,
  NDatePicker,
  NEmpty,
  NInput,
  NInputNumber,
  NModal,
  NPopconfirm,
  NRadioButton,
  NRadioGroup,
  NSelect,
  NSwitch,
  NTabPane,
  NTabs,
  NTimePicker,
  NTooltip,
  useMessage,
  type DataTableColumns,
  type DataTableRowKey,
} from 'naive-ui'
import { ChevronLeft, ChevronRight, LayoutGrid, Plus, RotateCcw, Save, Send, Trash2 } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { listStudents, type StudentRow } from '@/api/academy'
import {
  CLINIC_ATTENDANCE,
  CLINIC_STATUS,
  cancelClinicBooking,
  confirmClinicBookings,
  createClinicBooking,
  deleteClinicBooking,
  getClinicBoard,
  getClinicLayout,
  getClinicSettings,
  getClinicOpenHours,
  saveClinicOpenHours,
  CLINIC_UNIT_MINUTES,
  renderClinicMessage,
  saveClinicLayout,
  saveClinicSettings,
  unconfirmClinicBooking,
  updateClinicBooking,
  type ClinicBoard,
  type ClinicBooking,
  type ClinicDesk,
  type ClinicOpenHours,
  type ClinicSetting,
  type DeskKind,
  LABEL_PRESETS,
  type NotifyTarget,
} from '@/api/clinic'
import { dayjs } from '@/utils/format'

/**
 * 수업 관리 > 클리닉
 *  - 신청 현황: 날짜·시간별 책상 배치도에 신청한 학생 이름, 목록에서 확정(+확정 문자)·시간 조정·대신 신청·취소, 등하원 기록으로 본 참석 여부
 *  - 신청 가능 요일: 요일만 고른다. 학부모는 그 요일 수업시간표 범위(첫 수업 시작 ~ 마지막 수업 끝)에서 30분 단위로 신청한다
 *  - 책상 배치: 행·열 격자에 책상을 놓고 마우스로 끌어 옮긴다 (번호 지정)
 *  - 확정 문자·설정: 학부모 포털 신청 열기, 확정 문자 본문·받는 사람
 */
const message = useMessage()
const tab = ref<'board' | 'slots' | 'layout' | 'settings'>('board')
const err = (e: unknown) => message.error(e instanceof Error ? e.message : String(e))
const fmtDay = (d: string) => dayjs(d).format('M/D (dd)')

// ---------------------------------------------------------------------
// 신청 현황
// ---------------------------------------------------------------------
const day = ref(dayjs().format('YYYY-MM-DD'))
const dayTs = computed({
  get: () => dayjs(day.value).valueOf(),
  set: (v: number) => (day.value = dayjs(v).format('YYYY-MM-DD')),
})
const mode = ref<'day' | 'pending'>('day')
const withCanceled = ref(false)
const board = ref<ClinicBoard | null>(null)
const pending = ref<ClinicBooking[]>([])
const hour = ref<string | null>(null)
const checked = ref<DataTableRowKey[]>([])
const loading = ref(false)

async function loadBoard() {
  loading.value = true
  try {
    const [b, p] = await Promise.all([
      getClinicBoard(day.value, day.value, withCanceled.value),
      getClinicBoard(dayjs().format('YYYY-MM-DD'), dayjs().add(90, 'day').format('YYYY-MM-DD')),
    ])
    board.value = b
    pending.value = p.bookings.filter((x) => x.status === 'REQUESTED')
    if (!hour.value || !hours.value.includes(hour.value)) {
      hour.value = hours.value.find((t) => b.bookings.some((x) => x.startTime <= t && x.endTime > t)) ?? hours.value[0] ?? null
    }
    checked.value = checked.value.filter((k) => rows.value.some((r) => r.id === k))
  } catch (e) {
    err(e)
  } finally {
    loading.value = false
  }
}
watch([day, withCanceled], loadBoard)

const UNIT = CLINIC_UNIT_MINUTES
const toMin = (t: string) => Number(t.slice(0, 2)) * 60 + Number(t.slice(3, 5))
const fromMin = (m: number) => `${String(Math.floor(m / 60)).padStart(2, '0')}:${String(m % 60).padStart(2, '0')}`
/** 그날 신청 가능 시각(30분 단위) + 신청이 걸친 시각 */
const hours = computed(() => {
  const set = new Set<string>()
  board.value?.slots.forEach((s) => set.add(s.startTime))
  board.value?.bookings.forEach((b) => {
    for (let x = Math.floor(toMin(b.startTime) / UNIT) * UNIT; x < toMin(b.endTime); x += UNIT) set.add(fromMin(x))
  })
  return [...set].sort()
})
const openHours = computed(() => new Set(board.value?.slots.map((s) => s.startTime)))
const overlapping = (t: string) => {
  const s = toMin(t)
  return board.value?.bookings.filter((b) => b.status !== 'CANCELED' && toMin(b.startTime) < s + UNIT && toMin(b.endTime) > s) ?? []
}
/** 선택한 시간(30분)과 겹치는 신청 */
const inHour = computed(() => (hour.value ? overlapping(hour.value) : []))
const countAt = (t: string) => overlapping(t).length
const cells = computed(() => {
  const st = board.value?.setting
  if (!st) return []
  const list: { row: number; col: number; desk: ClinicDesk | null; bookings: ClinicBooking[] }[] = []
  for (let r = 0; r < st.gridRows; r++)
    for (let c = 0; c < st.gridCols; c++) {
      const desk = board.value!.desks.find((d) => d.row === r && d.col === c) ?? null
      list.push({ row: r, col: c, desk, bookings: desk && desk.kind === 'DESK' ? inHour.value.filter((b) => b.deskId === desk.id) : [] })
    }
  return list
})
const noDesk = computed(() => inHour.value.filter((b) => !b.deskId))

const rows = computed(() => {
  if (mode.value === 'pending') return pending.value
  return board.value?.bookings ?? []
})

const columns = computed<DataTableColumns<ClinicBooking>>(() => [
  { type: 'selection', disabled: (r) => r.status !== 'REQUESTED' },
  ...(mode.value === 'pending' ? [{ title: '날짜', key: 'date', width: 90, render: (r: ClinicBooking) => fmtDay(r.date) }] : []),
  { title: '시간', key: 'time', width: 110, render: (r) => `${r.startTime}~${r.endTime}` },
  { title: '책상', key: 'deskNo', width: 64, render: (r) => (r.deskNo != null ? `${r.deskNo}번` : '-') },
  {
    title: '학생',
    key: 'studentName',
    render: (r) => h('span', [h('b', r.studentName), h('span', { class: 'muted' }, ` ${r.grade ?? ''} · ${r.studentNo}`)]),
  },
  { title: '신청', key: 'source', width: 70, render: (r) => (r.source === 'PORTAL' ? '포털' : '선생님') },
  { title: '상태', key: 'status', width: 80, render: (r) => h(StatusBadge, { tone: CLINIC_STATUS[r.status].tone, label: CLINIC_STATUS[r.status].label }) },
  {
    title: '참석',
    key: 'attendance',
    width: 90,
    render: (r) =>
      r.attendance
        ? h(NTooltip, { disabled: !r.checkins }, { trigger: () => h(StatusBadge, { tone: CLINIC_ATTENDANCE[r.attendance!].tone, label: CLINIC_ATTENDANCE[r.attendance!].label }), default: () => r.checkins })
        : '-',
  },
  { title: '메모', key: 'memo', ellipsis: { tooltip: true } },
  {
    title: '',
    key: 'actions',
    width: 250,
    render: (r) =>
      h('div', { class: 'row', style: 'gap:4px;justify-content:flex-end' }, [
        r.status === 'REQUESTED' ? h(NButton, { size: 'tiny', type: 'primary', onClick: () => openConfirm([r.id]) }, () => '확정') : null,
        r.status === 'CONFIRMED' ? h(NButton, { size: 'tiny', secondary: true, onClick: () => run(() => unconfirmClinicBooking(r.id), '확정을 되돌렸습니다') }, () => '확정취소') : null,
        r.status !== 'CANCELED' ? h(NButton, { size: 'tiny', secondary: true, onClick: () => openEdit(r) }, () => '조정') : null,
        r.status !== 'CANCELED'
          ? h(NPopconfirm, { onPositiveClick: () => run(() => cancelClinicBooking(r.id), '취소했습니다') }, { trigger: () => h(NButton, { size: 'tiny', quaternary: true }, () => '취소'), default: () => `${r.studentName} 학생 신청을 취소할까요?` })
          : h(NPopconfirm, { onPositiveClick: () => run(() => deleteClinicBooking(r.id), '삭제했습니다') }, { trigger: () => h(NButton, { size: 'tiny', quaternary: true }, () => '삭제'), default: () => '취소된 신청을 지울까요?' }),
      ]),
  },
])

async function run(fn: () => Promise<unknown>, ok: string) {
  try {
    await fn()
    message.success(ok)
    await loadBoard()
  } catch (e) {
    err(e)
  }
}

// 확정 (+문자)
const confirmShow = ref(false)
const confirmIds = ref<string[]>([])
const confirmSend = ref(true)
const confirmContent = ref('')
const confirmTargets = computed(() => [...(board.value?.bookings ?? []), ...pending.value].filter((b, i, all) => confirmIds.value.includes(b.id) && all.findIndex((x) => x.id === b.id) === i))
const confirmStudents = computed(() => new Set(confirmTargets.value.map((b) => b.studentId)).size)
const confirmPreview = computed(() => {
  const first = confirmTargets.value[0]
  if (!first) return ''
  return renderClinicMessage(confirmContent.value, '(학원명)', confirmTargets.value.filter((b) => b.studentId === first.studentId))
})
function openConfirm(ids: string[]) {
  if (!ids.length) return
  confirmIds.value = ids
  confirmSend.value = board.value?.setting.notifyOnConfirm ?? true
  confirmContent.value = board.value?.setting.confirmContent ?? ''
  confirmShow.value = true
}
async function doConfirm() {
  try {
    const r = await confirmClinicBookings(confirmIds.value, confirmSend.value, confirmContent.value)
    confirmShow.value = false
    message.success(`${r.confirmed}건 확정${confirmSend.value ? ` · 문자 ${r.messagesQueued}건 발송 요청` : ''}`)
    r.skipped.forEach((s) => message.warning(`문자 미발송 — ${s}`, { duration: 6000 }))
    checked.value = []
    await loadBoard()
  } catch (e) {
    err(e)
  }
}

// 대신 신청 / 시간 조정
const edit = ref<{ id: string | null; studentId: string | null; studentName: string; date: number; startTime: string; endTime: string; deskId: string | null; memo: string; confirm: boolean; sendMessage: boolean } | null>(null)
const editBoard = ref<ClinicBoard | null>(null)
const students = ref<StudentRow[]>([])
const studentOptions = computed(() => students.value.filter((s) => s.status !== 'WITHDRAWN').map((s) => ({ label: `${s.name} (${s.grade || '-'} · ${s.studentNo})`, value: s.id })))
function openCreate(preset: { deskId?: string | null; startTime?: string } = {}) {
  const start = preset.startTime ?? hour.value ?? '15:00'
  edit.value = {
    id: null,
    studentId: null,
    studentName: '',
    date: dayjs(day.value).valueOf(),
    startTime: start,
    endTime: `${String(Number(start.slice(0, 2)) + 1).padStart(2, '0')}:${start.slice(3, 5)}`,
    deskId: preset.deskId ?? null,
    memo: '',
    confirm: true,
    sendMessage: board.value?.setting.notifyOnConfirm ?? true,
  }
  if (!students.value.length) listStudents().then((s) => (students.value = s)).catch(err)
}
function openEdit(b: ClinicBooking) {
  edit.value = { id: b.id, studentId: b.studentId, studentName: b.studentName, date: dayjs(b.date).valueOf(), startTime: b.startTime, endTime: b.endTime, deskId: b.deskId, memo: b.memo ?? '', confirm: false, sendMessage: false }
}
const editDate = computed(() => (edit.value ? dayjs(edit.value.date).format('YYYY-MM-DD') : ''))
watch(editDate, async (d) => {
  if (!d) return
  editBoard.value = d === day.value && board.value ? board.value : await getClinicBoard(d, d).catch(() => null)
})
/** 고른 시간에 다른 학생이 쓰는 책상은 고를 수 없다 */
const deskOptions = computed(() => {
  const e = edit.value
  const b = editBoard.value
  if (!e || !b) return []
  const s = toMin(e.startTime || '00:00')
  const t = toMin(e.endTime || '00:00')
  return b.desks.filter((d) => d.kind === 'DESK').map((d) => {
    const who = b.bookings.find((x) => x.deskId === d.id && x.id !== e.id && x.status !== 'CANCELED' && toMin(x.startTime) < t && toMin(x.endTime) > s)
    return { label: who ? `${d.deskNo}번 (${who.studentName} ${who.startTime}~${who.endTime})` : `${d.deskNo}번`, value: d.id!, disabled: !!who }
  })
})
async function saveEdit() {
  const e = edit.value!
  if (!e.id && !e.studentId) return message.warning('학생을 고르세요')
  const body = { studentId: e.studentId ?? undefined, date: editDate.value, startTime: e.startTime, endTime: e.endTime, deskId: e.deskId, memo: e.memo, confirm: e.confirm, sendMessage: e.confirm && e.sendMessage }
  try {
    if (e.id) {
      await updateClinicBooking(e.id, body)
      message.success('조정했습니다')
    } else {
      const r = await createClinicBooking(body)
      message.success(e.confirm ? `신청·확정했습니다${r.messagesQueued ? ' (문자 발송 요청)' : ''}` : '신청했습니다')
      r.skipped?.forEach((s) => message.warning(`문자 미발송 — ${s}`, { duration: 6000 }))
    }
    edit.value = null
    if (editDate.value !== day.value) day.value = editDate.value
    else await loadBoard()
  } catch (x) {
    err(x)
  }
}

function clickCell(c: { desk: ClinicDesk | null; bookings: ClinicBooking[] }) {
  if (!c.desk || c.desk.kind === 'LABEL') return
  if (c.bookings.length) openEdit(c.bookings[0])
  else openCreate({ deskId: c.desk.id, startTime: hour.value ?? undefined })
}

// ---------------------------------------------------------------------
// 신청 가능 시간
// ---------------------------------------------------------------------
/** ISO 요일 1=월 ~ 7=일 */
const WEEK_ISO = ['', '월', '화', '수', '목', '금', '토', '일']
// 요일마다 신청 받기(켜기/끄기)와 시간 from ~ to (30분 단위). 끈 요일은 신청을 받지 않는다
type DayForm = { dayOfWeek: number; open: boolean; startTime: string; endTime: string; suggestStart: string; suggestEnd: string }
const dayForms = ref<DayForm[]>([])
const openSaving = ref(false)
const openDirty = ref(false)
/** 06:00 ~ 23:30, 30분 간격 */
const TIME_OPTIONS = Array.from({ length: 36 }, (_, i) => {
  const m = 6 * 60 + i * 30
  const v = `${String(Math.floor(m / 60)).padStart(2, '0')}:${String(m % 60).padStart(2, '0')}`
  return { label: v, value: v }
})
function applyOpenHours(r: ClinicOpenHours) {
  const byDay = new Map(r.open.map((h) => [h.dayOfWeek, h]))
  const suggest = new Map(r.suggested.map((h) => [h.dayOfWeek, h]))
  dayForms.value = [1, 2, 3, 4, 5, 6, 7].map((d) => {
    const o = byDay.get(d)
    const s = suggest.get(d)
    const ss = s?.startTime ?? '14:00'
    const se = s?.endTime ?? '22:00'
    return { dayOfWeek: d, open: !!o, startTime: o?.startTime ?? ss, endTime: o?.endTime ?? se, suggestStart: ss, suggestEnd: se }
  })
  openDirty.value = false
}
async function loadOpenHours() {
  try {
    applyOpenHours(await getClinicOpenHours())
  } catch (e) {
    err(e)
  }
}
const markOpenDirty = () => (openDirty.value = true)
function fitToSchedule(f: DayForm) {
  f.startTime = f.suggestStart
  f.endTime = f.suggestEnd
  openDirty.value = true
}
async function saveOpenHours() {
  const open = dayForms.value.filter((f) => f.open)
  const wrong = open.find((f) => toMin(f.endTime) <= toMin(f.startTime))
  if (wrong) return message.warning(`${WEEK_ISO[wrong.dayOfWeek]}요일 끝 시각은 시작 시각보다 늦어야 합니다.`)
  openSaving.value = true
  try {
    const r = await saveClinicOpenHours(open.map((f) => ({ dayOfWeek: f.dayOfWeek, startTime: f.startTime, endTime: f.endTime })))
    applyOpenHours(r)
    message.success(r.open.length ? `신청 가능 시간을 저장했습니다 (${r.open.map((h) => `${WEEK_ISO[h.dayOfWeek]} ${h.startTime}~${h.endTime}`).join(', ')})` : '클리닉 신청을 모든 요일 닫았습니다')
    await loadBoard()
  } catch (e) {
    err(e)
  } finally {
    openSaving.value = false
  }
}
const slotCount = (h: { startTime: string; endTime: string }) => Math.max(0, (toMin(h.endTime) - toMin(h.startTime)) / UNIT)

// ---------------------------------------------------------------------
// 책상 배치 (끌어 옮기기 · 빈 칸 클릭으로 추가 · 책상 선택 후 빈 칸 클릭으로 옮기기)
// ---------------------------------------------------------------------
const layout = ref<{ gridRows: number; gridCols: number; desks: ClinicDesk[] }>({ gridRows: 3, gridCols: 3, desks: [] })
const layoutDirty = ref(false)
const picked = ref<ClinicDesk | null>(null)
const dragging = ref<ClinicDesk | null>(null)
async function loadLayout() {
  try {
    const l = await getClinicLayout()
    layout.value = { gridRows: l.gridRows, gridCols: l.gridCols, desks: l.desks.map((d) => ({ ...d })) }
    layoutDirty.value = false
    picked.value = null
  } catch (e) {
    err(e)
  }
}
const deskAt = (r: number, c: number) => layout.value.desks.find((d) => d.row === r && d.col === c) ?? null
const outside = computed(() => layout.value.desks.filter((d) => d.row >= layout.value.gridRows || d.col >= layout.value.gridCols))
const deskCount = computed(() => layout.value.desks.filter((d) => d.kind === 'DESK').length)
const dupNos = computed(() => {
  const seen = new Map<number, number>()
  layout.value.desks.forEach((d) => {
    if (d.kind === 'DESK' && d.deskNo != null) seen.set(d.deskNo, (seen.get(d.deskNo) ?? 0) + 1)
  })
  return new Set([...seen.entries()].filter(([, n]) => n > 1).map(([k]) => k))
})
const nextNo = () => Math.max(0, ...layout.value.desks.map((d) => d.deskNo ?? 0)) + 1
/** 빈 칸을 누르면 놓을 것: 책상 또는 텍스트(선생님 책상·칠판·출입문 등, 신청 불가) */
const placeKind = ref<DeskKind>('DESK')
const placeLabel = ref('선생님 책상')
const cellName = (d: ClinicDesk) => (d.kind === 'LABEL' ? (d.label ?? '') : `${d.deskNo}번`)
function setKind(d: ClinicDesk, kind: DeskKind) {
  if (d.kind === kind) return
  d.kind = kind
  if (kind === 'LABEL') {
    d.deskNo = null
    d.label = d.label || placeLabel.value || '텍스트'
  } else {
    d.label = null
    d.deskNo = nextNo()
  }
  layoutDirty.value = true
}
function setLabel(d: ClinicDesk, t: string) {
  d.label = t
  layoutDirty.value = true
}
function moveTo(d: ClinicDesk, r: number, c: number) {
  const other = deskAt(r, c)
  if (other === d) return
  if (other) {
    // 책상끼리 자리 바꾸기
    other.row = d.row
    other.col = d.col
  }
  d.row = r
  d.col = c
  layoutDirty.value = true
}
function cellClick(r: number, c: number) {
  const d = deskAt(r, c)
  if (d) {
    picked.value = picked.value === d ? null : d
    return
  }
  if (picked.value) {
    moveTo(picked.value, r, c)
    return
  }
  const label = placeLabel.value.trim()
  if (placeKind.value === 'LABEL' && !label) {
    message.warning('놓을 텍스트를 입력하세요')
    return
  }
  const nd: ClinicDesk =
    placeKind.value === 'LABEL'
      ? { id: null, kind: 'LABEL', deskNo: null, label: label.slice(0, 20), row: r, col: c }
      : { id: null, kind: 'DESK', deskNo: nextNo(), label: null, row: r, col: c }
  layout.value.desks.push(nd)
  picked.value = nd
  layoutDirty.value = true
}
function onDrop(r: number, c: number) {
  if (dragging.value) moveTo(dragging.value, r, c)
  dragging.value = null
}
function layoutCellClass(r: number, c: number) {
  const d = deskAt(r, c)
  return {
    desk: d?.kind === 'DESK',
    label: d?.kind === 'LABEL',
    picked: !!d && d === picked.value,
    dup: d?.kind === 'DESK' && d.deskNo != null && dupNos.value.has(d.deskNo),
  }
}
function removePicked() {
  if (!picked.value) return
  layout.value.desks = layout.value.desks.filter((d) => d !== picked.value)
  picked.value = null
  layoutDirty.value = true
}
function renumber() {
  ;[...layout.value.desks].filter((d) => d.kind === 'DESK').sort((a, b) => a.row - b.row || a.col - b.col).forEach((d, i) => (d.deskNo = i + 1))
  layoutDirty.value = true
}
function fillAll() {
  for (let r = 0; r < layout.value.gridRows; r++) for (let c = 0; c < layout.value.gridCols; c++) if (!deskAt(r, c)) layout.value.desks.push({ id: null, kind: 'DESK', deskNo: nextNo(), label: null, row: r, col: c })
  layoutDirty.value = true
}
async function saveLayout() {
  if (outside.value.length) return message.warning(`${outside.value.map(cellName).join(', ')}이(가) 격자 밖에 있습니다. 행·열을 늘리거나 지우세요`)
  if (layout.value.desks.some((d) => (d.kind === 'LABEL' ? !d.label?.trim() : d.deskNo == null))) return message.warning('번호가 없는 책상이나 글자가 없는 텍스트 칸이 있습니다')
  if (dupNos.value.size) return message.warning(`${[...dupNos.value].join(', ')}번이 겹칩니다`)
  try {
    await saveClinicLayout(layout.value)
    message.success('책상 배치를 저장했습니다')
    await loadLayout()
    await loadBoard()
  } catch (e) {
    err(e)
  }
}

// ---------------------------------------------------------------------
// 확정 문자·설정
// ---------------------------------------------------------------------
const setting = ref<ClinicSetting | null>(null)
const VARS = ['학생명', '학원명', '일정', '날짜', '시간', '책상']
const varTag = (v: string) => '#' + '{' + v + '}'
const settingPreview = computed(() =>
  setting.value
    ? renderClinicMessage(setting.value.confirmContent, '(학원명)', [
        { id: '1', studentId: 's', studentName: '홍길동', studentNo: '1', grade: null, deskId: null, deskNo: 3, date: dayjs().add(1, 'day').format('YYYY-MM-DD'), startTime: '15:00', endTime: '16:00', status: 'CONFIRMED', source: 'PORTAL', memo: null, confirmedAt: null, createdAt: '', attendance: null, checkins: null },
        { id: '2', studentId: 's', studentName: '홍길동', studentNo: '1', grade: null, deskId: null, deskNo: 3, date: dayjs().add(1, 'day').format('YYYY-MM-DD'), startTime: '16:00', endTime: '17:00', status: 'CONFIRMED', source: 'PORTAL', memo: null, confirmedAt: null, createdAt: '', attendance: null, checkins: null },
      ])
    : '',
)
async function loadSetting() {
  setting.value = await getClinicSettings().catch((e) => (err(e), null))
}
async function saveSetting() {
  if (!setting.value) return
  try {
    // 신청 가능 시간은 '신청 가능 시간' 탭에서 따로 저장한다
    setting.value = await saveClinicSettings(setting.value)
    message.success('저장했습니다')
    await loadBoard()
  } catch (e) {
    err(e)
  }
}
const TARGETS: { value: NotifyTarget; label: string }[] = [
  { value: 'GUARDIAN', label: '보호자' },
  { value: 'STUDENT', label: '학생 본인' },
  { value: 'BOTH', label: '둘 다' },
]

watch(tab, (t) => {
  if (t === 'slots') loadOpenHours()
  if (t === 'layout') loadLayout()
  if (t === 'settings') loadSetting()
})
onMounted(loadBoard)
</script>

<template>
  <div class="page">
    <PageHeader title="클리닉" description="학부모 포털에서 받은 클리닉 신청을 책상 배치도로 확인하고 확정합니다. 확정하면 일정 문자를 보냅니다.">
      <NButton type="primary" @click="openCreate()"><template #icon><Plus :size="16" /></template>대신 신청</NButton>
    </PageHeader>

    <NTabs v-model:value="tab" type="line" animated>
      <!-- 신청 현황 -->
      <NTabPane name="board" tab="신청 현황">
        <div v-if="board && !board.setting.portalOpen" class="notice">학부모 포털 신청이 닫혀 있습니다. '확정 문자·설정' 탭에서 열 수 있습니다.</div>
        <div class="toolbar">
          <div class="row">
            <NButton quaternary circle aria-label="전날" @click="day = dayjs(day).subtract(1, 'day').format('YYYY-MM-DD')"><ChevronLeft :size="16" /></NButton>
            <NDatePicker v-model:value="dayTs" type="date" style="width: 150px" />
            <NButton quaternary circle aria-label="다음날" @click="day = dayjs(day).add(1, 'day').format('YYYY-MM-DD')"><ChevronRight :size="16" /></NButton>
            <NButton size="small" secondary @click="day = dayjs().format('YYYY-MM-DD')">오늘</NButton>
          </div>
          <div class="row">
            <NButton :type="mode === 'pending' ? 'warning' : 'default'" secondary size="small" @click="mode = mode === 'pending' ? 'day' : 'pending'">확정 대기 {{ pending.length }}건{{ mode === 'pending' ? ' · 날짜별 보기로' : '' }}</NButton>
            <NCheckbox v-model:checked="withCanceled">취소 포함</NCheckbox>
          </div>
        </div>

        <div v-if="mode === 'day'" class="board-wrap">
          <section class="card seat">
            <div class="between">
              <div class="card-title">{{ fmtDay(day) }} 책상 배치</div>
              <span class="muted small">빈 책상을 누르면 대신 신청, 이름을 누르면 조정</span>
            </div>
            <div v-if="hours.length" class="hours">
              <button v-for="t in hours" :key="t" type="button" class="hour" :class="{ on: t === hour, closed: !openHours.has(t) }" @click="hour = t">
                {{ t }}<b v-if="countAt(t)">{{ countAt(t) }}</b>
              </button>
            </div>
            <NEmpty v-else description="이날은 신청 가능 요일이 아니고 신청도 없습니다" style="padding: 20px 0" />
            <template v-if="hour && board">
              <NEmpty v-if="!board.desks.some((d) => d.kind === 'DESK')" description="책상 배치를 먼저 만드세요" style="padding: 20px 0">
                <template #extra><NButton size="small" @click="tab = 'layout'">책상 배치</NButton></template>
              </NEmpty>
              <div v-else class="grid" :style="{ gridTemplateColumns: `repeat(${board.setting.gridCols}, minmax(72px, 1fr))` }">
                <div
                  v-for="c in cells"
                  :key="`${c.row}-${c.col}`"
                  class="cell"
                  :class="{ desk: c.desk?.kind === 'DESK', label: c.desk?.kind === 'LABEL', req: c.bookings.some((b) => b.status === 'REQUESTED'), ok: c.bookings.length && c.bookings.every((b) => b.status === 'CONFIRMED') }"
                  @click="clickCell(c)"
                >
                  <span v-if="c.desk?.kind === 'LABEL'" class="text">{{ c.desk.label }}</span>
                  <template v-else-if="c.desk">
                    <span class="no">{{ c.desk.deskNo }}</span>
                    <span v-for="b in c.bookings" :key="b.id" class="who">
                      {{ b.studentName }}
                      <i v-if="b.attendance === 'ATTENDED'" class="dot good" title="참석" />
                      <i v-else-if="b.attendance === 'ABSENT'" class="dot bad" title="불참" />
                    </span>
                    <span v-if="!c.bookings.length" class="muted small">비어 있음</span>
                  </template>
                </div>
              </div>
              <div v-if="noDesk.length" class="muted small" style="margin-top: 8px">책상 미지정: {{ noDesk.map((b) => b.studentName).join(', ') }}</div>
              <div class="legend">
                <span><i class="sw req" />신청(확정 대기)</span><span><i class="sw ok" />확정</span><span><i class="dot good" />참석</span><span><i class="dot bad" />불참</span>
                <span v-if="!openHours.has(hour)" class="muted">· 이 시간은 학부모 신청 가능 시간이 아닙니다 (선생님 신청만)</span>
              </div>
            </template>
          </section>
        </div>

        <section class="card list">
          <div class="between" style="margin-bottom: 10px">
            <div class="card-title">{{ mode === 'pending' ? '확정 대기 (오늘 이후)' : `${fmtDay(day)} 신청 ${rows.length}건` }}</div>
            <NButton type="primary" size="small" :disabled="!checked.length" @click="openConfirm(checked.map(String))"><template #icon><Send :size="14" /></template>선택 확정{{ checked.length ? ` (${checked.length})` : '' }}</NButton>
          </div>
          <NDataTable v-model:checked-row-keys="checked" :columns="columns" :data="rows" :row-key="(r: ClinicBooking) => r.id" :loading="loading" size="small" :scroll-x="900" />
        </section>
      </NTabPane>

      <!-- 신청 가능 시간 -->
      <NTabPane name="slots" tab="신청 가능 시간">
        <section class="card">
          <div class="card-title">신청 가능 시간</div>
          <div class="card-sub">요일을 켜고 시간을 정하세요(30분 단위). 학부모는 그 시간 안에서 30분 단위로 신청합니다. 끈 요일은 신청을 받지 않습니다.</div>
          <div class="open-days">
            <div v-for="f in dayForms" :key="f.dayOfWeek" class="open-day" :class="{ on: f.open }">
              <NSwitch v-model:value="f.open" size="small" @update:value="markOpenDirty" />
              <b>{{ WEEK_ISO[f.dayOfWeek] }}</b>
              <template v-if="f.open">
                <NSelect v-model:value="f.startTime" :options="TIME_OPTIONS" size="small" class="time" @update:value="markOpenDirty" />
                <span>~</span>
                <NSelect v-model:value="f.endTime" :options="TIME_OPTIONS" size="small" class="time" @update:value="markOpenDirty" />
                <small :class="{ bad: slotCount(f) === 0 }">{{ slotCount(f) ? `30분 × ${slotCount(f)}칸` : '끝이 시작보다 늦어야 합니다' }}</small>
                <NButton v-if="f.startTime !== f.suggestStart || f.endTime !== f.suggestEnd" text size="tiny" type="primary" @click="fitToSchedule(f)">
                  수업시간({{ f.suggestStart }}~{{ f.suggestEnd }})에 맞춤
                </NButton>
              </template>
              <span v-else class="muted small">신청 안 받음</span>
            </div>
          </div>
          <div class="between" style="margin-top: 12px">
            <span class="muted small">
              <template v-if="setting && !setting.portalOpen">학부모 포털 신청이 꺼져 있습니다 ('확정 문자·설정' 탭에서 켜세요). </template>
              요일을 켜면 그 요일 수업시간표(첫 수업 시작 ~ 마지막 수업 끝)가 기본 시간으로 들어갑니다.
            </span>
            <NButton type="primary" :loading="openSaving" :disabled="!openDirty" @click="saveOpenHours"><template #icon><Save :size="15" /></template>저장</NButton>
          </div>
        </section>
      </NTabPane>

      <!-- 책상 배치 -->
      <NTabPane name="layout" tab="책상 배치">
        <section class="card">
          <div class="toolbar">
            <div class="row">
              <label class="muted small">행</label><NInputNumber v-model:value="layout.gridRows" :min="1" :max="20" style="width: 90px" @update:value="layoutDirty = true" />
              <label class="muted small">열</label><NInputNumber v-model:value="layout.gridCols" :min="1" :max="20" style="width: 90px" @update:value="layoutDirty = true" />
              <span class="muted small">책상 {{ deskCount }}개<template v-if="layout.desks.length > deskCount"> · 텍스트 {{ layout.desks.length - deskCount }}개</template></span>
            </div>
            <div class="row">
              <NButton size="small" secondary @click="fillAll"><template #icon><LayoutGrid :size="14" /></template>빈 칸 모두 채우기</NButton>
              <NButton size="small" secondary @click="renumber">번호 다시 매기기 (가로 순서)</NButton>
              <NButton size="small" quaternary @click="loadLayout"><template #icon><RotateCcw :size="14" /></template>되돌리기</NButton>
              <NButton type="primary" :disabled="!layoutDirty" @click="saveLayout"><template #icon><Save :size="15" /></template>저장</NButton>
            </div>
          </div>
          <div class="place">
            <span class="muted small">빈 칸을 누르면 놓기</span>
            <NRadioGroup v-model:value="placeKind" size="small">
              <NRadioButton value="DESK" label="책상" />
              <NRadioButton value="LABEL" label="텍스트" />
            </NRadioGroup>
            <template v-if="placeKind === 'LABEL'">
              <NInput v-model:value="placeLabel" size="small" maxlength="20" placeholder="예: 선생님 책상" style="width: 160px" />
              <button v-for="t in LABEL_PRESETS" :key="t" type="button" class="chip var" :class="{ sel: placeLabel === t }" @click="placeLabel = t">{{ t }}</button>
            </template>
          </div>
          <p class="muted small">텍스트 칸(선생님 책상·칠판·출입문 등)은 배치 안내용으로 학부모 화면에도 보이지만 신청할 수 없습니다. 칸을 끌어 다른 칸에 놓으면 옮기고(다른 칸 위에 놓으면 자리 바꾸기), 칸을 누른 뒤 번호·글자를 바꾸거나 지울 수 있습니다.</p>
          <div class="layout-edit">
            <div class="grid" :style="{ gridTemplateColumns: `repeat(${layout.gridCols}, minmax(64px, 1fr))` }">
              <template v-for="r in layout.gridRows" :key="r">
                <div
                  v-for="c in layout.gridCols"
                  :key="`${r}-${c}`"
                  class="cell"
                  :class="layoutCellClass(r - 1, c - 1)"
                  :draggable="!!deskAt(r - 1, c - 1)"
                  @dragstart="dragging = deskAt(r - 1, c - 1)"
                  @dragover.prevent
                  @drop.prevent="onDrop(r - 1, c - 1)"
                  @click="cellClick(r - 1, c - 1)"
                >
                  <span v-if="deskAt(r - 1, c - 1)?.kind === 'LABEL'" class="text">{{ deskAt(r - 1, c - 1)!.label }}</span>
                  <span v-else-if="deskAt(r - 1, c - 1)" class="no big">{{ deskAt(r - 1, c - 1)!.deskNo }}</span>
                  <Plus v-else :size="14" class="muted add" />
                </div>
              </template>
            </div>
            <aside class="side">
              <template v-if="picked">
                <div class="card-title">{{ picked.kind === 'LABEL' ? '텍스트 칸' : `책상 ${picked.deskNo ?? ''}번` }}</div>
                <NRadioGroup :value="picked.kind" size="small" @update:value="(k: DeskKind) => setKind(picked!, k)">
                  <NRadioButton value="DESK" label="책상" />
                  <NRadioButton value="LABEL" label="텍스트" />
                </NRadioGroup>
                <div v-if="picked.kind === 'DESK'" class="field"><label>번호</label><NInputNumber v-model:value="picked.deskNo" :min="1" :max="999" @update:value="layoutDirty = true" /></div>
                <div v-else class="field">
                  <label>글자 (신청 불가)</label>
                  <NInput v-model:value="picked.label" maxlength="20" @update:value="layoutDirty = true" />
                  <div class="chips"><button v-for="t in LABEL_PRESETS" :key="t" type="button" class="chip var" @click="setLabel(picked!, t)">{{ t }}</button></div>
                </div>
                <div class="muted small">{{ picked.row + 1 }}행 {{ picked.col + 1 }}열 · 빈 칸을 누르면 그 칸으로 옮깁니다</div>
                <NButton size="small" type="error" secondary style="margin-top: 10px" @click="removePicked"><template #icon><Trash2 :size="14" /></template>지우기</NButton>
              </template>
              <span v-else class="muted small">책상이나 텍스트 칸을 눌러 고르세요</span>
              <div v-if="outside.length" class="warn small">격자 밖: {{ outside.map(cellName).join(', ') }}</div>
            </aside>
          </div>
        </section>
      </NTabPane>

      <!-- 확정 문자·설정 -->
      <NTabPane name="settings" tab="확정 문자·설정">
        <section v-if="setting" class="card form">
          <div class="field row"><NSwitch v-model:value="setting.portalOpen" /><span>학부모 포털에서 클리닉 신청 받기</span></div>
          <div class="field">
            <label>포털 신청 화면 안내</label>
            <NInput v-model:value="setting.notice" type="textarea" :autosize="{ minRows: 2, maxRows: 4 }" placeholder="예: 신청 후 선생님이 확정하면 문자로 알려드립니다." maxlength="500" show-count />
          </div>
          <div class="field row"><NSwitch v-model:value="setting.notifyOnConfirm" /><span>확정할 때 문자 보내기 (기본값, 확정 창에서 바꿀 수 있음)</span></div>
          <div class="field">
            <label>받는 사람</label>
            <NRadioGroup v-model:value="setting.notifyTarget">
              <NRadioButton v-for="t in TARGETS" :key="t.value" :value="t.value" :label="t.label" />
            </NRadioGroup>
          </div>
          <div class="field">
            <label>확정 문자</label>
            <div class="chips" style="margin-bottom: 6px">
              <button v-for="v in VARS" :key="v" type="button" class="chip var" @click="setting.confirmContent += varTag(v)">{{ varTag(v) }}</button>
            </div>
            <NInput v-model:value="setting.confirmContent" type="textarea" :autosize="{ minRows: 4, maxRows: 10 }" maxlength="1000" show-count />
            <div class="muted small" style="margin-top: 4px">#{일정}: 같은 학생의 확정한 시간을 줄마다 (예: 12/3(목) 15:00~16:00 · 3번 책상)</div>
          </div>
          <div class="field">
            <label>미리보기</label>
            <pre class="preview">{{ settingPreview }}</pre>
          </div>
          <NButton type="primary" @click="saveSetting"><template #icon><Save :size="15" /></template>저장</NButton>
        </section>
      </NTabPane>
    </NTabs>

    <!-- 확정 -->
    <NModal v-model:show="confirmShow" preset="card" title="클리닉 확정" style="width: min(560px, 94vw)">
      <p>{{ confirmIds.length }}건 ({{ confirmStudents }}명)을 확정합니다. 같은 학생의 여러 시간은 문자 한 통으로 보냅니다.</p>
      <NCheckbox v-model:checked="confirmSend">확정 문자 보내기</NCheckbox>
      <template v-if="confirmSend">
        <NInput v-model:value="confirmContent" type="textarea" :autosize="{ minRows: 3, maxRows: 8 }" maxlength="1000" style="margin-top: 8px" />
        <div class="muted small" style="margin: 6px 0 2px">미리보기 ({{ confirmTargets[0]?.studentName }})</div>
        <pre class="preview">{{ confirmPreview }}</pre>
      </template>
      <template #footer>
        <div class="row" style="justify-content: flex-end">
          <NButton @click="confirmShow = false">닫기</NButton>
          <NButton type="primary" @click="doConfirm">확정</NButton>
        </div>
      </template>
    </NModal>

    <!-- 대신 신청 · 조정 -->
    <NModal :show="!!edit" preset="card" :title="edit?.id ? `시간 조정 · ${edit.studentName}` : '대신 신청'" style="width: min(520px, 94vw)" @update:show="(v: boolean) => !v && (edit = null)">
      <div v-if="edit" class="form">
        <div v-if="!edit.id" class="field">
          <label>학생</label>
          <NSelect v-model:value="edit.studentId" :options="studentOptions" filterable placeholder="이름·번호로 찾기" />
        </div>
        <div class="field"><label>날짜</label><NDatePicker v-model:value="edit.date" type="date" /></div>
        <div class="field row">
          <div><label>시작</label><NTimePicker v-model:formatted-value="edit.startTime" value-format="HH:mm" format="HH:mm" :minutes="5" /></div>
          <div><label>끝</label><NTimePicker v-model:formatted-value="edit.endTime" value-format="HH:mm" format="HH:mm" :minutes="5" /></div>
        </div>
        <div class="field"><label>책상</label><NSelect v-model:value="edit.deskId" :options="deskOptions" clearable placeholder="책상 (빈 책상만 고를 수 있음)" /></div>
        <div class="field"><label>메모</label><NInput v-model:value="edit.memo" maxlength="500" /></div>
        <template v-if="!edit.id">
          <NCheckbox v-model:checked="edit.confirm">바로 확정</NCheckbox>
          <NCheckbox v-if="edit.confirm" v-model:checked="edit.sendMessage" style="margin-left: 12px">확정 문자 보내기</NCheckbox>
        </template>
      </div>
      <template #footer>
        <div class="row" style="justify-content: flex-end">
          <NButton @click="edit = null">닫기</NButton>
          <NButton type="primary" @click="saveEdit">{{ edit?.id ? '저장' : '신청' }}</NButton>
        </div>
      </template>
    </NModal>
  </div>
</template>

<style scoped>
.toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  margin: 8px 0 12px;
}
.notice {
  padding: 10px 14px;
  border-radius: 12px;
  background: color-mix(in srgb, var(--warning) 14%, transparent);
  font-size: 13px;
  margin: 8px 0;
}
.small {
  font-size: 12.5px;
}
.card {
  padding: 16px;
}
.list {
  margin-top: 14px;
}
.hours {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin: 10px 0;
}
.hour {
  border: 1px solid var(--border);
  background: var(--surface-2);
  color: var(--text-2);
  border-radius: 999px;
  padding: 4px 12px;
  font-size: 12.5px;
  cursor: pointer;
  display: inline-flex;
  gap: 5px;
  align-items: center;
}
.hour b {
  font-size: 11px;
  background: var(--brand);
  color: #fff;
  border-radius: 999px;
  padding: 0 6px;
}
.hour.closed {
  border-style: dashed;
}
.hour.on {
  background: var(--brand);
  border-color: var(--brand);
  color: #fff;
}
.hour.on b {
  background: #fff;
  color: var(--brand);
}
.grid {
  display: grid;
  gap: 8px;
  max-width: 900px;
}
.cell {
  min-height: 70px;
  border: 1px dashed var(--border);
  border-radius: 12px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 2px;
  cursor: pointer;
  user-select: none;
  padding: 6px;
  text-align: center;
}
.cell.desk {
  border: 1px solid var(--border);
  background: var(--surface-2);
}
.cell.req {
  background: color-mix(in srgb, var(--warning) 22%, var(--surface-2));
  border-color: var(--warning);
}
.cell.ok {
  background: color-mix(in srgb, var(--good) 20%, var(--surface-2));
  border-color: var(--good);
}
.cell.label {
  border: 1px solid var(--border);
  background: repeating-linear-gradient(135deg, transparent 0 6px, color-mix(in srgb, var(--text-3) 10%, transparent) 6px 12px);
  cursor: default;
}
.layout-edit .cell.label {
  cursor: pointer;
}
.text {
  font-size: 13px;
  font-weight: 700;
  color: var(--text-2);
  word-break: keep-all;
}
.place {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  margin: 4px 0 6px;
}
.chip.sel {
  border-color: var(--brand);
  background: color-mix(in srgb, var(--brand) 12%, transparent);
}
.cell.picked {
  outline: 2px solid var(--brand);
}
.cell.dup {
  border-color: var(--critical);
}
.cell .add {
  opacity: 0.4;
}
.no {
  font-size: 11px;
  color: var(--text-3);
  font-weight: 700;
}
.no.big {
  font-size: 18px;
  color: var(--text-1);
}
.who {
  font-weight: 700;
  font-size: 13.5px;
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
.dot {
  display: inline-block;
  width: 8px;
  height: 8px;
  border-radius: 50%;
}
.dot.good {
  background: var(--good);
}
.dot.bad {
  background: var(--critical);
}
.legend {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  font-size: 12px;
  color: var(--text-2);
  margin-top: 10px;
}
.legend span {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
.sw {
  width: 12px;
  height: 12px;
  border-radius: 3px;
  display: inline-block;
}
.sw.req {
  background: color-mix(in srgb, var(--warning) 50%, transparent);
}
.sw.ok {
  background: color-mix(in srgb, var(--good) 50%, transparent);
}
.two {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  gap: 14px;
}
@media (max-width: 1000px) {
  .two {
    grid-template-columns: 1fr;
  }
}
.field {
  margin: 12px 0;
  display: grid;
  gap: 6px;
}
.field.row {
  display: flex;
  gap: 10px;
  align-items: center;
}
.field label {
  font-size: 12.5px;
  color: var(--text-2);
}
.open-days {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin-top: 12px;
}
.open-day {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  min-height: 44px;
  padding: 6px 12px;
  border: 1px solid var(--border, #e2e5ea);
  border-radius: 10px;
}
.open-day.on {
  border-color: var(--primary, #2563eb);
  background: color-mix(in srgb, var(--primary, #2563eb) 6%, transparent);
}
.open-day b {
  width: 22px;
  font-size: 15px;
}
.open-day .time {
  width: 100px;
}
.open-day small {
  font-size: 12px;
  color: var(--text-2);
}
.open-day small.bad {
  color: var(--error, #e5484d);
}
.slot-day {
  display: grid;
  grid-template-columns: 80px minmax(0, 1fr) auto;
  gap: 8px;
  align-items: center;
  padding: 8px 0;
  border-bottom: 1px solid var(--border);
}
.chips {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}
.chip {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 9px;
  border-radius: 999px;
  background: var(--surface-2);
  border: 1px solid var(--border);
  font-size: 12px;
}
.chip button {
  border: none;
  background: none;
  cursor: pointer;
  color: var(--text-3);
  padding: 0;
  font-size: 14px;
  line-height: 1;
}
.chip.var {
  cursor: pointer;
  color: var(--brand);
}
.layout-edit {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 220px;
  gap: 16px;
  align-items: start;
}
@media (max-width: 900px) {
  .layout-edit {
    grid-template-columns: 1fr;
  }
}
.side {
  display: grid;
  gap: 6px;
  padding: 12px;
  border-radius: 12px;
  background: var(--surface-2);
}
.warn {
  color: var(--critical);
}
.form {
  max-width: 640px;
}
.preview {
  white-space: pre-wrap;
  font-family: inherit;
  font-size: 13px;
  background: var(--surface-2);
  border-radius: 10px;
  padding: 10px 12px;
  margin: 0;
}
</style>

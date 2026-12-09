<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { NButton, NPopconfirm, useMessage } from 'naive-ui'
import { X } from '@lucide/vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { getPortalPreview, listChildren } from '@/api/portal'
import {
  CLINIC_ATTENDANCE,
  CLINIC_STATUS,
  applyPortalClinic,
  cancelPortalClinic,
  changePortalClinic,
  getPortalClinic,
  type PortalClinic,
  type PortalClinicBooking,
  type PortalClinicItem,
  type PortalClinicSlot,
} from '@/api/clinic'
import { usePortalChild } from './usePortalChild'
import { dayjs } from '@/utils/format'

/**
 * 학부모 포털 > 클리닉 신청 (30분 단위)
 *  - 학원이 정한 요일에 그날 수업시간 범위 안에서 30분씩 고른다. 시간을 고르면 그 시간에 빈 책상만 누를 수 있다
 *  - 여러 시간을 담아 한 번에 신청 (같은 책상에 이어진 30분들은 한 건으로 묶는다), 선생님이 확정하면 문자가 온다
 *  - 확정 전 신청은 다른 시간·책상으로 바꾸거나 취소할 수 있다
 */
const message = useMessage()
const { childId, children } = usePortalChild()
const preview = !!getPortalPreview()
const data = ref<PortalClinic | null>(null)
const date = ref<string | null>(null)
const time = ref<string | null>(null)
type CartItem = PortalClinicItem & { endTime: string; deskNo: number }
const cart = ref<CartItem[]>([])
/** 바꾸는 중인 신청 */
const changing = ref<PortalClinicBooking | null>(null)
const busy = ref(false)
const err = (e: unknown) => message.error(e instanceof Error ? e.message : String(e))

async function load() {
  if (!children.value.length) children.value = await listChildren().catch(() => [])
  childId.value ??= children.value[0]?.id ?? null
  if (!childId.value) return
  try {
    data.value = await getPortalClinic(childId.value)
    if (!date.value || !dates.value.includes(date.value)) date.value = dates.value[0] ?? null
  } catch (e) {
    err(e)
  }
}
watch(
  childId,
  () => {
    cart.value = []
    changing.value = null
    time.value = null
    load()
  },
  { immediate: true },
)

const dates = computed(() => [...new Set(data.value?.slots.map((s) => s.date))])
const daySlots = computed(() => data.value?.slots.filter((s) => s.date === date.value) ?? [])
const slot = computed<PortalClinicSlot | null>(() => daySlots.value.find((s) => s.startTime === time.value) ?? null)
const active = computed(() => (data.value?.bookings ?? []).filter((b) => b.status !== 'CANCELED'))
/** 이미 신청한 시간 (그 30분에 걸친 신청, 바꾸는 중인 신청은 빼고) */
const mineAt = (d: string, t: string) =>
  active.value.find((b) => b.date === d && b.startTime <= t && b.endTime > t && b.id !== changing.value?.id)
const toMin = (t: string) => Number(t.slice(0, 2)) * 60 + Number(t.slice(3, 5))
const fromMin = (m: number) => `${String(Math.floor(m / 60)).padStart(2, '0')}:${String(m % 60).padStart(2, '0')}`
const span = (a: string, b: string) => {
  const m = toMin(b) - toMin(a)
  return m % 60 ? (m >= 60 ? `${Math.floor(m / 60)}시간 ${m % 60}분` : `${m}분`) : `${m / 60}시간`
}
/** 같은 날 같은 책상에 이어진 30분들은 한 건으로 묶어 신청한다 */
const merged = computed(() => {
  const out: CartItem[] = []
  for (const c of cart.value) {
    const last = out[out.length - 1]
    if (last && last.date === c.date && last.deskId === c.deskId && last.endTime === c.startTime) last.endTime = c.endTime
    else out.push({ ...c })
  }
  return out
})
const inCart = (d: string, t: string) => cart.value.find((c) => c.date === d && c.startTime === t)

watch(date, () => (time.value = daySlots.value.find((s) => !mineAt(s.date, s.startTime))?.startTime ?? null))

const cells = computed(() => {
  const d = data.value
  if (!d) return []
  const out = []
  for (let r = 0; r < d.gridRows; r++)
    for (let c = 0; c < d.gridCols; c++) {
      const found = d.desks.find((x) => x.row === r && x.col === c) ?? null
      // 텍스트 칸(선생님 책상·칠판·출입문 등)은 보이기만 하고 신청할 수 없다
      const text = found?.kind === 'LABEL' ? found.label : null
      const desk = found?.kind === 'DESK' ? found : null
      const taken = !!desk && !!slot.value?.takenDeskIds.includes(desk.id!)
      const picked = !!desk && !!slot.value && (changing.value ? changePick.value === desk.id : inCart(slot.value.date, slot.value.startTime)?.deskId === desk.id)
      out.push({ key: `${r}-${c}`, desk, text, taken, picked })
    }
  return out
})

const changePick = ref<string | null>(null)
function pickDesk(deskId: string, deskNo: number, taken: boolean) {
  if (taken || !slot.value || preview) return
  const s = slot.value
  if (changing.value) {
    changePick.value = deskId
    return
  }
  if (mineAt(s.date, s.startTime)) return
  const i = cart.value.findIndex((c) => c.date === s.date && c.startTime === s.startTime)
  const item = { date: s.date, startTime: s.startTime, endTime: s.endTime, deskId, deskNo }
  if (i >= 0 && cart.value[i].deskId === deskId) cart.value.splice(i, 1)
  else if (i >= 0) cart.value[i] = item
  else cart.value.push(item)
  cart.value.sort((a, b) => (a.date + a.startTime).localeCompare(b.date + b.startTime))
}

async function apply() {
  if (!childId.value || !cart.value.length) return
  busy.value = true
  try {
    const items = merged.value.map(({ date, startTime, endTime, deskId }) => ({ date, startTime, endTime, deskId }))
    await applyPortalClinic(childId.value, items)
    message.success(`${items.length}건 신청했습니다. 선생님이 확정하면 알려드립니다.`)
    cart.value = []
    await load()
  } catch (e) {
    err(e)
    await load()
  } finally {
    busy.value = false
  }
}

function startChange(b: PortalClinicBooking) {
  changing.value = b
  changePick.value = null
  cart.value = []
  date.value = b.date
  time.value = b.startTime
  window.scrollTo({ top: 0, behavior: 'smooth' })
}
async function saveChange() {
  if (!childId.value || !changing.value || !slot.value || !changePick.value) return message.warning('바꿀 시간과 책상을 고르세요')
  busy.value = true
  try {
    // 신청한 길이는 그대로 두고 시작 시각·책상만 바꾼다
    const length = toMin(changing.value.endTime) - toMin(changing.value.startTime)
    const endTime = fromMin(toMin(slot.value.startTime) + length)
    await changePortalClinic(childId.value, changing.value.id, { date: slot.value.date, startTime: slot.value.startTime, endTime, deskId: changePick.value })
    message.success('바꿔서 다시 신청했습니다')
    changing.value = null
    await load()
  } catch (e) {
    err(e)
  } finally {
    busy.value = false
  }
}
async function cancel(b: PortalClinicBooking) {
  if (!childId.value) return
  try {
    await cancelPortalClinic(childId.value, b.id)
    message.success('신청을 취소했습니다')
    if (changing.value?.id === b.id) changing.value = null
    await load()
  } catch (e) {
    err(e)
  }
}

const fmt = (d: string) => dayjs(d).format('M/D (dd)')
const upcoming = computed(() => active.value.filter((b) => !dayjs(b.date).isBefore(dayjs(), 'day')))
const past = computed(() => active.value.filter((b) => dayjs(b.date).isBefore(dayjs(), 'day')).reverse())
</script>

<template>
  <div class="clinic">
    <h2 class="title">클리닉 신청</h2>
    <p v-if="data?.notice" class="notice">{{ data.notice }}</p>

    <template v-if="data && data.open">
      <div v-if="changing" class="changing">
        <b>{{ fmt(changing.date) }} {{ changing.startTime }}~{{ changing.endTime }} 신청 바꾸기</b>
        <span>바꿀 시작 시간과 책상을 고른 뒤 '바꿔서 다시 신청'을 누르세요. ({{ span(changing.startTime, changing.endTime) }} 그대로)</span>
        <div class="row">
          <NButton size="small" @click="changing = null">그만두기</NButton>
          <NButton size="small" type="primary" :loading="busy" :disabled="!changePick" @click="saveChange">바꿔서 다시 신청</NButton>
        </div>
      </div>

      <div v-if="!dates.length" class="empty">지금 신청할 수 있는 시간이 없습니다.</div>
      <template v-else>
        <div class="dates" role="tablist" aria-label="날짜">
          <button v-for="d in dates" :key="d" type="button" class="date" :class="{ on: d === date }" @click="date = d">
            <span>{{ dayjs(d).format('dd') }}</span>
            <b>{{ dayjs(d).format('M/D') }}</b>
          </button>
        </div>

        <div class="times">
          <button
            v-for="s in daySlots"
            :key="s.startTime"
            type="button"
            class="time"
            :class="{ on: s.startTime === time, mine: mineAt(s.date, s.startTime), cart: inCart(s.date, s.startTime) }"
            @click="time = s.startTime"
          >
            {{ s.startTime }}
            <small v-if="mineAt(s.date, s.startTime)">신청함</small>
            <small v-else-if="inCart(s.date, s.startTime)">{{ inCart(s.date, s.startTime)!.deskNo }}번</small>
          </button>
        </div>

        <section v-if="slot" class="seat">
          <div v-if="mineAt(slot.date, slot.startTime)" class="muted small">이 시간은 이미 신청했습니다 ({{ mineAt(slot.date, slot.startTime)!.deskNo }}번 책상).</div>
          <div v-else class="muted small">공부할 책상을 누르세요. 흐린 책상은 이미 신청된 자리입니다.</div>
          <div class="grid" :style="{ gridTemplateColumns: `repeat(${data.gridCols}, 1fr)` }">
            <button
              v-for="c in cells"
              :key="c.key"
              type="button"
              class="cell"
              :class="{ desk: c.desk, label: c.text, taken: c.taken, picked: c.picked }"
              :disabled="!c.desk || c.taken || preview || (!changing && !!mineAt(slot.date, slot.startTime))"
              @click="c.desk && pickDesk(c.desk.id!, c.desk.deskNo ?? 0, c.taken)"
            >
              <template v-if="c.desk">{{ c.desk.deskNo }}</template>
              <span v-else-if="c.text" class="text">{{ c.text }}</span>
            </button>
          </div>
        </section>

        <section v-if="!changing && cart.length" class="cart">
          <div class="cart-title">신청할 시간 {{ merged.length }}건</div>
          <div v-for="c in merged" :key="c.date + c.startTime" class="cart-item">
            <span>{{ fmt(c.date) }} {{ c.startTime }}~{{ c.endTime }} ({{ span(c.startTime, c.endTime) }}) · {{ c.deskNo }}번 책상</span>
            <button
              type="button"
              aria-label="빼기"
              @click="cart = cart.filter((x) => !(x.date === c.date && x.deskId === c.deskId && x.startTime >= c.startTime && x.startTime < c.endTime))"
            >
              <X :size="14" />
            </button>
          </div>
          <NButton type="primary" block :loading="busy" :disabled="preview" @click="apply">신청하기</NButton>
        </section>
      </template>
    </template>
    <div v-else-if="data" class="empty">지금은 클리닉 신청을 받지 않습니다.</div>
    <div v-if="preview" class="muted small" style="margin-top: 8px">미리보기에서는 신청할 수 없습니다.</div>

    <h3 class="sub">내 클리닉</h3>
    <div class="list">
      <div v-if="!upcoming.length && !past.length" class="muted small" style="padding: 12px 0">신청한 클리닉이 없습니다.</div>
      <div v-for="b in [...upcoming, ...past]" :key="b.id" class="row-item">
        <div>
          <strong>{{ fmt(b.date) }} {{ b.startTime }}~{{ b.endTime }}</strong>
          <div class="muted small">{{ b.deskNo != null ? `${b.deskNo}번 책상` : '책상 미정' }}</div>
        </div>
        <div class="right">
          <StatusBadge v-if="b.status === 'CONFIRMED' && b.attendance && b.attendance !== 'UPCOMING'" :tone="CLINIC_ATTENDANCE[b.attendance].tone" :label="CLINIC_ATTENDANCE[b.attendance].label" />
          <StatusBadge v-else :tone="CLINIC_STATUS[b.status].tone" :label="b.status === 'REQUESTED' ? '확정 대기' : CLINIC_STATUS[b.status].label" />
          <template v-if="b.editable && !preview && data?.open">
            <NButton size="tiny" secondary @click="startChange(b)">바꾸기</NButton>
            <NPopconfirm @positive-click="cancel(b)">
              <template #trigger><NButton size="tiny" quaternary>취소</NButton></template>
              신청을 취소할까요?
            </NPopconfirm>
          </template>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.title {
  font-size: 18px;
  margin: 4px 0 10px;
}
.sub {
  font-size: 15px;
  margin: 22px 0 8px;
}
.notice {
  font-size: 13px;
  color: var(--text-2);
  background: var(--surface);
  border: 1px solid var(--border);
  border-radius: 14px;
  padding: 10px 12px;
  margin: 0 0 12px;
  white-space: pre-wrap;
}
.small {
  font-size: 12px;
}
.empty {
  padding: 28px 12px;
  text-align: center;
  color: var(--text-3);
  background: var(--surface);
  border: 1px solid var(--border);
  border-radius: 18px;
}
.changing {
  display: grid;
  gap: 6px;
  padding: 12px;
  border-radius: 14px;
  margin-bottom: 12px;
  background: color-mix(in srgb, var(--brand) 12%, var(--surface));
  border: 1px solid var(--brand);
  font-size: 13px;
}
.dates {
  display: flex;
  gap: 6px;
  overflow-x: auto;
  padding-bottom: 6px;
  scrollbar-width: none;
}
.date {
  flex: 0 0 auto;
  display: grid;
  justify-items: center;
  gap: 2px;
  min-width: 54px;
  padding: 8px 6px;
  border-radius: 14px;
  border: 1px solid var(--border);
  background: var(--surface);
  color: var(--text-2);
  font-size: 11.5px;
  cursor: pointer;
}
.date b {
  font-size: 14px;
  color: var(--text-1);
}
.date.on {
  background: var(--brand);
  border-color: var(--brand);
  color: #fff;
}
.date.on b {
  color: #fff;
}
.times {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(104px, 1fr));
  gap: 6px;
  margin: 10px 0;
}
.time {
  border: 1px solid var(--border);
  background: var(--surface);
  color: var(--text-1);
  border-radius: 12px;
  padding: 8px 4px;
  font-size: 13px;
  cursor: pointer;
  display: grid;
  gap: 1px;
}
.time small {
  font-size: 10.5px;
  color: var(--text-3);
}
.time.cart {
  border-color: var(--brand);
}
.time.mine {
  background: var(--surface-2);
}
.time.on {
  outline: 2px solid var(--brand);
}
.seat {
  padding: 12px;
  border-radius: 18px;
  background: var(--surface);
  border: 1px solid var(--border);
}
.grid {
  display: grid;
  gap: 6px;
  margin-top: 10px;
}
.cell {
  aspect-ratio: 1.3;
  border-radius: 10px;
  border: 1px dashed transparent;
  background: transparent;
  font-size: 15px;
  font-weight: 700;
  color: var(--text-1);
}
.cell.desk {
  border: 1px solid var(--border);
  background: var(--surface-2);
  cursor: pointer;
}
.cell.label {
  border: 1px solid var(--border);
  background: repeating-linear-gradient(135deg, transparent 0 6px, color-mix(in srgb, var(--text-3) 10%, transparent) 6px 12px);
}
.cell .text {
  font-size: 11.5px;
  font-weight: 700;
  color: var(--text-2);
  word-break: keep-all;
  line-height: 1.2;
}
.cell.taken {
  opacity: 0.35;
  text-decoration: line-through;
  cursor: not-allowed;
}
.cell.picked {
  background: var(--brand);
  border-color: var(--brand);
  color: #fff;
}
.cell:disabled:not(.taken):not(.picked) {
  cursor: default;
}
.cart {
  margin-top: 12px;
  padding: 12px;
  border-radius: 18px;
  background: var(--surface);
  border: 1px solid var(--brand);
  display: grid;
  gap: 8px;
}
.cart-title {
  font-weight: 700;
  font-size: 14px;
}
.cart-item {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: 13px;
}
.cart-item button {
  border: none;
  background: none;
  color: var(--text-3);
  cursor: pointer;
}
.list {
  border-radius: 18px;
  background: var(--surface);
  border: 1px solid var(--border);
  padding: 4px 14px;
}
.row-item {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
  padding: 10px 0;
  border-bottom: 1px solid var(--border);
}
.row-item:last-child {
  border-bottom: none;
}
.right {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-wrap: wrap;
  justify-content: flex-end;
}
@media (min-width: 900px) {
  .clinic {
    max-width: 720px;
  }
}
</style>

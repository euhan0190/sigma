<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { NButton, NCheckbox, NEmpty, NInputNumber, NPopconfirm, NSelect, NTag, useMessage } from 'naive-ui'
import { Plus, X } from '@lucide/vue'
import { endEnrollment, enrollStudent, listStudentClassOptions, listStudentEnrollments, setEnrollmentTuition, type ClassOption, type StudentEnrollment } from '@/api/academy'
import { listStudentTuitions, type StudentTuitionRow } from '@/api/billing'
import { date, won } from '@/utils/format'

/**
 * 등록한 학생의 반 배정·해제 (FR-AC-032). 학생 정보 수정 화면에서 쓴다.
 * 배정할 때 수강료는 반 기본 수강료로 추가하거나, 반 없이 등록해 둔 항목에 반을 연결하거나, 두지 않는다.
 * 반마다 학생별 월 수강료를 정한다: 반 기본 수강료가 기본값이고, 수기로 바꾼 금액이 최종 청구 금액이다.
 */
const props = defineProps<{ studentId: string }>()
const emit = defineEmits<{ changed: [] }>()
const message = useMessage()

const rows = ref<StudentEnrollment[]>([])
const classes = ref<ClassOption[]>([])
const unassigned = ref<StudentTuitionRow[]>([])
const busy = ref(false)

async function load() {
  try {
    const [e, c, t] = await Promise.all([listStudentEnrollments(props.studentId), listStudentClassOptions(), listStudentTuitions(props.studentId).catch(() => null)])
    rows.value = e
    classes.value = c
    unassigned.value = (t?.items ?? []).filter((x) => !x.classGroupId && x.state !== 'ENDED')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '수강 반을 불러오지 못했습니다.')
  }
}
onMounted(load)
watch(() => props.studentId, load)

// ---------------------------------------------------------------------
// 배정
// ---------------------------------------------------------------------
const pick = ref<string | null>(null)
const tuition = ref<string>('NEW')
const newAmount = ref<number | null>(null)
// 반을 고르면 그 반 기본 수강료를 채운다 (고쳐 쓰면 그 금액이 최종)
watch(pick, (id) => (newAmount.value = classes.value.find((c) => c.id === id)?.tuition ?? null))
const classOptions = computed(() =>
  classes.value.map((c) => {
    const mine = rows.value.some((r) => r.classGroupId === c.id)
    const full = c.capacity !== null && c.enrolled >= c.capacity
    return {
      label: `${c.name} · 기본 ${won(c.tuition)}${c.capacity ? ` (${c.enrolled}/${c.capacity})` : ''}${mine ? ' · 수강 중' : full ? ' · 정원 참' : ''}`,
      value: c.id,
      disabled: mine || full,
    }
  }),
)
const tuitionOptions = computed(() => [
  ...unassigned.value.map((t) => ({ label: `반 미지정 수강료 '${t.name}' (${won(t.amount - t.discount)})에 이 반 연결`, value: `LINK:${t.id}` })),
  { label: '반 기본 수강료로 새로 추가', value: 'NEW' },
  { label: '수강료 추가하지 않음', value: 'NONE' },
])
// 반 미지정 수강료가 있으면 그 항목에 연결하는 것을 기본으로 한다 (이중 청구 방지)
watch(unassigned, (list) => (tuition.value = list[0] ? `LINK:${list[0].id}` : 'NEW'))

async function add() {
  if (!pick.value) return message.warning('배정할 반을 고르세요.')
  const [mode, tuitionId] = tuition.value.split(':') as ['NEW' | 'LINK' | 'NONE', string | undefined]
  busy.value = true
  try {
    await enrollStudent(props.studentId, { classGroupId: pick.value, tuition: mode, tuitionId: tuitionId ?? null, amount: mode === 'NEW' ? newAmount.value : null })
    message.success(`${classes.value.find((c) => c.id === pick.value)?.name ?? '반'}에 배정했습니다.`)
    pick.value = null
    await load()
    emit('changed')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '반에 배정하지 못했습니다.')
  } finally {
    busy.value = false
  }
}

// ---------------------------------------------------------------------
// 학생별 반 월 수강료
// ---------------------------------------------------------------------
const total = computed(() => rows.value.reduce((s, r) => s + (r.tuitionAmount ?? 0) - r.discount, 0))
async function saveAmount(r: StudentEnrollment, amount: number | null) {
  if (amount === r.tuitionAmount) return
  try {
    await setEnrollmentTuition(props.studentId, r.id, amount)
    message.success(`${r.name} 월 수강료를 ${amount === null ? `반 기본 ${won(r.defaultAmount)}으로 되돌렸습니다` : `${won(amount)}으로 정했습니다`}. 다음 청구부터 적용됩니다.`)
    await load()
    emit('changed')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '수강료를 저장하지 못했습니다.')
  }
}
const draft = ref<Record<string, number | null>>({})
watch(rows, (list) => (draft.value = Object.fromEntries(list.map((r) => [r.id, r.tuitionAmount]))))

// ---------------------------------------------------------------------
// 해제
// ---------------------------------------------------------------------
const endTuition = ref(true)
async function remove(r: StudentEnrollment) {
  try {
    await endEnrollment(props.studentId, r.id, endTuition.value)
    message.success(`${r.name} 배정을 해제했습니다.${endTuition.value ? ' 이 반 수강료는 이번 달까지만 청구합니다.' : ''}`)
    await load()
    emit('changed')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '해제하지 못했습니다.')
  } finally {
    endTuition.value = true
  }
}
</script>

<template>
  <div class="panel">
    <NEmpty v-if="!rows.length" size="small" description="배정된 반이 없습니다. 아래에서 반을 골라 배정하세요." class="empty" />
    <div v-for="r in rows" :key="r.id" class="item">
      <div class="grow">
        <strong>{{ r.name }}</strong>
        <div class="muted small">{{ date(r.startDate) }}부터<template v-if="r.schedule"> · {{ r.schedule }}</template></div>
        <div class="muted small">
          반 기본 {{ won(r.defaultAmount) }}
          <NTag v-if="r.tuitionAmount === null" size="tiny" :bordered="false" type="warning">수강료 없음</NTag>
          <template v-else-if="r.tuitionAmount !== r.defaultAmount">
            <NTag size="tiny" :bordered="false" type="info">개별 조정</NTag>
            <a class="link" @click="saveAmount(r, null)">기본값으로</a>
          </template>
          <template v-if="r.discount"> · 개별 할인 -{{ won(r.discount) }}</template>
        </div>
      </div>
      <div class="amount">
        <span class="muted small">월 수강료</span>
        <NInputNumber
          v-model:value="draft[r.id]"
          size="small"
          :step="10000"
          :min="0"
          :show-button="false"
          style="width: 130px"
          :placeholder="won(r.defaultAmount)"
          @blur="saveAmount(r, draft[r.id] ?? null)"
          @keyup.enter="saveAmount(r, draft[r.id] ?? null)"
        >
          <template #suffix>원</template>
        </NInputNumber>
      </div>
      <NPopconfirm positive-text="해제" negative-text="취소" @positive-click="remove(r)">
        <template #trigger><NButton quaternary size="small" title="반 배정 해제"><X :size="15" /></NButton></template>
        <div>{{ r.name }} 배정을 해제할까요?</div>
        <NCheckbox v-model:checked="endTuition" size="small" style="margin-top: 6px">이 반 수강료도 이번 달까지만 청구</NCheckbox>
      </NPopconfirm>
    </div>

    <div v-if="rows.length > 1" class="total muted small">반 {{ rows.length }}개 월 수강료 합계 <b>{{ won(total) }}</b></div>
    <div class="add">
      <NSelect v-model:value="pick" :options="classOptions" filterable :placeholder="classes.length ? '배정할 반 선택' : '등록된 반이 없습니다'" :disabled="!classes.length" />
      <NSelect v-model:value="tuition" :options="tuitionOptions" />
      <NInputNumber v-if="tuition === 'NEW'" v-model:value="newAmount" :step="10000" :min="0" :show-button="false" placeholder="월 수강료" :disabled="!pick"><template #suffix>원</template></NInputNumber>
      <NButton type="primary" secondary :loading="busy" :disabled="!pick" @click="add"><template #icon><Plus :size="15" /></template>반 배정</NButton>
    </div>
  </div>
</template>

<style scoped>
.item {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 10px 14px;
  border-radius: 12px;
  border: 1px solid var(--border);
  margin-bottom: 8px;
}
.add > .n-select {
  flex: 1 1 180px;
}
.add > .n-input-number {
  width: 130px;
}
.grow {
  flex: 1;
  min-width: 0;
}
.amount {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 2px;
}
.link {
  color: var(--brand);
  cursor: pointer;
  font-weight: 600;
  margin-left: 4px;
}
.total {
  text-align: right;
  margin: -2px 0 10px;
}
.total b {
  font-size: 15px;
  color: var(--text);
  margin-left: 4px;
}
.small {
  font-size: 12.5px;
}
.empty {
  margin: 4px 0 12px;
}
.add {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 18px;
}
</style>

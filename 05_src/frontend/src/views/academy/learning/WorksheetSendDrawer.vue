<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { NAlert, NButton, NDataTable, NDatePicker, NDrawer, NDrawerContent, NForm, NFormItem, NInput, NRadio, NRadioGroup, NSelect, useMessage, type DataTableColumns, type DataTableRowKey } from 'naive-ui'
import { Search, Send } from '@lucide/vue'
import { listStudents, type StudentRow } from '@/api/academy'
import { ANSWER_MODE_LABEL, sendWorksheet, type AnswerMode } from '@/api/aiWorksheet'
import { GRADES } from '@/utils/labels'
import { dayjs } from '@/utils/format'

/** 학습지를 학생에게 보내기 → 학부모 포털 '학습지'에 표시 */
const props = defineProps<{ worksheetId: string; grade: string; hasEssay: boolean }>()
const emit = defineEmits<{ sent: [] }>()
const show = defineModel<boolean>('show', { required: true })
const message = useMessage()

const students = ref<StudentRow[]>([])
const checked = ref<DataTableRowKey[]>([])
const filter = ref({ q: '', grade: null as string | null, className: null as string | null })
const answerMode = ref<AnswerMode>('TEXT')
const due = ref<number | null>(dayjs().add(7, 'day').valueOf())
const busy = ref(false)

watch(show, async (v) => {
  if (!v) return
  checked.value = []
  filter.value = { q: '', grade: props.grade || null, className: null }
  students.value = await listStudents({ status: 'ENROLLED' })
})

const classOptions = computed(() => [...new Set(students.value.flatMap((s) => s.classNames))].sort().map((c) => ({ label: c, value: c })))
const shown = computed(() =>
  students.value.filter(
    (s) =>
      (!filter.value.grade || s.grade === filter.value.grade) &&
      (!filter.value.className || s.classNames.includes(filter.value.className)) &&
      (!filter.value.q.trim() || `${s.name} ${s.studentNo} ${s.schoolName}`.includes(filter.value.q.trim())),
  ),
)
const columns: DataTableColumns<StudentRow> = [
  { type: 'selection' },
  { title: '이름', key: 'name' },
  { title: '학년', key: 'grade', width: 64 },
  { title: '반', key: 'classNames', render: (r) => r.classNames.join(', ') || '-' },
]

async function send() {
  if (!checked.value.length) return message.warning('학생을 선택하세요.')
  busy.value = true
  try {
    const r = await sendWorksheet(props.worksheetId, { studentIds: checked.value.map(String), answerMode: answerMode.value, dueOn: due.value ? dayjs(due.value).format('YYYY-MM-DD') : null })
    message.success(`${r.sent}명에게 보냈습니다.${r.skipped ? ` (이미 받은 ${r.skipped}명 제외)` : ''} 학부모 포털 '학습지'에서 풀 수 있습니다.`)
    show.value = false
    emit('sent')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '보내지 못했습니다.')
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <NDrawer v-model:show="show" width="min(560px, 100vw)" placement="right">
    <NDrawerContent title="학생에게 보내기" closable>
      <NForm label-placement="top" :show-require-mark="false">
        <NFormItem label="제출 방식">
          <NRadioGroup v-model:value="answerMode">
            <div class="modes">
              <NRadio v-for="(label, key) in ANSWER_MODE_LABEL" :key="key" :value="key" :label="label" />
            </div>
          </NRadioGroup>
        </NFormItem>
        <NAlert type="info" :bordered="false" class="hint">
          <template v-if="answerMode === 'TEXT'">
            학부모 포털에서 문항마다 답을 입력합니다. 객관식·단답형은 제출 즉시 자동 채점되고{{ hasEssay ? ', 서술형은 제출·채점 화면에서 선생님이 채점합니다' : '' }}. 풀이 사진도 함께 올릴 수 있습니다.
          </template>
          <template v-else>종이에 푼 풀이를 사진으로 찍어 올립니다(1~5장). 제출·채점 화면에서 문항별로 채점하세요.</template>
        </NAlert>
        <NFormItem label="제출 기한 (선택)"><NDatePicker v-model:value="due" type="date" clearable style="width: 100%" /></NFormItem>
      </NForm>

      <div class="filters">
        <NInput v-model:value="filter.q" size="small" clearable placeholder="이름·학번·학교">
          <template #prefix><Search :size="13" /></template>
        </NInput>
        <NSelect v-model:value="filter.grade" size="small" clearable placeholder="학년" :options="GRADES" />
        <NSelect v-model:value="filter.className" size="small" clearable placeholder="반" :options="classOptions" />
      </div>
      <NDataTable v-model:checked-row-keys="checked" size="small" :columns="columns" :data="shown" :row-key="(r: StudentRow) => r.id" :max-height="340" :bordered="false" />

      <template #footer>
        <div class="between" style="width: 100%">
          <span class="muted">{{ checked.length }}명 선택</span>
          <div class="row">
            <NButton @click="show = false">취소</NButton>
            <NButton type="primary" :loading="busy" :disabled="!checked.length" @click="send"><template #icon><Send :size="15" /></template>보내기</NButton>
          </div>
        </div>
      </template>
    </NDrawerContent>
  </NDrawer>
</template>

<style scoped>
.modes {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.hint {
  margin: -6px 0 14px;
  font-size: 13px;
}
.filters {
  display: grid;
  grid-template-columns: 1.4fr 1fr 1fr;
  gap: 8px;
  margin-bottom: 8px;
}
@media (max-width: 560px) {
  .filters {
    grid-template-columns: 1fr;
  }
}
</style>

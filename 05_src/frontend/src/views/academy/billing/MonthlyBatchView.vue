<script setup lang="ts">
/** embedded: 교육비 청구 화면의 탭 안에 넣을 때 */
defineProps<{ embedded?: boolean }>()
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import { NButton, NCheckbox, NDataTable, NDatePicker, NResult, NSelect, NStep, NSteps, useMessage } from 'naive-ui'
import { CircleAlert, Receipt, Send } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import CountUp from '@/components/CountUp.vue'
import { currentMonth, nextMonth, previewMonthlyBatch, runMonthlyBatch, type BatchPreviewRow } from '@/api/billing'
import { db } from '@/api/mock/db'
import { isReal } from '@/api/client'
import { listStudents } from '@/api/academy'
import { dayjs, num, won } from '@/utils/format'

/**
 * 월 일괄 청구 (FR-AC-061): 조건 → 미리보기 → 실행. 같은 달에 이미 청구된 학생은 건너뛴다(멱등).
 */
const router = useRouter()
const message = useMessage()
const step = ref(1)
const month = ref(nextMonth())
const due = ref(dayjs(`${nextMonth()}-10`).valueOf())
const sendNow = ref(true)
const preview = ref<BatchPreviewRow[]>([])
const loading = ref(false)
const result = ref<{ created: number; skipped: number; total: number } | null>(null)

/** 재원생 수 (실제 연결: 학생 목록에서) */
const enrolledCount = ref(isReal('billing') ? 0 : db.students.filter((s) => s.status === 'ENROLLED').length)
if (isReal('billing')) void listStudents({ status: 'ENROLLED' }).then((rows) => (enrolledCount.value = rows.length))

const monthOptions = [currentMonth(), nextMonth()].map((m) => ({ label: dayjs(`${m}-01`).format('YYYY년 M월'), value: m }))

async function goPreview() {
  loading.value = true
  preview.value = await previewMonthlyBatch(month.value)
  loading.value = false
  step.value = 2
}

const toCreate = computed(() => preview.value.filter((r) => r.result === 'CREATE'))
const sum = computed(() => ({
  gross: toCreate.value.reduce((s, r) => s + r.gross, 0),
  discount: toCreate.value.reduce((s, r) => s + r.discount, 0),
  total: toCreate.value.reduce((s, r) => s + r.total, 0),
}))

async function run() {
  loading.value = true
  try {
    result.value = await runMonthlyBatch(month.value, dayjs(due.value).format('YYYY-MM-DD'), sendNow.value)
  } catch (e) {
    loading.value = false
    return message.error(e instanceof Error ? e.message : '청구서를 만들지 못했습니다.')
  }
  loading.value = false
  step.value = 3
  message.success(`청구서 ${result.value.created}건을 만들었습니다.`)
}

const RESULT_LABEL = { CREATE: { tone: 'info', label: '청구 예정' }, ALREADY_ISSUED: { tone: 'neutral', label: '이미 청구됨' }, NO_TUITION: { tone: 'warning', label: '수강료 없음' } } as const
</script>

<template>
  <div :class="{ page: !embedded }">
    <PageHeader v-if="!embedded" title="월 일괄 청구" description="재원생 전체의 수강료 청구서를 한 번에 만듭니다." />
    <section class="card rise">
      <NSteps :current="step" class="steps">
        <NStep title="청구 조건" description="청구월과 납부기한" />
        <NStep title="미리보기" description="대상과 금액 확인" />
        <NStep title="완료" description="청구서 발행" />
      </NSteps>

      <div v-if="step === 1" class="cond">
        <div class="field">
          <label>청구월</label>
          <NSelect v-model:value="month" :options="monthOptions" @update:value="(m: string) => (due = dayjs(`${m}-10`).valueOf())" />
        </div>
        <div class="field">
          <label>납부기한</label>
          <NDatePicker v-model:value="due" type="date" />
        </div>
        <div class="field">
          <label>발송</label>
          <NCheckbox v-model:checked="sendNow">발행 즉시 보호자에게 결제 안내 발송 (메시지 포인트 차감)</NCheckbox>
          <a class="link" @click="router.push({ path: '/settings/notifications', query: { tab: 'billing-messages' } })">메시지 내용 설정</a>
        </div>
        <div class="info">
          <CircleAlert :size="16" />
          <div>
            대상: 재원생 <b>{{ enrolledCount }}명</b>. 청구 금액은 학생별로 등록한 수강료(개별 할인 포함)를 기준으로 하며, 자동 할인(2과목, 장기 수강)이 추가로 적용됩니다.
            휴원·퇴원생과 수강료가 없는 학생은 빠지고, 같은 달에 이미 청구된 학생은 건너뜁니다. <a class="link" @click="router.push('/billing/tuition')">학생별 교육비 확인</a>
          </div>
        </div>
        <div class="actions">
          <NButton type="primary" size="large" :loading="loading" @click="goPreview">미리보기</NButton>
        </div>
      </div>

      <div v-else-if="step === 2">
        <div class="sum">
          <div><span class="muted">청구 대상</span><b>{{ toCreate.length }}명</b></div>
          <div><span class="muted">수강료 합계</span><b>{{ won(sum.gross) }}</b></div>
          <div><span class="muted">할인</span><b class="minus">-{{ won(sum.discount) }}</b></div>
          <div class="hl"><span>청구 총액</span><b>{{ won(sum.total) }}</b></div>
        </div>
        <NDataTable
          size="small"
          :data="preview"
          :pagination="{ pageSize: 10 }"
          :columns="[
            { title: '학생', key: 'name', render: (r: BatchPreviewRow) => `${r.name} (${r.grade})` },
            { title: '청구 항목', key: 'items', ellipsis: { tooltip: true } },
            { title: '수강료', key: 'gross', align: 'right', render: (r: BatchPreviewRow) => won(r.gross) },
            { title: '할인', key: 'discount', align: 'right', render: (r: BatchPreviewRow) => (r.discount ? `-${won(r.discount)}` : '-') },
            { title: '청구액', key: 'total', align: 'right', render: (r: BatchPreviewRow) => won(r.total) },
            { title: '결과', key: 'result', render: (r: BatchPreviewRow) => RESULT_LABEL[r.result].label },
          ]"
        />
        <div class="actions">
          <NButton @click="step = 1">이전</NButton>
          <NButton type="primary" size="large" :loading="loading" :disabled="!toCreate.length" @click="run">
            <template #icon><Receipt :size="16" /></template>{{ toCreate.length }}건 청구서 발행
          </NButton>
        </div>
      </div>

      <div v-else-if="result" class="done">
        <NResult status="success" title="청구서 발행 완료">
          <template #default>
            <div class="done-stats">
              <div><span>발행</span><b><CountUp :value="result.created" />건</b></div>
              <div><span>건너뜀</span><b>{{ num(result.skipped) }}건</b></div>
              <div><span>청구 총액</span><b><CountUp :value="result.total" :format="(v: number) => won(v)" /></b></div>
            </div>
            <p v-if="sendNow" class="muted"><Send :size="14" /> 수납 알림 설정의 방법·문구로 보호자에게 결제 안내를 보냈습니다.</p>
            <StatusBadge v-if="result.created === 0" tone="info" label="이미 모두 청구된 달입니다 (중복 청구 없음)" />
          </template>
          <template #footer>
            <div class="row" style="justify-content: center">
              <NButton @click="step = 1">다시 하기</NButton>
              <NButton type="primary" @click="router.push('/billing/invoices')">청구서 보기</NButton>
            </div>
          </template>
        </NResult>
      </div>
    </section>
  </div>
</template>

<style scoped>
.link {
  color: var(--brand);
  cursor: pointer;
  font-weight: 600;
}
.steps {
  margin-bottom: 28px;
}
.cond {
  display: grid;
  gap: 16px;
  max-width: 560px;
}
.field {
  display: grid;
  gap: 6px;
}
.field label {
  font-size: 13px;
  color: var(--text-2);
  font-weight: 600;
}
.info {
  display: flex;
  gap: 10px;
  padding: 14px 16px;
  border-radius: 14px;
  background: color-mix(in srgb, var(--brand) 10%, transparent);
  font-size: 13px;
  line-height: 1.6;
}
.actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 16px;
}
.sum {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 10px;
  margin-bottom: 16px;
}
.sum div {
  padding: 14px 16px;
  border-radius: 14px;
  background: var(--surface-2);
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 12.5px;
}
.sum b {
  font-size: 19px;
}
.sum .minus {
  color: var(--good-text);
}
.sum .hl {
  background: var(--brand-grad);
  color: #fff;
}
.done-stats {
  display: flex;
  justify-content: center;
  gap: 16px;
  margin-bottom: 12px;
}
.done-stats div {
  padding: 14px 22px;
  border-radius: 14px;
  background: var(--surface-2);
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.done-stats b {
  font-size: 22px;
}
.done p {
  text-align: center;
  display: flex;
  justify-content: center;
  gap: 6px;
  align-items: center;
}
@media (max-width: 800px) {
  .sum {
    grid-template-columns: 1fr 1fr;
  }
}
</style>

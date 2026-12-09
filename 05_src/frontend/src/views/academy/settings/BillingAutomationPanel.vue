<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { NButton, NInputNumber, NRadioButton, NRadioGroup, NSkeleton, NSwitch, useMessage } from 'naive-ui'
import { CalendarClock, BellRing, Save } from '@lucide/vue'
import { getBillingAutomation, saveBillingAutomation, type BillingAutomationSettings, type BillingAutomationView } from '@/api/billing'

/**
 * 학원 설정 > 수납 알림 > 자동 처리: 매월 지정일 자동 청구, 납부기한 경과 자동 미납 안내 (FR-AC-061, 064).
 * 서버가 매일 오전(청구 09시, 미납 안내 10시 이후)에 처리하고, 밤에는 보내지 않는다.
 */
const message = useMessage()
const view = ref<BillingAutomationView | null>(null)
const form = ref<BillingAutomationSettings | null>(null)
const saving = ref(false)

onMounted(async () => {
  try {
    view.value = await getBillingAutomation()
    form.value = { ...view.value.settings }
  } catch (e) {
    message.error(e instanceof Error ? e.message : '자동 처리 설정을 불러오지 못했습니다.')
  }
})

const dirty = computed(() => !!form.value && !!view.value && JSON.stringify(form.value) !== JSON.stringify(view.value.settings))

const invoiceSummary = computed(() => {
  const f = form.value
  if (!f) return ''
  const month = f.targetMonth === 'NEXT' ? '다음 달' : '그 달'
  return `매월 ${f.invoiceDay}일 오전 9시에 재원생 전체의 ${month} 청구서를 만들고, 납부기한은 ${f.dueDays === 0 ? '당일' : `${f.dueDays}일 뒤`}로 정합니다.${f.sendOnCreate ? ' 만들자마자 보호자에게 청구서를 보냅니다.' : ''} 이미 청구한 학생은 건너뜁니다.`
})
const remindSummary = computed(() => {
  const f = form.value
  if (!f) return ''
  return `납부기한이 ${f.remindAfterDays}일 지나도록 미납이면 오전 10시에 미납 안내를 보내고, 완납할 때까지 ${f.remindEveryDays}일마다 다시 보냅니다. 1건마다 메시지 포인트가 차감됩니다.`
})

async function save() {
  if (!form.value) return
  saving.value = true
  try {
    view.value = await saveBillingAutomation(form.value)
    form.value = { ...view.value.settings }
    message.success('자동 처리 설정을 저장했습니다.')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <section class="auto">
    <h3>자동 처리</h3>
    <NSkeleton v-if="!form" text :repeat="4" />
    <template v-else>
      <div class="card" :class="{ on: form.autoInvoice }">
        <div class="head">
          <CalendarClock :size="18" />
          <strong>매월 자동 청구</strong>
          <NSwitch v-model:value="form.autoInvoice" />
          <small v-if="view?.lastInvoiceRun" class="muted">마지막 실행 {{ view.lastInvoiceRun }}</small>
        </div>
        <div v-if="form.autoInvoice" class="fields">
          <label>청구일 <NInputNumber v-model:value="form.invoiceDay" :min="1" :max="28" size="small" class="num" /> 일</label>
          <label>
            청구 월
            <NRadioGroup v-model:value="form.targetMonth" size="small">
              <NRadioButton value="CURRENT">그 달</NRadioButton>
              <NRadioButton value="NEXT">다음 달 (선납)</NRadioButton>
            </NRadioGroup>
          </label>
          <label>납부기한 <NInputNumber v-model:value="form.dueDays" :min="0" :max="60" size="small" class="num" /> 일 뒤</label>
          <label>만들자마자 발송 <NSwitch v-model:value="form.sendOnCreate" size="small" /></label>
        </div>
        <p v-if="form.autoInvoice" class="muted small">{{ invoiceSummary }}</p>
      </div>

      <div class="card" :class="{ on: form.autoRemind }">
        <div class="head">
          <BellRing :size="18" />
          <strong>자동 미납 안내</strong>
          <NSwitch v-model:value="form.autoRemind" />
          <small v-if="view?.lastRemindRun" class="muted">마지막 실행 {{ view.lastRemindRun }}</small>
        </div>
        <div v-if="form.autoRemind" class="fields">
          <label>납부기한 <NInputNumber v-model:value="form.remindAfterDays" :min="1" :max="60" size="small" class="num" /> 일 경과 시</label>
          <label><NInputNumber v-model:value="form.remindEveryDays" :min="1" :max="30" size="small" class="num" /> 일마다 다시</label>
        </div>
        <p v-if="form.autoRemind" class="muted small">{{ remindSummary }}</p>
      </div>

      <div class="actions">
        <NButton type="primary" :loading="saving" :disabled="!dirty" @click="save"><template #icon><Save :size="16" /></template>자동 처리 저장</NButton>
      </div>
    </template>
  </section>
</template>

<style scoped>
.auto {
  display: grid;
  gap: 10px;
  margin-bottom: 18px;
}
.auto h3 {
  margin: 0;
}
.card {
  border: 1px solid var(--border);
  border-radius: 12px;
  padding: 12px 14px;
  display: grid;
  gap: 10px;
  background: var(--surface);
}
.card.on {
  border-color: var(--brand);
}
.head {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.fields {
  display: flex;
  flex-wrap: wrap;
  gap: 10px 22px;
  font-size: 13.5px;
}
.fields label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.num {
  width: 92px;
}
.small {
  font-size: 12.5px;
  margin: 0;
}
.actions {
  display: flex;
  justify-content: flex-end;
}
</style>

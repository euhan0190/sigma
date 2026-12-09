<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { NButton, NDrawer, NDrawerContent, NRadio, NRadioGroup } from 'naive-ui'
import { CircleCheck, CreditCard, Landmark, Smartphone } from '@lucide/vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { getPortalInvoices, listChildren, ONLINE_PAYMENT, payInvoice, type PortalInvoice } from '@/api/portal'
import { usePortalChild } from './usePortalChild'
import { INVOICE_STATUS } from '@/utils/labels'
import { dayjs, won } from '@/utils/format'

/** 수납·결제 (FR-PT-005). 실제로는 PG 결제창을 띄운 뒤 서버가 PG에 재확인한다 */
const { childId, children } = usePortalChild()
const invoices = ref<PortalInvoice[]>([])
async function load() {
  if (!children.value.length) children.value = await listChildren()
  childId.value ??= children.value[0]?.id ?? null
  if (childId.value) invoices.value = await getPortalInvoices(childId.value)
}
onMounted(load)

const target = ref<PortalInvoice | null>(null)
const method = ref<'CARD' | 'EASY_PAY' | 'VIRTUAL_ACCOUNT'>('CARD')
const paying = ref(false)
const done = ref(false)
async function pay() {
  paying.value = true
  await payInvoice(target.value!.id, method.value)
  paying.value = false
  done.value = true
  load()
}
function close() {
  target.value = null
  done.value = false
}
</script>

<template>
  <div class="invs">
    <h2 class="title">수강료</h2>
    <p v-if="!invoices.length" class="muted small">청구서가 없습니다.</p>
    <div v-for="inv in invoices" :key="inv.id" class="inv rise" :class="{ due: inv.status === 'UNPAID' || inv.status === 'PARTIAL' }">
      <div class="between">
        <strong>{{ inv.title }}</strong>
        <StatusBadge :tone="INVOICE_STATUS[inv.status].tone" :label="INVOICE_STATUS[inv.status].label" />
      </div>
      <div class="amount">{{ won(inv.total - (inv.status === 'PAID' ? 0 : inv.paid)) }}</div>
      <div class="muted small">{{ inv.items.map((i) => i.description).join(', ') }}</div>
      <div v-if="inv.discount" class="muted small">할인 {{ won(inv.discount) }} 적용</div>
      <div class="between foot">
        <span class="muted small">납부기한 {{ dayjs(inv.dueDate).format('M월 D일') }}</span>
        <template v-if="inv.status === 'UNPAID' || inv.status === 'PARTIAL'">
          <NButton v-if="ONLINE_PAYMENT" type="primary" round size="small" @click="target = inv">결제하기</NButton>
          <span v-else class="muted small">학원에서 안내한 방법(계좌이체·방문)으로 납부해 주세요</span>
        </template>
        <span v-else class="muted small">영수증</span>
      </div>
    </div>

    <NDrawer :show="!!target" placement="bottom" height="auto" :auto-focus="false" @update:show="(v: boolean) => !v && close()">
      <NDrawerContent v-if="target" :title="done ? '' : '결제하기'" closable>
        <div v-if="done" class="done">
          <CircleCheck :size="54" class="ok" />
          <h3>결제가 완료되었어요</h3>
          <p class="muted">{{ target.title }} · {{ won(target.total - target.paid || target.total) }}</p>
          <NButton type="primary" block round @click="close">확인</NButton>
        </div>
        <template v-else>
          <div class="sum">
            <span class="muted">{{ target.title }}</span>
            <b>{{ won(target.total - target.paid) }}</b>
          </div>
          <NRadioGroup v-model:value="method" class="methods">
            <label class="m"><NRadio value="CARD" /><CreditCard :size="18" /> 신용·체크카드</label>
            <label class="m"><NRadio value="EASY_PAY" /><Smartphone :size="18" /> 카카오페이·네이버페이·토스</label>
            <label class="m"><NRadio value="VIRTUAL_ACCOUNT" /><Landmark :size="18" /> 가상계좌</label>
          </NRadioGroup>
          <NButton type="primary" block size="large" round :loading="paying" @click="pay">{{ won(target.total - target.paid) }} 결제</NButton>
        </template>
      </NDrawerContent>
    </NDrawer>
  </div>
</template>

<style scoped>
.title {
  font-size: 18px;
  margin: 4px 0 14px;
}
.inv {
  padding: 16px;
  border-radius: 18px;
  background: var(--surface);
  border: 1px solid var(--border);
  margin-bottom: 10px;
}
.inv.due {
  border-color: color-mix(in srgb, var(--brand) 50%, transparent);
  box-shadow: var(--glow);
}
.amount {
  font-size: 24px;
  font-weight: 800;
  margin: 8px 0 4px;
}
.small {
  font-size: 12px;
}
.foot {
  margin-top: 12px;
}
.sum {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 14px;
  border-radius: 14px;
  background: var(--surface-2);
  margin-bottom: 14px;
}
.sum b {
  font-size: 24px;
}
.methods {
  display: grid;
  gap: 8px;
  margin-bottom: 16px;
  width: 100%;
}
.m {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 14px;
  border-radius: 14px;
  border: 1px solid var(--border);
  cursor: pointer;
}
.done {
  text-align: center;
  padding: 10px 0 6px;
}
.ok {
  color: var(--good);
}
/* PC: 청구서 카드를 격자로 */
@media (min-width: 900px) {
  .invs {
    display: grid;
    grid-template-columns: repeat(auto-fill, minmax(320px, 1fr));
    gap: 14px;
    align-items: start;
  }
  .invs > .title,
  .invs > p {
    grid-column: 1 / -1;
  }
  .invs .inv {
    margin: 0;
  }
}
</style>

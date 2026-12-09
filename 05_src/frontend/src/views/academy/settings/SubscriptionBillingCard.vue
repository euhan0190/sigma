<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { NAlert, NButton, NInput, NModal, useDialog, useMessage } from 'naive-ui'
import { CreditCard } from '@lucide/vue'
import { getSubscriptionBilling, registerPaymentMethod, scheduleCancel } from '@/api/admin'
import type { SubscriptionBilling } from '@/api/settingsReal'
import { date, won } from '@/utils/format'

/**
 * 구독·결제 > 결제수단·해지 예약·밀린 결제 (FR-AC-103, FR-PA-014).
 * 결제사(PG)는 아직 정하지 않았다. 연동 전에는 결제수단 등록이 막혀 있고, 개발용 가짜 결제사(fake)에서는 테스트 빌링키를 직접 넣는다.
 */
const emit = defineEmits<{ changed: [] }>()
const message = useMessage()
const dialog = useDialog()
const b = ref<SubscriptionBilling | null>(null)
const keyDialog = ref(false)
const billingKey = ref('')
const saving = ref(false)

async function load() {
  try {
    b.value = await getSubscriptionBilling()
  } catch {
    b.value = null
  }
}
onMounted(load)
const periodEnd = () => (b.value?.currentPeriodEnd ? date(b.value.currentPeriodEnd) : '이용 기간 종료일')

function openRegister() {
  if (!b.value?.gateway) {
    message.info('결제사 연동을 준비하고 있습니다. 연동 전에는 고객센터에서 결제를 도와드립니다.')
    return
  }
  billingKey.value = ''
  keyDialog.value = true
}

async function register() {
  if (!billingKey.value.trim()) return message.warning('빌링키를 입력하세요.')
  saving.value = true
  try {
    b.value = await registerPaymentMethod(billingKey.value.trim())
    keyDialog.value = false
    message.success(b.value.status === 'ACTIVE' ? '결제수단을 등록했습니다.' : '결제수단을 등록했지만 결제가 아직 완료되지 않았습니다.')
    emit('changed')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '등록하지 못했습니다.')
  } finally {
    saving.value = false
  }
}

function toggleCancel() {
  const cancel = !b.value!.cancelAtPeriodEnd
  dialog.warning({
    title: cancel ? '구독 해지 예약' : '해지 예약 취소',
    content: cancel
      ? `이번 이용 기간이 끝나는 ${periodEnd()}에 해지됩니다. 해지 후 30일 동안 데이터를 내려받을 수 있고, 그 뒤 데이터는 파기됩니다.`
      : '해지 예약을 취소하고 다음 결제일에 계속 결제합니다.',
    positiveText: cancel ? '해지 예약' : '예약 취소',
    negativeText: '닫기',
    onPositiveClick: async () => {
      try {
        b.value = await scheduleCancel(cancel)
        message.success(cancel ? '해지를 예약했습니다.' : '해지 예약을 취소했습니다.')
      } catch (e) {
        message.error(e instanceof Error ? e.message : '처리하지 못했습니다.')
      }
    },
  })
}
</script>

<template>
  <div v-if="b" class="billing">
    <NAlert v-if="b.status === 'SUSPENDED'" type="error" :bordered="false" title="구독이 정지되어 조회만 할 수 있습니다">
      <template v-if="b.outstanding">밀린 구독료 {{ won(b.outstanding.amount) }}<template v-if="b.outstanding.lastFailure"> ({{ b.outstanding.lastFailure }})</template>. </template>결제수단을 등록하면 바로 결제하고 복구합니다.
    </NAlert>
    <NAlert v-else-if="b.status === 'PAST_DUE'" type="warning" :bordered="false" title="구독료 결제에 실패했습니다">
      <template v-if="b.outstanding">{{ won(b.outstanding.amount) }}<template v-if="b.outstanding.lastFailure"> · {{ b.outstanding.lastFailure }}</template>. </template>
      <template v-if="b.outstanding?.nextRetryAt">{{ date(b.outstanding.nextRetryAt) }}에 다시 결제합니다. </template>
      <template v-if="b.suspendAt">{{ date(b.suspendAt) }}까지 결제되지 않으면 조회만 가능하게 정지됩니다. </template>
      결제수단을 바꾸면 바로 다시 결제합니다.
    </NAlert>
    <NAlert v-if="b.cancelAtPeriodEnd" type="info" :bordered="false">{{ periodEnd() }}에 해지될 예정입니다.</NAlert>

    <div class="card-line">
      <CreditCard :size="15" />
      <span>{{ b.cardDisplay ?? (b.gateway ? '등록된 결제수단이 없습니다' : '등록된 결제수단이 없습니다 (결제 연동 준비 중)') }}</span>
      <NButton text type="primary" size="small" @click="openRegister">{{ b.cardDisplay ? '변경' : '등록' }}</NButton>
      <span class="spacer" />
      <NButton v-if="b.status !== 'SUSPENDED'" text size="small" @click="toggleCancel">{{ b.cancelAtPeriodEnd ? '해지 예약 취소' : '해지 예약' }}</NButton>
    </div>

    <NModal v-model:show="keyDialog" preset="card" title="결제수단 등록" style="max-width: 420px">
      <p class="muted small">
        <template v-if="b.gateway === 'fake'">개발용 가짜 결제사입니다. <code>fake-</code>로 시작하는 빌링키는 결제가 되고, <code>fake-fail</code>로 시작하면 항상 실패합니다.</template>
        <template v-else>결제사 결제창에서 카드를 등록하세요.</template>
      </p>
      <NInput v-model:value="billingKey" placeholder="fake-ok-1234" @keyup.enter="register" />
      <template #footer>
        <div style="display: flex; justify-content: flex-end; gap: 8px">
          <NButton @click="keyDialog = false">취소</NButton>
          <NButton type="primary" :loading="saving" @click="register">등록</NButton>
        </div>
      </template>
    </NModal>
  </div>
</template>

<style scoped>
.billing {
  display: grid;
  gap: 8px;
  margin-top: 14px;
}
.card-line {
  display: flex;
  align-items: center;
  gap: 6px;
  padding-top: 12px;
  border-top: 1px solid var(--border);
  font-size: 13px;
}
.spacer {
  flex: 1;
}
.small {
  font-size: 12.5px;
}
</style>

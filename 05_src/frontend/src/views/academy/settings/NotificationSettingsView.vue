<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { NButton, NInputNumber, NSwitch, NTabPane, NTabs, useMessage } from 'naive-ui'
import { Bell, DoorOpen, Receipt, Smartphone } from '@lucide/vue'
import { useRoute, useRouter } from 'vue-router'
import CheckinNotifyPanel from './CheckinNotifyPanel.vue'
import BillingMessagePanel from './BillingMessagePanel.vue'
import SmsDevicePanel from './SmsDevicePanel.vue'
import PageHeader from '@/components/PageHeader.vue'
import { NOTIFICATION_RULES } from '@/api/admin'
import { isReal } from '@/api/client'
import { getNotificationRules, saveNotificationRule } from '@/api/settingsReal'

/** 알림 설정: 자동 알림·등하원 알림·수납 알림·휴대폰 문자 (FR-AC-102) */
const message = useMessage()
const route = useRoute()
const tab = ref(typeof route.query.tab === 'string' ? route.query.tab : 'noti')
// 탭을 주소에 남긴다 (새로고침·링크 공유, 실제 데이터 탭의 '미리보기' 표시 구분)
const router = useRouter()
watch(tab, (value) => router.replace({ query: { ...route.query, tab: value } }))
const REAL = isReal('settings')
const rules = ref(NOTIFICATION_RULES.map((r) => ({ ...r, value: Number(r.option || 0), managedByCheckin: false })))
onMounted(async () => {
  if (REAL) rules.value = (await getNotificationRules()).map((r) => ({ ...r, value: Number(r.option || 0) }))
})

/** 자동 알림 켜기·끄기·옵션 저장 */
async function saveRule(r: (typeof rules.value)[number]) {
  if (!REAL) return message.success('저장했습니다.')
  try {
    rules.value = (await saveNotificationRule(r.code, r.enabled, r.value || undefined)).map((x) => ({ ...x, value: Number(x.option || 0) }))
    message.success(`${r.label}: ${r.enabled ? '켬' : '끔'}`)
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  }
}
</script>

<template>
  <div class="page">
    <PageHeader title="알림 설정" description="자동 알림, 등하원·수납 알림 문구, 휴대폰 문자 발송" />
    <section class="card rise">
      <NTabs v-model:value="tab" type="line" animated>
        <NTabPane name="noti">
          <template #tab><Bell :size="15" style="margin-right: 6px" />자동 알림</template>
          <p v-if="REAL" class="muted small rule-note">설정은 저장되며, 각 알림은 해당 기능(청구·결석 알림 등)이 연결되면 자동으로 발송됩니다. 지금 실제로 발송되는 알림은 등원·하원 알림입니다.</p>
          <div v-for="r in rules" :key="r.code" class="rule" :class="{ off: !r.enabled }">
            <div class="grow">
              <strong>{{ r.label }}</strong>
              <div class="muted small">{{ r.desc }}</div>
            </div>
            <div v-if="r.code === 'INVOICE_OVERDUE'" class="row small">
              기한 <NInputNumber v-model:value="r.value" size="small" :min="1" :max="30" style="width: 80px" @blur="saveRule(r)" /> 일 경과 후
            </div>
            <div v-if="r.code === 'LESSON_REMINDER'" class="row small">
              수업 <NInputNumber v-model:value="r.value" size="small" :min="10" :step="10" style="width: 90px" @blur="saveRule(r)" /> 분 전
            </div>
            <NButton v-if="r.managedByCheckin" size="small" secondary @click="tab = 'checkin'">{{ r.enabled ? '켜짐 · ' : '' }}등하원 알림에서 설정</NButton>
            <NSwitch v-else v-model:value="r.enabled" @update:value="saveRule(r)" />
          </div>
        </NTabPane>
        <NTabPane name="checkin">
          <template #tab><DoorOpen :size="15" style="margin-right: 6px" />등하원 알림</template>
          <CheckinNotifyPanel />
        </NTabPane>
        <NTabPane name="billing-messages">
          <template #tab><Receipt :size="15" style="margin-right: 6px" />수납 알림</template>
          <BillingMessagePanel />
        </NTabPane>
        <NTabPane name="sms-device">
          <template #tab><Smartphone :size="15" style="margin-right: 6px" />휴대폰 문자</template>
          <SmsDevicePanel />
        </NTabPane>
      </NTabs>
    </section>
  </div>
</template>

<style scoped>
.rule-note {
  margin: 4px 0 4px;
}
.rule {
  display: flex;
  align-items: center;
  gap: 16px;
  padding: 16px 4px;
  border-bottom: 1px solid var(--border);
}
.rule.off strong {
  color: var(--text-3);
}
.grow {
  flex: 1;
}
.small {
  font-size: 12.5px;
}
</style>

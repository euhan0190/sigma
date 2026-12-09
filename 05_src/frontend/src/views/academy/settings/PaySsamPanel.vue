<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { NAlert, NButton, NForm, NFormItem, NInput, NInputNumber, NRadioButton, NRadioGroup, NSpin, NSwitch, useMessage } from 'naive-ui'
import { CreditCard, PlugZap, ShieldCheck } from '@lucide/vue'
import SecretField from '@/components/SecretField.vue'
import CopyField from '@/components/CopyField.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { getPaySsam, savePaySsam, testPaySsam, type PaySsamInput, type PaySsamSettings } from '@/api/payssam'
import { fromNow } from '@/utils/format'

/** 학원 설정 > 결제선생: 학원별 결제선생(페이민트) API Key·사업장 코드·발송 방식 */
const message = useMessage()
const data = ref<PaySsamSettings | null>(null)
const form = ref<PaySsamInput>({ enabled: false, env: 'SANDBOX', baseUrl: null, apiKey: null, member: '', merchant: '', sendType: 'TALK', billIssuer: '', expireDays: 14 })
const formKey = ref(0)
const saving = ref(false)
const testing = ref(false)

function apply(d: PaySsamSettings) {
  data.value = d
  form.value = {
    enabled: d.enabled,
    env: d.env,
    baseUrl: d.baseUrl,
    apiKey: null,
    member: d.member ?? '',
    merchant: d.merchant ?? '',
    sendType: d.sendType,
    billIssuer: d.billIssuer ?? '',
    expireDays: d.expireDays,
  }
  formKey.value++
}
onMounted(async () => {
  try {
    apply(await getPaySsam())
  } catch (e) {
    message.error(e instanceof Error ? e.message : '결제선생 설정을 불러오지 못했습니다.')
  }
})

async function save() {
  saving.value = true
  try {
    apply(await savePaySsam(form.value))
    message.success(form.value.enabled ? '저장했습니다. [연결 테스트]로 확인하세요.' : '저장했습니다.')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    saving.value = false
  }
}
async function test() {
  testing.value = true
  try {
    const r = await testPaySsam()
    r.ok ? message.success(r.message) : message.error(r.message)
    apply(await getPaySsam())
  } catch (e) {
    message.error(e instanceof Error ? e.message : '테스트하지 못했습니다.')
  } finally {
    testing.value = false
  }
}

const STATUS = {
  OFF: { tone: 'neutral', label: '사용 안 함' },
  NOT_TESTED: { tone: 'info', label: '테스트 전' },
  OK: { tone: 'good', label: '연결됨' },
  ERROR: { tone: 'critical', label: '연결 오류' },
} as const
</script>

<template>
  <NSpin :show="!data">
    <div v-if="data" :key="formKey" class="pay">
      <NAlert type="info" :bordered="false">
        <template #icon><ShieldCheck :size="18" /></template>
        결제선생(페이민트)과 계약한 뒤 받은 API Key와 사업장 코드를 넣으면, 청구서의 [결제 안내 발송]이 결제선생 모바일 청구서로 나가고 보호자가 결제하면 수납이 자동으로 기록됩니다.
        API Key는 암호화해 저장하고 끝 4자리만 보여 줍니다.
      </NAlert>

      <section class="now">
        <CreditCard :size="18" />
        <div class="grow">
          <strong>결제선생 연동</strong>
          <div class="muted small">
            <template v-if="data.lastTestedAt">{{ fromNow(data.lastTestedAt) }} 테스트 · {{ data.lastTestMessage }}</template>
            <template v-else>저장한 뒤 [연결 테스트]로 API Key와 사업장 코드를 확인하세요.</template>
          </div>
        </div>
        <StatusBadge :tone="STATUS[data.status].tone" :label="STATUS[data.status].label" />
        <NButton size="small" secondary :loading="testing" :disabled="!data.apiKey.configured" @click="test"><template #icon><PlugZap :size="15" /></template>연결 테스트</NButton>
      </section>

      <NForm label-placement="left" label-width="150" class="form">
        <NFormItem label="사용">
          <NSwitch v-model:value="form.enabled" />
          <span class="muted small hint">켜면 청구서 결제 안내를 결제선생으로 보냅니다 (끄면 학원 문자·알림톡).</span>
        </NFormItem>
        <NFormItem label="환경">
          <NRadioGroup v-model:value="form.env">
            <NRadioButton value="SANDBOX">개발 (Sandbox)</NRadioButton>
            <NRadioButton value="PROD">운영</NRadioButton>
          </NRadioGroup>
        </NFormItem>
        <NFormItem v-if="form.env === 'SANDBOX'" label="API 주소">
          <code class="muted">{{ data!.sandboxUrl }}</code>
          <span class="muted small hint">개발 환경은 20,000원 이상만 청구할 수 있습니다.</span>
        </NFormItem>
        <NFormItem v-else label="운영 API 주소">
          <NInput v-model:value="form.baseUrl" placeholder="연동 검수 후 결제선생이 알려 준 주소 (https://...)" />
        </NFormItem>
        <NFormItem label="API Key">
          <SecretField v-model="form.apiKey" :current="data!.apiKey" placeholder="결제선생에서 받은 API Key" />
        </NFormItem>
        <NFormItem label="파트너 사용자 코드">
          <NInput v-model:value="form.member" placeholder="member" :input-props="{ spellcheck: false }" />
        </NFormItem>
        <NFormItem label="파트너 매장 코드">
          <NInput v-model:value="form.merchant" placeholder="merchant" :input-props="{ spellcheck: false }" />
        </NFormItem>
        <NFormItem label="발송 방식">
          <div class="col">
            <NRadioGroup v-model:value="form.sendType">
              <NRadioButton value="TALK">결제선생 알림톡</NRadioButton>
              <NRadioButton value="URL">결제 링크만 받기</NRadioButton>
            </NRadioGroup>
            <span class="muted small">
              {{ form.sendType === 'TALK' ? '결제선생이 보호자에게 카카오 알림톡으로 모바일 청구서를 보냅니다 (쌤포인트 차감, 학원 문자 포인트는 쓰지 않음).' : '결제 링크를 받아 학원 문자·알림톡으로 보냅니다. 학원 설정 > 수납 알림 문구에 #{결제링크}를 넣으세요.' }}
            </span>
          </div>
        </NFormItem>
        <NFormItem label="청구서 발급처명">
          <NInput v-model:value="form.billIssuer" placeholder="비우면 결제선생에 등록된 사업장명" maxlength="50" />
        </NFormItem>
        <NFormItem label="청구서 유효기간">
          <NInputNumber v-model:value="form.expireDays" :min="1" :max="90" style="width: 160px"><template #suffix>일</template></NInputNumber>
          <span class="muted small hint">발송일부터 (납부기한이 더 늦으면 납부기한까지)</span>
        </NFormItem>
        <NFormItem label="결제 완료 콜백">
          <div class="col grow">
            <CopyField :value="data!.callbackUrl" />
            <span class="muted small">청구서를 보낼 때 이 주소를 자동으로 넘깁니다. 결제선생 방화벽 등록이 필요하면 이 주소를 알려 주세요.</span>
          </div>
        </NFormItem>
      </NForm>
      <div class="actions">
        <NButton type="primary" :loading="saving" @click="save">저장</NButton>
      </div>
    </div>
  </NSpin>
</template>

<style scoped>
.pay {
  display: flex;
  flex-direction: column;
  gap: 14px;
  max-width: 820px;
}
.now {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 14px 16px;
  border-radius: 14px;
  border: 1px solid var(--border);
  background: var(--surface);
}
.grow {
  flex: 1;
  min-width: 0;
}
.col {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.small {
  font-size: 12px;
}
.hint {
  margin-left: 10px;
}
.actions {
  display: flex;
  justify-content: flex-end;
}
@media (max-width: 700px) {
  .now {
    flex-wrap: wrap;
  }
}
</style>

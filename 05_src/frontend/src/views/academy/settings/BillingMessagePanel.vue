<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { NAlert, NButton, NFormItem, NInput, NRadioButton, NRadioGroup, NSkeleton, NTabPane, NTabs, useMessage } from 'naive-ui'
import { MessageCircle, MessageSquareText, Receipt, RotateCcw, Save } from '@lucide/vue'
import StatusBadge from '@/components/StatusBadge.vue'
import BillingAutomationPanel from './BillingAutomationPanel.vue'
import { getBillingMessages, renderMessage, saveBillingMessage, type BillingMessageKind, type BillingMessageSettings, type MessageChannel } from '@/api/billing'
import { useAppStore } from '@/stores/app'

/**
 * 학원 설정 > 수납 알림: 청구서 발송·미납 안내를 문자로 보낼지 카카오 알림톡으로 보낼지와 기본 문구.
 * 문자 문구와 알림톡 문구(카카오 승인 본문)는 따로 저장되어, 발송 방법을 바꿔도 다른 쪽 문구가 남는다.
 */
const app = useAppStore()
const route = useRoute()
const router = useRouter()
const message = useMessage()
const data = ref<BillingMessageSettings | null>(null)
const tab = ref<BillingMessageKind>(route.query.kind === 'INVOICE_REMIND' ? 'INVOICE_REMIND' : 'INVOICE_SEND')
type Form = { channel: MessageChannel; smsContent: string; alimtalkTemplateCode: string; alimtalkContent: string }
const forms = ref<Record<BillingMessageKind, Form> | null>(null)
const saving = ref(false)

function fill(d: BillingMessageSettings) {
  data.value = d
  forms.value = Object.fromEntries(
    d.settings.map((s) => [s.kind, { channel: s.channel, smsContent: s.smsContent, alimtalkTemplateCode: s.alimtalkTemplateCode ?? '', alimtalkContent: s.alimtalkContent ?? '' }]),
  ) as Record<BillingMessageKind, Form>
}
onMounted(async () => {
  try {
    fill(await getBillingMessages())
  } catch (e) {
    message.error(e instanceof Error ? e.message : '설정을 불러오지 못했습니다.')
  }
})

const KIND = {
  INVOICE_SEND: { label: '청구서·결제 안내', desc: '청구서 화면의 "결제 안내 발송", 월 일괄 청구의 "발행 즉시 발송"에 쓰입니다.', back: '/billing/invoices' },
  INVOICE_REMIND: { label: '미납 안내', desc: '월별 수납 > 미납 관리 탭의 "독촉"에 쓰입니다.', back: '/billing/collect?tab=overdue' },
} as const
const VAR_HINT: Record<string, string> = { 학원명: '학원 이름', 학생명: '학생 이름', 보호자명: '보호자 이름', 제목: '예: 10월 수강료', 청구번호: '예: 2026-10-0012', 금액: '남은 금액 (예: 280,000)', 기한: '납부기한', 건수: '미납 청구서 수', 포털링크: '학부모 포털 수납 화면 주소' }

const form = computed(() => forms.value?.[tab.value])
const setting = computed(() => data.value?.settings.find((s) => s.kind === tab.value))
const sample = computed<Record<string, string>>(() => ({
  학원명: app.me?.tenant?.name ?? '시그마 수학·영어학원',
  학생명: '김민준',
  보호자명: '이수진',
  제목: '10월 수강료',
  청구번호: '2026-10-0012',
  금액: '280,000',
  기한: '2026-10-10',
  건수: '2',
  포털링크: `${location.origin}${location.pathname}#/portal/invoices`,
}))
const preview = computed(() => (form.value ? renderMessage(form.value.channel === 'ALIMTALK' ? form.value.alimtalkContent : form.value.smsContent, sample.value) : ''))

/** 문자 90바이트(한글 45자) 초과 → 장문(LMS) */
function smsType(text: string) {
  let bytes = 0
  for (const c of text) bytes += c.charCodeAt(0) > 127 ? 2 : 1
  return bytes > 90 ? `장문(LMS) · ${bytes}바이트` : `단문(SMS) · ${bytes}/90바이트`
}
function insert(field: 'smsContent' | 'alimtalkContent', name: string) {
  form.value![field] = `${form.value![field]}#{${name}}`
}
function resetSms() {
  form.value!.smsContent = data.value!.defaults[tab.value]
}

async function save() {
  const f = form.value!
  saving.value = true
  try {
    fill(await saveBillingMessage(tab.value, { channel: f.channel, smsContent: f.smsContent, alimtalkTemplateCode: f.alimtalkTemplateCode.trim() || null, alimtalkContent: f.alimtalkContent.trim() || null }))
    message.success(`${KIND[tab.value].label} 설정을 저장했습니다.`)
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <div v-if="!data || !forms" class="loading"><NSkeleton text :repeat="6" /></div>
  <div v-else class="wrap">
    <BillingAutomationPanel />
    <div class="intro">
      <div>
        <h3>수납 알림</h3>
        <p class="muted">청구서·미납 안내를 보낼 방법과 기본 문구를 정합니다. 보내기 전 확인 화면에서 학생별로 채워진 내용을 다시 보여 줍니다. 건당 메시지 포인트는 운영사가 정한 단가로 차감됩니다 (잔액 {{ data.pointBalance.toLocaleString() }}P)</p>
      </div>
      <NButton secondary @click="router.push(KIND[tab].back)"><template #icon><Receipt :size="16" /></template>{{ tab === 'INVOICE_SEND' ? '청구서로' : '미납 관리로' }}</NButton>
    </div>

    <NTabs v-model:value="tab" type="segment" class="kinds">
      <NTabPane v-for="(k, key) in KIND" :key="key" :name="key" :tab="k.label" />
    </NTabs>

    <template v-if="form && setting">
      <p class="muted small desc">
        {{ KIND[tab].desc }}
        <StatusBadge :tone="setting.customized ? 'info' : 'neutral'" :label="setting.customized ? '학원 설정' : '기본 문구 사용 중'" />
      </p>

      <NFormItem label="발송 방법" :show-feedback="false">
        <NRadioGroup v-model:value="form.channel" size="large">
          <NRadioButton value="SMS"><MessageSquareText :size="15" class="ic" />문자 (SMS·LMS)</NRadioButton>
          <NRadioButton value="ALIMTALK"><MessageCircle :size="15" class="ic" />카카오 알림톡</NRadioButton>
        </NRadioGroup>
      </NFormItem>

      <div class="cols">
        <section class="msg" :class="{ active: form.channel === 'SMS' }">
          <h4><MessageSquareText :size="15" /> 문자 문구 <StatusBadge v-if="form.channel === 'SMS'" tone="good" label="사용 중" /></h4>
          <p class="muted tiny">심사 없이 바로 보낼 수 있습니다. 한글 45자를 넘으면 장문(LMS)으로 보냅니다.</p>
          <NInput v-model:value="form.smsContent" type="textarea" :autosize="{ minRows: 4, maxRows: 8 }" :maxlength="1000" />
          <div class="vars">
            <button v-for="v in data.variables[tab]" :key="v" type="button" :title="VAR_HINT[v]" @click="insert('smsContent', v)">#{{ '{' }}{{ v }}{{ '}' }}</button>
            <NButton text size="tiny" class="reset" @click="resetSms"><template #icon><RotateCcw :size="12" /></template>기본 문구</NButton>
          </div>
        </section>

        <section class="msg" :class="{ active: form.channel === 'ALIMTALK' }">
          <h4><MessageCircle :size="15" /> 카카오 알림톡 <StatusBadge v-if="form.channel === 'ALIMTALK'" tone="good" label="사용 중" /></h4>
          <p class="muted tiny">카카오 심사를 통과한 템플릿만 보낼 수 있습니다. 승인된 본문과 글자 하나까지 같게 입력하세요. 실패하면 문자로 대체 발송됩니다.</p>
          <NInput v-model:value="form.alimtalkTemplateCode" placeholder="템플릿 코드 (예: INVOICE_01)" class="code" />
          <NInput v-model:value="form.alimtalkContent" type="textarea" :autosize="{ minRows: 4, maxRows: 8 }" :maxlength="1000" placeholder="승인받은 알림톡 본문" />
          <div class="vars">
            <button v-for="v in data.variables[tab]" :key="v" type="button" :title="VAR_HINT[v]" @click="insert('alimtalkContent', v)">#{{ '{' }}{{ v }}{{ '}' }}</button>
          </div>
        </section>
      </div>

      <NAlert v-if="form.channel === 'ALIMTALK' && (!form.alimtalkTemplateCode.trim() || !form.alimtalkContent.trim())" type="warning" :bordered="false">
        알림톡으로 보내려면 템플릿 코드와 본문을 모두 입력하세요.
      </NAlert>

      <div class="preview">
        <span class="muted tiny">미리보기 ({{ form.channel === 'ALIMTALK' ? '카카오 알림톡' : smsType(preview) }}) · 예시 값으로 채움</span>
        <p>{{ preview || '문구를 입력하세요' }}</p>
      </div>
      <p class="muted tiny">변수: <span v-for="v in data.variables[tab]" :key="v" class="hint">#{{ '{' }}{{ v }}{{ '}' }} {{ VAR_HINT[v] }}</span></p>

      <div class="actions">
        <NButton type="primary" :loading="saving" @click="save"><template #icon><Save :size="16" /></template>{{ KIND[tab].label }} 저장</NButton>
      </div>
    </template>
  </div>
</template>

<style scoped>
.wrap {
  display: grid;
  gap: 10px;
  padding-top: 6px;
}
.intro {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 16px;
  flex-wrap: wrap;
}
.intro h3 {
  margin: 0 0 4px;
}
.kinds {
  max-width: 420px;
}
.desc {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin: 0;
}
.ic {
  margin-right: 6px;
  vertical-align: -2px;
}
.cols {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 14px;
}
.msg {
  display: grid;
  gap: 8px;
  align-content: start;
  padding: 14px;
  border: 1px solid var(--border);
  border-radius: 14px;
  opacity: 0.7;
  transition: opacity 0.2s, border-color 0.2s;
}
.msg.active {
  opacity: 1;
  border-color: var(--brand);
}
.msg h4 {
  margin: 0;
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 14px;
}
.vars {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  align-items: center;
}
.vars button {
  border: 1px solid var(--border);
  background: var(--surface-2);
  color: var(--text-2);
  border-radius: 999px;
  padding: 2px 9px;
  font-size: 12px;
  cursor: pointer;
}
.vars button:hover {
  border-color: var(--brand);
  color: var(--brand);
}
.reset {
  margin-left: auto;
}
.preview {
  padding: 12px 14px;
  border-radius: 14px;
  background: color-mix(in srgb, #fee500 18%, var(--surface-2));
}
.preview p {
  margin: 6px 0 0;
  white-space: pre-wrap;
  font-size: 13.5px;
  line-height: 1.6;
}
.tiny {
  font-size: 12px;
  margin: 0;
}
.small {
  font-size: 12.5px;
}
.hint {
  margin-right: 10px;
  white-space: nowrap;
}
.actions {
  display: flex;
  justify-content: flex-end;
}
@media (max-width: 900px) {
  .cols {
    grid-template-columns: 1fr;
  }
}
</style>

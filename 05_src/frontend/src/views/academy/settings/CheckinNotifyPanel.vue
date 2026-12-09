<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { NAlert, NButton, NForm, NFormItem, NInput, NRadioButton, NRadioGroup, NSkeleton, useMessage } from 'naive-ui'
import { BellOff, MessageCircle, MessageSquareText, MonitorSmartphone, Save } from '@lucide/vue'
import { getCheckinNotifySetting, renderPreview, saveCheckinNotifySetting, type CheckinNotifySetting, type NotifyChannel } from '@/api/checkin'
import { useAppStore } from '@/stores/app'

/** 학원 설정 > 등하원 알림: 출결 등록 앱에서 등원·하원하면 보호자에게 보낼 방법과 문구 */
const app = useAppStore()
const router = useRouter()
const message = useMessage()
const setting = ref<CheckinNotifySetting | null>(null)
const form = ref({ channel: 'NONE' as NotifyChannel, checkInContent: '', checkOutContent: '', checkInTemplateCode: '', checkOutTemplateCode: '' })
const saving = ref(false)

onMounted(async () => {
  try {
    setting.value = await getCheckinNotifySetting()
    const s = setting.value
    form.value = { channel: s.channel, checkInContent: s.checkInContent, checkOutContent: s.checkOutContent, checkInTemplateCode: s.checkInTemplateCode ?? '', checkOutTemplateCode: s.checkOutTemplateCode ?? '' }
  } catch (e) {
    message.error(e instanceof Error ? e.message : '설정을 불러오지 못했습니다.')
  }
})

const academyName = computed(() => app.me?.tenant?.name ?? '시그마 수학·영어학원')
const sample = computed(() => {
  const d = new Date()
  return { 학생명: '김민준', 학원명: academyName.value, 시각: d.toLocaleTimeString('ko-KR', { hour: '2-digit', minute: '2-digit', hour12: false }), 날짜: `${d.getMonth() + 1}월 ${d.getDate()}일` }
})
const previewIn = computed(() => renderPreview(form.value.checkInContent, { ...sample.value, 구분: '등원' }))
const previewOut = computed(() => renderPreview(form.value.checkOutContent, { ...sample.value, 구분: '하원' }))
/** 문자 90바이트(한글 45자) 초과 → 장문(LMS) */
function smsType(text: string) {
  let bytes = 0
  for (const c of text) bytes += c.charCodeAt(0) > 127 ? 2 : 1
  return bytes > 90 ? `장문(LMS) · ${bytes}바이트` : `단문(SMS) · ${bytes}/90바이트`
}

function insert(field: 'checkInContent' | 'checkOutContent', name: string) {
  form.value[field] = `${form.value[field]}#{${name}}`
}

async function save() {
  saving.value = true
  try {
    setting.value = await saveCheckinNotifySetting({
      ...form.value,
      checkInTemplateCode: form.value.checkInTemplateCode.trim() || null,
      checkOutTemplateCode: form.value.checkOutTemplateCode.trim() || null,
    })
    message.success('등하원 알림 설정을 저장했습니다.')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <div v-if="!setting" class="loading"><NSkeleton text :repeat="6" /></div>
  <div v-else class="wrap">
    <div class="intro">
      <div>
        <h3>등하원 알림</h3>
        <p class="muted">학생이 <b>출결 등록 앱</b>에서 번호를 눌러 등원·하원하면 기본 보호자 1명에게 바로 알립니다. 건당 메시지 포인트는 운영사가 정한 단가로 차감됩니다 (잔액 {{ setting.pointBalance.toLocaleString() }}P)</p>
      </div>
      <NButton secondary @click="router.push('/checkin')"><template #icon><MonitorSmartphone :size="16" /></template>출결 등록 앱 열기</NButton>
    </div>

    <NForm label-placement="top">
      <NFormItem label="발송 방법">
        <NRadioGroup v-model:value="form.channel" size="large" class="channels">
          <NRadioButton value="NONE"><BellOff :size="15" class="ic" />사용 안 함</NRadioButton>
          <NRadioButton value="SMS"><MessageSquareText :size="15" class="ic" />문자 (SMS)</NRadioButton>
          <NRadioButton value="ALIMTALK"><MessageCircle :size="15" class="ic" />카카오 알림톡</NRadioButton>
        </NRadioGroup>
      </NFormItem>

      <NAlert v-if="form.channel === 'ALIMTALK'" type="info" :bordered="false" class="tip">
        알림톡은 카카오 심사를 통과한 템플릿만 보낼 수 있습니다. 대행사 콘솔에 등원·하원 템플릿을 등록·승인받은 뒤, <b>승인된 본문과 글자 하나까지 똑같이</b> 아래에 입력하고 템플릿 코드를 넣으세요. 알림톡이 실패하면 문자로 대체 발송됩니다(운영 설정에 따라).
      </NAlert>
      <NAlert v-else-if="form.channel === 'SMS'" type="default" :bordered="false" class="tip">
        문자는 심사 없이 바로 보낼 수 있습니다. 한글 45자를 넘으면 장문(LMS)으로 보냅니다.
      </NAlert>

      <div class="messages" :class="{ off: form.channel === 'NONE' }">
        <section class="msg">
          <h4><span class="dot IN" />등원 문구</h4>
          <NInput v-model:value="form.checkInContent" type="textarea" :autosize="{ minRows: 3, maxRows: 6 }" :maxlength="1000" :disabled="form.channel === 'NONE'" />
          <div class="vars">
            <button v-for="v in setting.variables" :key="v" type="button" :disabled="form.channel === 'NONE'" @click="insert('checkInContent', v)">#{{ '{' }}{{ v }}{{ '}' }}</button>
          </div>
          <NFormItem v-if="form.channel === 'ALIMTALK'" label="등원 알림톡 템플릿 코드" :show-feedback="false"><NInput v-model:value="form.checkInTemplateCode" placeholder="예: CHECK_IN_01" /></NFormItem>
          <div class="preview">
            <span class="muted tiny">미리보기<template v-if="form.channel === 'SMS'"> · {{ smsType(previewIn) }}</template></span>
            <p>{{ previewIn }}</p>
          </div>
        </section>
        <section class="msg">
          <h4><span class="dot OUT" />하원 문구</h4>
          <NInput v-model:value="form.checkOutContent" type="textarea" :autosize="{ minRows: 3, maxRows: 6 }" :maxlength="1000" :disabled="form.channel === 'NONE'" />
          <div class="vars">
            <button v-for="v in setting.variables" :key="v" type="button" :disabled="form.channel === 'NONE'" @click="insert('checkOutContent', v)">#{{ '{' }}{{ v }}{{ '}' }}</button>
          </div>
          <NFormItem v-if="form.channel === 'ALIMTALK'" label="하원 알림톡 템플릿 코드" :show-feedback="false"><NInput v-model:value="form.checkOutTemplateCode" placeholder="예: CHECK_OUT_01" /></NFormItem>
          <div class="preview">
            <span class="muted tiny">미리보기<template v-if="form.channel === 'SMS'"> · {{ smsType(previewOut) }}</template></span>
            <p>{{ previewOut }}</p>
          </div>
        </section>
      </div>
      <p class="muted tiny">쓸 수 있는 변수: #{학생명} #{학원명} #{시각} (예: 14:05) #{날짜} (예: 10월 13일) #{구분} (등원/하원)</p>
    </NForm>

    <div class="actions">
      <NButton type="primary" :loading="saving" @click="save"><template #icon><Save :size="16" /></template>저장</NButton>
    </div>
  </div>
</template>

<style scoped>
.wrap {
  display: grid;
  gap: 8px;
  padding-top: 6px;
}
.intro {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 16px;
  flex-wrap: wrap;
  margin-bottom: 6px;
}
.intro h3 {
  margin: 0 0 4px;
}
.intro p {
  margin: 0;
  font-size: 13px;
}
.channels :deep(.n-radio-button) {
  display: inline-flex;
  align-items: center;
}
.ic {
  margin-right: 6px;
  vertical-align: -2px;
}
.tip {
  margin-bottom: 14px;
}
.messages {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 16px;
}
.messages.off {
  opacity: 0.55;
}
.msg {
  display: grid;
  gap: 8px;
  padding: 14px;
  border: 1px solid var(--border);
  border-radius: 14px;
  background: var(--surface-2);
}
.msg h4 {
  margin: 0;
  display: flex;
  align-items: center;
  gap: 8px;
}
.dot {
  width: 10px;
  height: 10px;
  border-radius: 50%;
}
.dot.IN {
  background: #0c8a5a;
}
.dot.OUT {
  background: #2f6fd6;
}
.vars {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
}
.vars button {
  font: inherit;
  font-size: 12px;
  padding: 3px 8px;
  border-radius: 999px;
  border: 1px solid var(--border-strong);
  background: var(--surface);
  color: var(--text-2);
  cursor: pointer;
}
.vars button:disabled {
  cursor: not-allowed;
}
.preview {
  border-radius: 12px;
  padding: 10px 12px;
  background: var(--surface);
  border: 1px dashed var(--border-strong);
}
.preview p {
  margin: 4px 0 0;
  white-space: pre-wrap;
  font-size: 13.5px;
}
.tiny {
  font-size: 12px;
}
.actions {
  display: flex;
  justify-content: flex-end;
}
@media (max-width: 860px) {
  .messages {
    grid-template-columns: 1fr;
  }
}
</style>

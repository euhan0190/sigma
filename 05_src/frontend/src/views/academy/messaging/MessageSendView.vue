<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { NAlert, NButton, NCheckbox, NDatePicker, NInput, NRadioButton, NRadioGroup, NSelect, NSwitch, useMessage } from 'naive-ui'
import { Coins, MessageSquare, Send, Smartphone } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import AlimtalkSendPanel from './AlimtalkSendPanel.vue'
import { isReal } from '@/api/client'
const REAL = isReal('messaging')
import { createMessageSend, estimateMessageSend, listTemplates, type Estimate, type RecipientScope, type SendRequest } from '@/api/messaging'
import { db } from '@/api/mock/db'
import type { MessageChannel, MessageTemplate } from '@/api/types'
import { dayjs, num } from '@/utils/format'

/** 문자·알림톡 발송 (FR-AC-070, 071, 074) */
const router = useRouter()
const message = useMessage()
const templates = ref<MessageTemplate[]>([])
onMounted(async () => (templates.value = await listTemplates()))

const form = ref({
  channel: 'ALIMTALK' as MessageChannel,
  templateId: null as string | null,
  title: '',
  content: '',
  isAd: false,
  scope: 'ALL' as RecipientScope,
  classGroupIds: [] as string[],
  reserve: false,
  at: dayjs().add(1, 'day').hour(10).minute(0).valueOf(),
})
const estimate = ref<Estimate | null>(null)
const sending = ref(false)

function applyTemplate(id: string | null) {
  const t = templates.value.find((x) => x.id === id)
  if (!t) return
  form.value.channel = t.channel
  form.value.title = t.name
  form.value.content = t.content
  form.value.isAd = t.name.includes('광고')
}

const request = computed<SendRequest>(() => ({
  channel: form.value.channel,
  title: form.value.title,
  content: form.value.content,
  isAd: form.value.isAd,
  scope: form.value.scope,
  classGroupIds: form.value.classGroupIds,
  scheduledAt: form.value.reserve ? new Date(form.value.at).toISOString() : null,
}))
watch(
  request,
  async (r) => {
    estimate.value = await estimateMessageSend(r)
  },
  { immediate: true, deep: true },
)

const bytes = computed(() => [...form.value.content].reduce((s, ch) => s + (ch.charCodeAt(0) > 127 ? 2 : 1), 0))
const preview = computed(() => {
  const text = form.value.content.replace(/#\{학생명\}/g, '김민준').replace(/#\{월\}/g, String(dayjs().month() + 1)).replace(/#\{금액\}/g, '320,000').replace(/#\{기한\}/g, dayjs().date(10).format('M월 D일')).replace(/#\{결제링크\}/g, 'https://pay.sigma.example/x7Kp')
  return form.value.isAd && !text.startsWith('(광고)') ? `(광고)${text}\n무료수신거부 080-123-4567` : text
})
const targetLabel = computed(() => (form.value.scope === 'ALL' ? '전체 재원생 보호자' : form.value.scope === 'UNPAID' ? '미납 보호자' : db.classGroups.filter((c) => form.value.classGroupIds.includes(c.id)).map((c) => c.name).join(', ')))

async function send() {
  if (!form.value.title || !form.value.content) return message.warning('제목과 내용을 입력하세요.')
  if (form.value.scope === 'CLASSES' && !form.value.classGroupIds.length) return message.warning('대상 반을 선택하세요.')
  if (estimate.value?.blockedReason === 'AD_NIGHT_TIME') return message.error('광고성 메시지는 21시~08시에 보낼 수 없습니다.')
  if (estimate.value?.blockedReason === 'INSUFFICIENT_POINTS') return message.error('메시지 포인트가 부족합니다.')
  if (estimate.value?.blockedReason === 'ALIMTALK_BLOCKED') return message.error('공용 알림톡 사용이 허용되지 않았습니다.')
  sending.value = true
  await createMessageSend(request.value, targetLabel.value)
  sending.value = false
  message.success(form.value.reserve ? '예약 발송을 등록했습니다.' : `${estimate.value?.recipients}명에게 발송했습니다.`)
  router.push('/messages/history')
}
</script>

<template>
  <div class="page">
    <PageHeader title="문자·알림톡 발송" description="보호자에게 문자 또는 카카오 알림톡을 보냅니다." />
    <AlimtalkSendPanel v-if="REAL" />
    <div v-else class="layout">
      <section class="card rise compose">
        <div class="field">
          <label>발송 방식</label>
          <NRadioGroup v-model:value="form.channel">
            <NRadioButton value="ALIMTALK">알림톡</NRadioButton>
            <NRadioButton value="SMS">문자(SMS·LMS)</NRadioButton>
            <NRadioButton value="LMS">LMS (3P)</NRadioButton>
          </NRadioGroup>
        </div>
        <div class="field">
          <label>템플릿</label>
          <NSelect v-model:value="form.templateId" :options="templates.map((t) => ({ label: `[${t.channel}] ${t.name}`, value: t.id }))" placeholder="템플릿 불러오기 (선택)" clearable @update:value="applyTemplate" />
        </div>
        <div class="field">
          <label>받는 사람</label>
          <NRadioGroup v-model:value="form.scope">
            <NRadioButton value="ALL">전체 보호자</NRadioButton>
            <NRadioButton value="CLASSES">반 선택</NRadioButton>
            <NRadioButton value="UNPAID">미납 보호자</NRadioButton>
          </NRadioGroup>
          <NSelect v-if="form.scope === 'CLASSES'" v-model:value="form.classGroupIds" multiple filterable :options="db.classGroups.map((c) => ({ label: c.name, value: c.id }))" placeholder="반 선택" />
        </div>
        <div class="field">
          <label>제목 (관리용)</label>
          <NInput v-model:value="form.title" placeholder="예: 11월 시간표 변경 안내" />
        </div>
        <div class="field">
          <div class="between">
            <label>내용</label>
            <span class="muted small">{{ bytes }} byte {{ form.channel === 'SMS' && bytes > 90 ? '· 90byte 초과 시 LMS로 바꾸세요' : '' }}</span>
          </div>
          <NInput v-model:value="form.content" type="textarea" :rows="7" placeholder="치환 변수: #{학생명} #{월} #{금액} #{기한} #{결제링크}" />
        </div>
        <div class="opts">
          <NCheckbox v-model:checked="form.isAd">광고성 메시지</NCheckbox>
          <div class="row">
            <NSwitch v-model:value="form.reserve" />
            <span>예약 발송</span>
            <NDatePicker v-if="form.reserve" v-model:value="form.at" type="datetime" size="small" />
          </div>
        </div>
        <NAlert v-if="form.isAd" type="info" :bordered="false">광고성 메시지는 수신 동의 보호자에게만 가며, (광고) 표기와 수신거부 안내가 자동으로 붙습니다. 21시~08시에는 보낼 수 없습니다.</NAlert>
      </section>

      <aside class="side">
        <div class="phone rise">
          <div class="notch" />
          <div class="screen">
            <div class="chat-head"><Smartphone :size="14" /> {{ form.channel === 'ALIMTALK' ? '카카오 알림톡' : '문자 메시지' }}</div>
            <div class="bubble" :class="{ kakao: form.channel === 'ALIMTALK' }">
              <div v-if="form.channel === 'ALIMTALK'" class="kakao-title">시그마학원</div>
              <pre>{{ preview || '내용을 입력하면 미리보기가 표시됩니다.' }}</pre>
            </div>
          </div>
        </div>
        <section class="card rise est">
          <div class="between"><span class="muted">받는 사람</span><b>{{ num(estimate?.recipients ?? 0) }}명</b></div>
          <div v-if="estimate?.excluded" class="between"><span class="muted">제외 (수신 거부 등)</span><span>{{ estimate.excluded }}명</span></div>
          <div class="between"><span class="muted"><Coins :size="13" /> 예상 차감</span><b>{{ num(estimate?.points ?? 0) }}P</b></div>
          <div class="between"><span class="muted">잔여 포인트</span><span>{{ num(estimate?.balance ?? 0) }}P</span></div>
          <NAlert v-if="estimate?.blockedReason === 'AD_NIGHT_TIME'" type="error" :bordered="false">야간(21~08시) 광고 발송 금지 시간입니다.</NAlert>
          <NAlert v-if="estimate?.blockedReason === 'INSUFFICIENT_POINTS'" type="error" :bordered="false">포인트가 부족합니다.</NAlert>
          <NAlert v-if="estimate?.blockedReason === 'ALIMTALK_BLOCKED'" type="error" :bordered="false">공용 알림톡 사용이 허용되지 않았습니다. 운영사에 문의하세요.</NAlert>
          <NButton type="primary" size="large" block :loading="sending" :disabled="!!estimate?.blockedReason" @click="send">
            <template #icon><component :is="form.reserve ? MessageSquare : Send" :size="16" /></template>
            {{ form.reserve ? '예약 등록' : '발송하기' }}
          </NButton>
        </section>
      </aside>
    </div>
  </div>
</template>

<style scoped>
.layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 340px;
  gap: 18px;
  align-items: start;
}
.compose {
  display: grid;
  gap: 16px;
}
.field {
  display: grid;
  gap: 8px;
}
.field label {
  font-size: 13px;
  font-weight: 600;
  color: var(--text-2);
}
.small {
  font-size: 12px;
}
.opts {
  display: flex;
  justify-content: space-between;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}
.side {
  display: grid;
  gap: 16px;
  position: sticky;
  top: 80px;
}
.phone {
  position: relative;
  margin: 0 auto;
  width: 290px;
  height: 460px;
  border-radius: 40px;
  padding: 12px;
  background: linear-gradient(160deg, #2b2f45, #11131f);
  box-shadow:
    0 30px 60px -30px rgba(0, 0, 0, 0.8),
    inset 0 0 0 2px rgba(255, 255, 255, 0.08);
}
.notch {
  position: absolute;
  top: 18px;
  left: 50%;
  transform: translateX(-50%);
  width: 90px;
  height: 22px;
  border-radius: 12px;
  background: #000;
  z-index: 2;
}
.screen {
  height: 100%;
  border-radius: 30px;
  background: #b2c7da;
  padding: 50px 12px 12px;
  overflow: auto;
}
.chat-head {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: #334;
  margin-bottom: 10px;
  justify-content: center;
}
.bubble {
  background: #fff;
  color: #222;
  border-radius: 14px;
  padding: 12px;
  font-size: 12.5px;
}
.bubble.kakao {
  border-top: 26px solid #fee500;
  position: relative;
}
.kakao-title {
  position: absolute;
  top: -20px;
  left: 12px;
  font-weight: 800;
  font-size: 12px;
}
pre {
  margin: 0;
  white-space: pre-wrap;
  font-family: inherit;
  line-height: 1.55;
}
.est {
  display: grid;
  gap: 10px;
  font-size: 13.5px;
}
.est span {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
@media (max-width: 1100px) {
  .layout {
    grid-template-columns: 1fr;
  }
  .side {
    position: static;
  }
}
</style>

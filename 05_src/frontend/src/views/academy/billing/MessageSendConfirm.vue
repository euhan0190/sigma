<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { NAlert, NButton, NCheckbox, NEmpty, NModal, NSpin } from 'naive-ui'
import { CreditCard, MessageSquare, MessagesSquare, Settings2 } from '@lucide/vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { previewReminders, previewSendInvoices, type BillingMessageKind, type MessagePreview } from '@/api/billing'

/**
 * 수납 알림 발송 전 확인. 받는 사람별로 실제 나갈 메시지(학원 설정 > 수납 알림의 방법·문구)를 보여 주고,
 * 확인을 누르면 부모 화면이 발송한다. 문구를 바꾸려면 설정 화면으로 이동한다.
 */
const show = defineModel<boolean>('show', { required: true })
const props = defineProps<{ kind: BillingMessageKind; ids: string[]; sending?: boolean }>()
const emit = defineEmits<{ confirm: [ids: string[]] }>()
const router = useRouter()

const preview = ref<MessagePreview | null>(null)
const loading = ref(false)
const error = ref<string | null>(null)
const showAll = ref(false)

watch(
  () => [show.value, props.ids.join(',')],
  async () => {
    if (!show.value || !props.ids.length) return
    loading.value = true
    error.value = null
    preview.value = null
    showAll.value = false
    try {
      preview.value = props.kind === 'INVOICE_SEND' ? await previewSendInvoices(props.ids) : await previewReminders(props.ids)
    } catch (e) {
      error.value = e instanceof Error ? e.message : '메시지를 만들지 못했습니다.'
    } finally {
      loading.value = false
    }
  },
  { immediate: true },
)

const TITLE = { INVOICE_SEND: '청구서·결제 안내 발송', INVOICE_REMIND: '미납 안내 발송' } as const
const sendableIds = computed(() => preview.value?.items.filter((i) => i.sendable).map((i) => i.refId) ?? [])
const skipped = computed(() => preview.value?.items.filter((i) => !i.sendable) ?? [])
const shortOfPoints = computed(() => !!preview.value && preview.value.channel !== 'PAYSSAM' && preview.value.pointBalance < required.value)
const required = computed(() => preview.value?.pointsRequired ?? preview.value?.sendable ?? 0)
const visible = computed(() => {
  const items = preview.value?.items.filter((i) => i.sendable) ?? []
  return showAll.value ? items : items.slice(0, 3)
})
const isLong = computed(() => (preview.value?.channel === 'SMS' ? new Blob([preview.value.template]).size > 90 : false))

function openSettings() {
  show.value = false
  router.push({ path: '/settings/notifications', query: { tab: 'billing-messages', kind: props.kind } })
}
</script>

<template>
  <NModal v-model:show="show" preset="card" :title="TITLE[kind]" style="max-width: 620px">
    <NSpin :show="loading">
      <NAlert v-if="error" type="error" :bordered="false">{{ error }}</NAlert>
      <template v-else-if="preview">
        <div class="channel">
          <span class="ch-icon"><component :is="preview.channel === 'PAYSSAM' ? CreditCard : preview.channel === 'ALIMTALK' ? MessagesSquare : MessageSquare" :size="18" /></span>
          <div class="grow">
            <strong>{{ preview.channel === 'PAYSSAM' ? '결제선생 모바일 청구서 (카카오 알림톡)' : preview.channel === 'ALIMTALK' ? '카카오 알림톡' : isLong ? '문자 (장문 LMS)' : '문자 (SMS)' }}</strong>
            <div class="muted small">
              <template v-if="preview.channel === 'PAYSSAM'">결제선생이 보호자에게 보내고 쌤포인트가 차감됩니다 · 결제하면 수납이 자동 기록됩니다</template>
              <template v-else-if="preview.channel === 'ALIMTALK'">템플릿 {{ preview.templateCode ?? '미설정' }} · 실패하면 문자로 대체 발송</template>
              <template v-else>학원 설정 > 수납 알림의 기본 문구로 보냅니다</template>
            </div>
          </div>
          <NButton size="small" secondary @click="openSettings"><template #icon><Settings2 :size="15" /></template>메시지 내용 설정</NButton>
        </div>

        <div v-if="preview.channel === 'PAYSSAM'" class="sum">
          <div><span class="muted">발송</span><b>{{ preview.sendable }}건</b></div>
          <div><span class="muted">제외</span><b :class="{ warn: skipped.length }">{{ skipped.length }}건</b></div>
        </div>
        <div v-else class="sum">
          <div><span class="muted">발송</span><b>{{ preview.sendable }}건</b></div>
          <div><span class="muted">제외</span><b :class="{ warn: skipped.length }">{{ skipped.length }}건</b></div>
          <div><span class="muted">차감 포인트</span><b>{{ required.toLocaleString('ko-KR') }}P</b></div>
          <div><span class="muted">잔액</span><b :class="{ bad: shortOfPoints }">{{ preview.pointBalance.toLocaleString('ko-KR') }}P</b></div>
        </div>
        <NAlert v-if="shortOfPoints" type="error" :bordered="false" class="mb">포인트가 부족해 일부가 발송되지 않을 수 있습니다. 운영사에 충전을 요청하세요.</NAlert>

        <h4 class="sub">보낼 메시지 <span class="muted small">(받는 사람마다 내용이 채워집니다)</span></h4>
        <NEmpty v-if="!visible.length" description="보낼 수 있는 대상이 없습니다" />
        <div v-for="i in visible" :key="i.refId" class="msg">
          <div class="to">
            <strong>{{ i.studentName }}</strong>
            <span class="muted small">{{ i.guardianName }} · {{ i.phone }}</span>
          </div>
          <div class="bubble">{{ i.content }}</div>
        </div>
        <NCheckbox v-if="preview.sendable > 3" v-model:checked="showAll" class="all">{{ preview.sendable }}건 모두 보기</NCheckbox>

        <template v-if="skipped.length">
          <h4 class="sub">발송 제외</h4>
          <div v-for="i in skipped" :key="i.refId" class="skip">
            <strong>{{ i.studentName }}</strong>
            <StatusBadge tone="warning" :label="i.reason ?? '제외'" />
          </div>
        </template>
      </template>
    </NSpin>
    <template #footer>
      <div class="row" style="justify-content: flex-end">
        <NButton @click="show = false">취소</NButton>
        <NButton type="primary" :disabled="!sendableIds.length || loading" :loading="sending" @click="emit('confirm', sendableIds)">{{ sendableIds.length }}건 발송</NButton>
      </div>
    </template>
  </NModal>
</template>

<style scoped>
.channel {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 12px 14px;
  border: 1px solid var(--border);
  border-radius: 14px;
}
.ch-icon {
  width: 36px;
  height: 36px;
  border-radius: 11px;
  display: grid;
  place-items: center;
  color: var(--brand);
  background: color-mix(in srgb, var(--brand) 14%, transparent);
}
.grow {
  flex: 1;
  min-width: 0;
}
.small {
  font-size: 12px;
}
.sum {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 8px;
  margin: 12px 0;
}
.sum div {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 8px 12px;
  border-radius: 12px;
  background: var(--surface-2);
  font-size: 12px;
}
.sum b {
  font-size: 16px;
}
.warn {
  color: var(--warning);
}
.bad {
  color: var(--critical-text);
}
.mb {
  margin-bottom: 10px;
}
.sub {
  margin: 14px 0 8px;
  font-size: 13px;
}
.msg {
  margin-bottom: 10px;
}
.to {
  display: flex;
  gap: 8px;
  align-items: baseline;
  margin-bottom: 4px;
}
.bubble {
  white-space: pre-wrap;
  font-size: 13px;
  line-height: 1.55;
  padding: 10px 12px;
  border-radius: 4px 14px 14px 14px;
  background: color-mix(in srgb, #fee500 22%, var(--surface-2));
}
.all {
  margin-top: 2px;
}
.skip {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 6px 0;
  border-bottom: 1px dashed var(--border);
}
</style>

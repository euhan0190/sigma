<script setup lang="ts">
import { h, onBeforeUnmount, onMounted, ref } from 'vue'
import { NButton, NDataTable, NDrawer, NDrawerContent, NProgress, NSpin, NTag, useDialog, useMessage, type DataTableColumns } from 'naive-ui'
import StatusBadge from '@/components/StatusBadge.vue'
import { cancel, history, points, recipients, resend, sendDetail, type HistoryRow, type RecipientRow, type SendDetail } from '@/api/messagingReal'
import { date } from '@/utils/format'

/** 발송 이력 — 실제 API (FR-AC-072). 제목을 누르면 보낸 문구와 수신자별 실제 발송 내용을 본다. 처리 중인 발송이 있으면 5초마다 새로 고친다 */
const message = useMessage()
const dialog = useDialog()
const rows = ref<HistoryRow[]>([])
const balance = ref(0)
const prices = ref<Record<string, number> | null>(null)
let timer = 0

async function load() {
  const [list, p] = await Promise.all([history(), points()])
  rows.value = list
  balance.value = p.balance
  prices.value = p.prices ?? null
  clearTimeout(timer)
  if (rows.value.some((r) => r.status === 'QUEUED' || r.status === 'SENDING')) timer = window.setTimeout(load, 5000)
}
onMounted(load)
onBeforeUnmount(() => clearTimeout(timer))
defineExpose({ balance })

const STATUS: Record<HistoryRow['status'], { tone: 'good' | 'info' | 'neutral' | 'warning' | 'critical'; label: string }> = {
  QUEUED: { tone: 'info', label: '대기' },
  SENDING: { tone: 'info', label: '발송 중' },
  DONE: { tone: 'good', label: '완료' },
  PARTIAL: { tone: 'warning', label: '일부 실패' },
  FAILED: { tone: 'critical', label: '실패' },
  CANCELED: { tone: 'neutral', label: '취소' },
}

async function doCancel(r: HistoryRow) {
  try {
    await cancel(r.id)
    message.success('예약을 취소하고 포인트를 돌려받았습니다.')
    load()
  } catch (e) {
    message.error((e as Error).message)
  }
}

/** 실패한 수신자에게만 다시 보낸다 */
const resending = ref<string | null>(null)
function doResend(r: HistoryRow) {
  dialog.warning({
    title: '실패 재발송',
    content: `'${r.title}'에서 실패한 ${r.fail}명에게 같은 내용을 다시 보냅니다. 문자는 지금 설정된 발송 방식(학원 휴대폰·문자 대행사)으로 나가며, 대행사면 포인트가 차감됩니다. 한 발송은 한 번만 재발송할 수 있습니다.`,
    positiveText: '다시 보내기',
    negativeText: '취소',
    onPositiveClick: async () => {
      resending.value = r.id
      try {
        const res = await resend(r.id)
        message.success(`실패한 ${res.totalCount}명에게 다시 보냅니다.`)
        detail.value = null
        load()
      } catch (e) {
        message.error((e as Error).message)
      } finally {
        resending.value = null
      }
    },
  })
}

const detail = ref<HistoryRow | null>(null)
const info = ref<SendDetail | null>(null)
const detailRows = ref<RecipientRow[]>([])
const detailLoading = ref(false)
async function open(r: HistoryRow) {
  detail.value = r
  info.value = null
  detailRows.value = []
  detailLoading.value = true
  try {
    ;[info.value, detailRows.value] = await Promise.all([sendDetail(r.id), recipients(r.id)])
  } catch (e) {
    message.error(e instanceof Error ? e.message : '발송 내용을 불러오지 못했습니다.')
  } finally {
    detailLoading.value = false
  }
}

const CHANNEL: Record<HistoryRow['channel'], string> = { ALIMTALK: '알림톡', SMS: 'SMS', LMS: 'LMS' }
const RESULT: Record<RecipientRow['status'], string> = { SENT: '접수', DELIVERED: '도달', FAILED: '실패', PENDING: '대기' }
const EVENT: Record<string, string> = { CHECK_IN: '등원 알림', CHECK_OUT: '하원 알림' }

const recipientColumns: DataTableColumns<RecipientRow> = [
  // 펼치면 그 학생에게 실제로 나간 문구 (학생명 등 변수를 채운 내용)
  { type: 'expand', expandable: (r) => !!r.content, renderExpand: (r) => h('pre', { class: 'bubble small-bubble' }, r.content ?? '') },
  { title: '학생', key: 'name', render: (r) => r.name ?? '-' },
  { title: '번호', key: 'phone' },
  {
    title: '결과',
    key: 'status',
    render: (r) => h('span', null, [RESULT[r.status] ?? r.status, r.fallbackSms ? h(NTag, { size: 'tiny', bordered: false, type: 'warning', style: 'margin-left:4px' }, () => '문자 대체') : null]),
  },
  { title: '발송', key: 'sentAt', render: (r) => h('span', { class: 'num' }, r.sentAt ? date(r.sentAt, 'MM.DD HH:mm') : '') },
  { title: '코드', key: 'resultCode', render: (r) => r.resultCode ?? '' },
]

const columns: DataTableColumns<HistoryRow> = [
  { title: '요청일시', key: 'createdAt', width: 120, render: (r) => h('span', { class: 'num' }, date(r.createdAt, 'MM.DD HH:mm')) },
  // 발송일시: 마지막 수신자 결과까지 받아 발송이 끝난 시각 (예약·처리 중·취소면 시각 대신 상태)
  {
    title: '발송일시',
    key: 'completedAt',
    width: 120,
    render: (r) =>
      r.completedAt && r.status !== 'CANCELED'
        ? h('span', { class: 'num' }, date(r.completedAt, 'MM.DD HH:mm'))
        : h('span', { class: 'muted small' }, r.status === 'QUEUED' ? (r.scheduledAt ? '예약' : '대기') : r.status === 'SENDING' ? '발송 중' : '-'),
  },
  {
    title: '제목 · 내용',
    key: 'title',
    minWidth: 260,
    render: (r) =>
      h('div', { class: 'title-cell', onClick: () => open(r) }, [
        h('a', { class: 'link' }, r.title),
        h('div', { class: 'muted small' }, r.targetLabel),
        r.preview ? h('div', { class: 'preview small' }, r.preview) : null,
      ]),
  },
  { title: '방식', key: 'channel', width: 74, render: (r) => CHANNEL[r.channel] ?? r.channel },
  {
    title: '결과',
    key: 'success',
    width: 230,
    render: (r) =>
      r.status === 'QUEUED'
        ? h('span', { class: 'muted small' }, r.scheduledAt ? `${date(r.scheduledAt, 'M/D HH:mm')} 예약 · ${r.total}명` : `처리 대기 · ${r.total}명`)
        : h('div', { class: 'res' }, [
            h(NProgress, { type: 'line', percentage: r.total ? Math.round((r.success / r.total) * 100) : 0, height: 6, showIndicator: false, color: '#0ca30c' }),
            h('span', { class: 'small' }, `접수 ${r.success} · 실패 ${r.fail}`),
            r.errorMessage ? h('span', { class: 'err small' }, r.errorMessage) : null,
            r.resentId ? h('span', { class: 'muted small' }, '재발송함') : null,
          ]),
  },
  { title: '포인트', key: 'points', width: 80, align: 'right', render: (r) => `${r.points}P` },
  { title: '상태', key: 'status', width: 100, render: (r) => h(StatusBadge, { tone: STATUS[r.status].tone, label: STATUS[r.status].label }) },
  { title: '요청자', key: 'requester', width: 90 },
  {
    title: '',
    key: 'a',
    width: 96,
    render: (r) =>
      r.status === 'QUEUED'
        ? h(NButton, { size: 'tiny', secondary: true, onClick: () => doCancel(r) }, () => '취소')
        : r.resendable
          ? h(NButton, { size: 'tiny', type: 'warning', secondary: true, loading: resending.value === r.id, onClick: () => doResend(r) }, () => '실패 재발송')
          : null,
  },
]
</script>

<template>
  <section class="card rise">
    <div class="between head">
      <span class="muted">잔여 포인트 <b>{{ balance.toLocaleString('ko-KR') }}P</b><template v-if="prices"> (1건: 알림톡 {{ prices.ALIMTALK }}P · SMS {{ prices.SMS }}P · LMS {{ prices.LMS }}P)</template> · 접수는 대행사가 받은 건수이며, 실제 도달 여부는 대행사 콘솔에서 확인할 수 있습니다.</span>
      <NButton size="small" secondary @click="load">새로고침</NButton>
    </div>
    <NDataTable :columns="columns" :data="rows" :pagination="{ pageSize: 12 }" :scroll-x="1130" />
    <NDrawer :show="!!detail" :width="560" @update:show="(v: boolean) => !v && (detail = null)">
      <NDrawerContent v-if="detail" :title="detail.title" closable>
        <NSpin :show="detailLoading">
          <template v-if="info">
            <dl class="meta">
              <dt>방식</dt>
              <dd>
                {{ CHANNEL[info.channel] ?? info.channel }}<template v-if="info.channel !== 'ALIMTALK'"> · {{ info.route === 'DEVICE' ? '학원 휴대폰' : '문자 대행사' }}</template>
                <NTag v-if="info.ad" size="tiny" :bordered="false" type="warning">광고</NTag>
              </dd>
              <dt>구분</dt>
              <dd>{{ info.triggerType === 'AUTO' ? `자동 발송${info.eventCode ? ` · ${EVENT[info.eventCode] ?? info.eventCode}` : ''}` : '직접 발송' }}</dd>
              <dt>대상</dt>
              <dd>{{ info.targetLabel || '-' }} · {{ detail.total }}명</dd>
              <dt>요청</dt>
              <dd class="num">{{ date(info.createdAt, 'YYYY.MM.DD HH:mm') }}<template v-if="info.requester"> · {{ info.requester }}</template></dd>
              <template v-if="info.scheduledAt">
                <dt>예약</dt>
                <dd class="num">{{ date(info.scheduledAt, 'YYYY.MM.DD HH:mm') }}</dd>
              </template>
              <template v-if="info.completedAt">
                <dt>완료</dt>
                <dd class="num">{{ date(info.completedAt, 'YYYY.MM.DD HH:mm') }}</dd>
              </template>
              <template v-if="info.alimtalkTemplateCode">
                <dt>템플릿</dt>
                <dd>{{ info.alimtalkTemplateCode }}</dd>
              </template>
            </dl>
            <h4>보낸 내용</h4>
            <pre class="bubble">{{ info.content }}</pre>
            <p v-if="/#\{[^}]+\}/.test(info.content)" class="muted small">#{학생명} 같은 변수는 수신자마다 채워져 나갑니다. 아래 수신자 행을 펼치면 실제로 나간 내용을 볼 수 있습니다.</p>
          </template>
          <div class="between">
            <h4>수신자 ({{ detailRows.length }})</h4>
            <NButton v-if="detail.resendable" size="small" type="warning" secondary :loading="resending === detail.id" @click="doResend(detail)">실패 {{ detail.fail }}명 재발송</NButton>
          </div>
          <NDataTable size="small" :bordered="false" :data="detailRows" :columns="recipientColumns" :row-key="(r: RecipientRow) => r.phone + (r.name ?? '') + (r.sentAt ?? '')" />
        </NSpin>
      </NDrawerContent>
    </NDrawer>
  </section>
</template>

<style scoped>
.head {
  margin-bottom: 12px;
  font-size: 13px;
}
:deep(.link) {
  cursor: pointer;
  font-weight: 600;
}
:deep(.small) {
  font-size: 12px;
}
:deep(.res) {
  display: grid;
  gap: 4px;
}
:deep(.err) {
  color: var(--critical-text);
}
:deep(.title-cell) {
  cursor: pointer;
  min-width: 0;
}
:deep(.preview) {
  margin-top: 3px;
  color: var(--text-2);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 420px;
}
.meta {
  display: grid;
  grid-template-columns: 64px 1fr;
  gap: 6px 10px;
  margin: 0 0 16px;
  font-size: 13px;
}
.meta dt {
  color: var(--text-2);
}
.meta dd {
  margin: 0;
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}
h4 {
  margin: 16px 0 8px;
  font-size: 14px;
}
:deep(.bubble) {
  margin: 0;
  padding: 12px 14px;
  border-radius: 12px;
  background: var(--surface-2);
  border: 1px solid var(--border);
  white-space: pre-wrap;
  word-break: break-word;
  font-family: inherit;
  font-size: 13.5px;
  line-height: 1.6;
}
:deep(.small-bubble) {
  font-size: 12.5px;
  padding: 10px 12px;
}
</style>

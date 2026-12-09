<script setup lang="ts">
import { h, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { NButton, NDataTable, NProgress, useMessage, type DataTableColumns } from 'naive-ui'
import { Send } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import AlimtalkHistoryPanel from './AlimtalkHistoryPanel.vue'
import { isReal } from '@/api/client'
const REAL = isReal('messaging')
import StatusBadge from '@/components/StatusBadge.vue'
import { cancelMessageSend, getPoints, listMessageSends } from '@/api/messaging'
import { date, num } from '@/utils/format'

/** 발송 이력 (FR-AC-072) */
const router = useRouter()
const message = useMessage()
type Row = Awaited<ReturnType<typeof listMessageSends>>[number]
const rows = ref<Row[]>([])
const points = ref(0)
async function load() {
  rows.value = await listMessageSends()
  points.value = await getPoints()
}
onMounted(() => !REAL && load())

async function cancel(r: Row) {
  await cancelMessageSend(r.id)
  message.success('예약 발송을 취소하고 포인트를 돌려받았습니다.')
  load()
}

const CHANNEL = { ALIMTALK: '알림톡', SMS: 'SMS', LMS: 'LMS' }
const columns: DataTableColumns<Row> = [
  { title: '요청일시', key: 'createdAt', width: 120, render: (r) => h('span', { class: 'num' }, date(r.createdAt, 'MM.DD HH:mm')) },
  { title: '제목', key: 'title', render: (r) => h('div', null, [h('div', { style: 'font-weight:600' }, [r.isAd ? h('span', { class: 'ad' }, '광고') : null, r.title]), h('div', { class: 'muted small' }, r.targetLabel)]) },
  { title: '방식', key: 'channel', width: 80, render: (r) => CHANNEL[r.channel] },
  {
    title: '결과',
    key: 'success',
    width: 200,
    render: (r) =>
      r.status === 'QUEUED'
        ? h('span', { class: 'muted small' }, `${date(r.scheduledAt!, 'M/D HH:mm')} 예약 · ${r.total}명`)
        : h('div', { class: 'res' }, [h(NProgress, { type: 'line', percentage: r.total ? Math.round((r.success / r.total) * 100) : 0, height: 6, showIndicator: false, color: '#0ca30c' }), h('span', { class: 'small' }, `성공 ${r.success} · 실패 ${r.fail}`)]),
  },
  { title: '포인트', key: 'points', width: 80, align: 'right', render: (r) => `${num(r.points)}P` },
  {
    title: '상태',
    key: 'status',
    width: 100,
    render: (r) => h(StatusBadge, { tone: r.status === 'DONE' ? 'good' : r.status === 'QUEUED' ? 'info' : 'neutral', label: r.status === 'DONE' ? '완료' : r.status === 'QUEUED' ? '예약' : '취소' }),
  },
  { title: '요청자', key: 'requester', width: 80 },
  { title: '', key: 'a', width: 70, render: (r) => (r.status === 'QUEUED' ? h(NButton, { size: 'tiny', secondary: true, onClick: () => cancel(r) }, () => '취소') : null) },
]
</script>

<template>
  <div class="page">
    <PageHeader title="발송 이력" :description="REAL ? '알림톡 발송 요청과 대행사 접수 결과' : `잔여 포인트 ${num(points)}P`">
      <NButton type="primary" @click="router.push('/messages/send')"><template #icon><Send :size="16" /></template>새 메시지</NButton>
    </PageHeader>
    <AlimtalkHistoryPanel v-if="REAL" />
    <section v-else class="card rise">
      <NDataTable :columns="columns" :data="rows" :pagination="{ pageSize: 12 }" :scroll-x="920" />
    </section>
  </div>
</template>

<style scoped>
:deep(.small) {
  font-size: 12px;
}
:deep(.res) {
  display: grid;
  gap: 4px;
}
:deep(.ad) {
  font-size: 10.5px;
  padding: 1px 6px;
  border-radius: 6px;
  background: color-mix(in srgb, var(--warning) 20%, transparent);
  margin-right: 6px;
}
</style>

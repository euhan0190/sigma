<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { NTabPane, NTabs } from 'naive-ui'
import PageHeader from '@/components/PageHeader.vue'
import InvoiceListView from './InvoiceListView.vue'
import MonthlyBatchView from './MonthlyBatchView.vue'
import StudentBillingView from './StudentBillingView.vue'

/**
 * 회계 관리 > 교육비 청구. 청구서 · 월 일괄 청구 · 개별 청구를 한 메뉴의 탭으로 묶었다.
 * 탭마다 주소(/billing/invoices, /billing/batch, /billing/individual)를 그대로 써서 예전 링크·바로가기도 맞는 탭으로 열린다.
 */
const route = useRoute()
const router = useRouter()

const TABS = {
  invoices: { path: '/billing/invoices', title: '청구서', desc: '월별 청구서와 납부 상태를 확인하고, 보낼 메시지를 확인한 뒤 결제 안내를 보냅니다.' },
  batch: { path: '/billing/batch', title: '월 일괄 청구', desc: '재원생 전체의 교육비 청구서를 한 번에 만듭니다.' },
  individual: { path: '/billing/individual', title: '개별 청구', desc: '청구월의 재원생 목록에서 학생을 골라 교육비 청구서를 발행합니다.' },
} as const
type Tab = keyof typeof TABS

const tab = computed<Tab>({
  get: () => (Object.keys(TABS) as Tab[]).find((k) => TABS[k].path === route.path) ?? 'invoices',
  set: (v) => router.replace(TABS[v].path),
})
</script>

<template>
  <div class="page">
    <PageHeader title="교육비 청구" :description="TABS[tab].desc" />
    <NTabs v-model:value="tab" type="line" class="tabs">
      <NTabPane name="invoices" tab="청구서"><InvoiceListView embedded /></NTabPane>
      <NTabPane name="batch" tab="월 일괄 청구"><MonthlyBatchView embedded /></NTabPane>
      <NTabPane name="individual" tab="개별 청구"><StudentBillingView embedded /></NTabPane>
    </NTabs>
  </div>
</template>

<style scoped>
.tabs :deep(.n-tabs-nav) {
  margin-bottom: 14px;
}
</style>

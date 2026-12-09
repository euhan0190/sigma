<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { NButton, NDataTable, NProgress, NRadioButton, NRadioGroup, useDialog, useMessage } from 'naive-ui'
import { Check, Crown, Minus, Rocket } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import SubscriptionBillingCard from './SubscriptionBillingCard.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { changePlan, getSubscription } from '@/api/admin'
import type { Plan } from '@/api/types'
import { date, num, won } from '@/utils/format'

/** 구독·결제 (FR-AC-103~104) */
const message = useMessage()
const dialog = useDialog()
const sub = ref<Awaited<ReturnType<typeof getSubscription>> | null>(null)
const cycle = ref<'MONTHLY' | 'YEARLY'>('MONTHLY')
async function load() {
  sub.value = await getSubscription()
}
onMounted(load)

const limitText = (v: number | null) => (v === null ? '무제한' : num(v))
const STATUS_BADGE: Record<string, { tone: 'good' | 'info' | 'warning' | 'critical' | 'neutral'; label: string }> = {
  ACTIVE: { tone: 'good', label: '이용 중' },
  TRIAL: { tone: 'info', label: '체험 중' },
  PAST_DUE: { tone: 'warning', label: '결제 확인 필요' },
  SUSPENDED: { tone: 'critical', label: '정지' },
  CANCELED: { tone: 'neutral', label: '해지' },
}
const trial = computed(() => sub.value?.status === 'TRIAL')
function choose(p: Plan) {
  const current = sub.value!.plan
  const up = p.monthlyPrice > current.monthlyPrice
  dialog.info({
    title: `${p.name}로 ${up ? '업그레이드' : '변경'}`,
    content: trial.value
      ? '체험 기간에는 바로 바뀌고 결제는 하지 않습니다. 새 요금제 한도(재원생 수)를 넘으면 바꿀 수 없습니다.'
      : up
        ? '즉시 적용되며, 남은 기간만큼 일할 계산한 금액을 바로 결제합니다.'
        : '다음 결제일부터 적용됩니다. 새 요금제 한도를 넘으면 변경할 수 없습니다.',
    positiveText: '변경',
    negativeText: '취소',
    onPositiveClick: async () => {
      try {
        await changePlan(p.code)
        message.success(`${p.name} 요금제로 변경했습니다.`)
        load()
      } catch (e) {
        message.error((e as Error).message)
      }
    },
  })
}
</script>

<template>
  <div v-if="sub" class="page">
    <PageHeader title="구독·결제" description="요금제와 사용량, 결제 정보를 관리합니다." />
    <div class="grid grid-3 top">
      <section class="card rise current">
        <div class="glow" />
        <div class="row"><Crown :size="18" /> <span>현재 요금제</span> <StatusBadge :tone="(STATUS_BADGE[sub.status] ?? STATUS_BADGE.ACTIVE)!.tone" :label="(STATUS_BADGE[sub.status] ?? STATUS_BADGE.ACTIVE)!.label" /></div>
        <h2>{{ sub.plan.name }}</h2>
        <div class="price">{{ won(sub.price) }}<small>/월 (VAT 별도)</small></div>
        <div class="muted small">{{ trial ? '체험 종료일' : '다음 결제일' }} {{ date(sub.currentPeriodEnd) }}</div>
        <SubscriptionBillingCard @changed="load" />
      </section>
      <section class="card rise span-2 usage">
        <h3 class="card-title">사용량</h3>
        <div class="u">
          <div class="between"><span>재원생</span><b>{{ sub.usage.students }} / {{ limitText(sub.usage.studentLimit) }}명</b></div>
          <NProgress type="line" :percentage="sub.usage.studentLimit ? Math.round((sub.usage.students / sub.usage.studentLimit) * 100) : 10" :height="10" border-radius="10px" :status="sub.usage.studentLimit && sub.usage.students / sub.usage.studentLimit > 0.9 ? 'warning' : 'default'" />
        </div>
        <div class="u">
          <div class="between"><span>직원 계정</span><b>{{ sub.usage.staff }} / {{ limitText(sub.usage.staffLimit) }}명</b></div>
          <NProgress type="line" :percentage="sub.usage.staffLimit ? Math.round((sub.usage.staff / sub.usage.staffLimit) * 100) : 10" :height="10" border-radius="10px" />
        </div>
        <div class="u">
          <div class="between"><span>메시지 포인트</span><b>{{ num(sub.usage.points) }}P</b></div>
          <NButton size="small" secondary @click="message.info('메시지 포인트는 운영사에서 충전합니다. 고객센터로 요청하세요.')">포인트 충전</NButton>
        </div>
      </section>
    </div>

    <div class="between plans-head">
      <h3 class="card-title">요금제 비교</h3>
      <NRadioGroup v-model:value="cycle" size="small">
        <NRadioButton value="MONTHLY">월간</NRadioButton>
        <NRadioButton value="YEARLY">연간 (2개월 할인)</NRadioButton>
      </NRadioGroup>
    </div>
    <div class="grid grid-3">
      <article v-for="p in sub.plans" :key="p.code" class="card rise plan" :class="{ active: p.code === sub.plan.code, premium: p.code === 'PREMIUM' }">
        <div v-if="p.code === 'PREMIUM'" class="ribbon"><Rocket :size="12" /> 추천</div>
        <h3>{{ p.name }}</h3>
        <div class="price">
          {{ won(cycle === 'MONTHLY' ? p.monthlyPrice : Math.round(p.yearlyPrice / 12)) }}<small>/월</small>
        </div>
        <div v-if="cycle === 'YEARLY'" class="muted small">연 {{ won(p.yearlyPrice) }} 결제</div>
        <ul>
          <li v-for="f in p.features" :key="f.code" :class="{ no: !f.enabled }">
            <component :is="f.enabled ? Check : Minus" :size="15" />
            {{ f.label }}<template v-if="f.enabled && f.code.endsWith('LIMIT')">&nbsp;{{ f.limit === null ? '무제한' : `${num(f.limit)}${f.code === 'STUDENT_LIMIT' ? '명' : '개'}` }}</template>
          </li>
        </ul>
        <NButton v-if="p.code === sub.plan.code" block disabled>현재 요금제</NButton>
        <NButton v-else block :type="p.monthlyPrice > sub.plan.monthlyPrice ? 'primary' : 'default'" @click="choose(p)">
          {{ p.monthlyPrice > sub.plan.monthlyPrice ? '업그레이드' : '변경' }}
        </NButton>
      </article>
    </div>

    <section class="card rise history">
      <h3 class="card-title">결제 내역</h3>
      <NDataTable
        size="small"
        :bordered="false"
        :data="sub.history"
        :locale="{ emptyText: trial ? '체험 기간이라 결제 내역이 없습니다' : '결제 내역이 없습니다' }"
        :columns="[
          { title: '기간', key: 'period' },
          { title: '결제일', key: 'paidAt' },
          { title: '금액 (VAT 포함)', key: 'amount', render: (r: any) => won(r.amount) },
          { title: '상태', key: 'status', render: (r: any) => ({ PAID: '결제 완료', PENDING: '결제 대기', FAILED: '결제 실패', REFUNDED: '환불' })[r.status as string] ?? r.status },
          { title: '증빙', key: 'r', render: () => '세금계산서' },
        ]"
      />
    </section>
  </div>
</template>

<style scoped>
.top {
  margin-bottom: 26px;
}
.current {
  overflow: hidden;
  background: linear-gradient(135deg, rgba(124, 116, 255, 0.24), rgba(34, 211, 238, 0.1)), var(--surface-glass);
}
.glow {
  position: absolute;
  width: 200px;
  height: 200px;
  border-radius: 50%;
  background: #8b7cff;
  filter: blur(70px);
  opacity: 0.35;
  top: -80px;
  right: -60px;
}
h2 {
  font-size: 30px;
  margin: 12px 0 4px;
}
.price {
  font-size: 24px;
  font-weight: 800;
}
.price small {
  font-size: 13px;
  color: var(--text-3);
  font-weight: 500;
}
.small {
  font-size: 12.5px;
}
.card-line {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px solid var(--border);
  font-size: 13px;
}
.usage {
  display: grid;
  gap: 16px;
}
.u {
  display: grid;
  gap: 6px;
  font-size: 13px;
}
.plans-head {
  margin-bottom: 14px;
}
.plan {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.plan.active {
  border-color: var(--brand);
  box-shadow: var(--glow);
}
.plan.premium {
  background: linear-gradient(160deg, rgba(244, 114, 182, 0.12), rgba(124, 116, 255, 0.12)), var(--surface-glass);
}
.plan h3 {
  margin: 0;
  font-size: 18px;
}
.ribbon {
  position: absolute;
  top: 16px;
  right: 16px;
  display: inline-flex;
  gap: 4px;
  align-items: center;
  font-size: 11.5px;
  font-weight: 700;
  padding: 3px 10px;
  border-radius: 999px;
  color: #fff;
  background: linear-gradient(90deg, #f472b6, #8b7cff);
}
ul {
  list-style: none;
  padding: 0;
  margin: 8px 0 14px;
  display: grid;
  gap: 8px;
  flex: 1;
}
li {
  display: flex;
  gap: 8px;
  align-items: center;
  font-size: 13.5px;
}
li svg {
  color: var(--good-text);
}
li.no {
  color: var(--text-3);
}
li.no svg {
  color: var(--text-3);
}
.history {
  margin-top: 18px;
}
</style>

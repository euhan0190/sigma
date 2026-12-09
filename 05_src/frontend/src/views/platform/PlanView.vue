<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { NInputNumber, NSwitch, useMessage } from 'naive-ui'
import { Crown } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import { listPlans, updatePlan } from '@/api/platform'
import type { Plan } from '@/api/types'
import { num, won } from '@/utils/format'

/** 요금제 관리 (FR-PA-010) — 변경 가격은 신규 가입·다음 갱신부터 적용 */
const message = useMessage()
const plans = ref<Plan[]>([])
onMounted(async () => (plans.value = await listPlans()))
async function price(p: Plan, v: number | null) {
  if (v === null) return
  p.monthlyPrice = v
  await updatePlan(p.code, { monthlyPrice: v })
  message.success(`${p.name} 월 요금을 ${won(v)}으로 바꿨습니다. 기존 구독자 가격은 유지됩니다.`)
}
</script>

<template>
  <div class="page">
    <PageHeader title="요금제" description="요금제별 가격과 기능·한도를 관리합니다." />
    <div class="grid grid-3">
      <section v-for="p in plans" :key="p.code" class="card rise">
        <div class="row"><Crown :size="18" /><h3>{{ p.name }}</h3><span class="muted small">구독 {{ p.subscribers }}곳</span></div>
        <div class="field">
          <label>월 요금</label>
          <NInputNumber :value="p.monthlyPrice" :step="1000" :min="0" @update:value="(v: number | null) => price(p, v)"><template #suffix>원</template></NInputNumber>
        </div>
        <div class="muted small">연 요금 {{ won(p.yearlyPrice) }}</div>
        <div v-for="f in p.features" :key="f.code" class="feat">
          <span>{{ f.label }}</span>
          <span class="muted small">{{ f.enabled ? (f.limit === null ? '무제한' : num(f.limit)) : '' }}</span>
          <NSwitch :value="f.enabled" size="small" disabled />
        </div>
      </section>
    </div>
  </div>
</template>

<style scoped>
h3 {
  margin: 0;
  font-size: 18px;
}
.small {
  font-size: 12px;
}
.field {
  display: grid;
  gap: 6px;
  margin: 14px 0 6px;
}
.field label {
  font-size: 12.5px;
  color: var(--text-2);
}
.feat {
  display: grid;
  grid-template-columns: 1fr auto auto;
  gap: 10px;
  align-items: center;
  padding: 9px 0;
  border-bottom: 1px solid var(--border);
  font-size: 13px;
}
.feat:last-child {
  border-bottom: none;
}
</style>

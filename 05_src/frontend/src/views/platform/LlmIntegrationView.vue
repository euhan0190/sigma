<script setup lang="ts">
import { computed, h, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { NAlert, NButton, NDataTable, NSpin, useMessage, type DataTableColumns } from 'naive-ui'
import { Coins, ShieldCheck } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import LlmProviderCard from '@/components/LlmProviderCard.vue'
import { getLlmSettings, saveLlmProvider, setActiveLlmProvider, testLlmProvider, type LlmProvider, type LlmSettings } from '@/api/llmAdmin'
import { date, num } from '@/utils/format'

/** 운영 콘솔 > 운영사 공용 AI 키: 학원 키가 없는 학원이 쓰는 공급자·키, 사용량·최근 호출 */
const router = useRouter()
const message = useMessage()
const data = ref<LlmSettings | null>(null)
const formKey = ref(0)
const busy = ref<string | null>(null)

function apply(d: LlmSettings) {
  data.value = d
  formKey.value++
}
onMounted(async () => apply(await getLlmSettings()))

async function save(provider: LlmProvider, input: { enabled: boolean; model: string; baseUrl: string | null; apiKey: string | null }) {
  busy.value = `save-${provider}`
  try {
    apply(await saveLlmProvider(provider, input))
    message.success('저장했습니다.')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    busy.value = null
  }
}
async function test(provider: LlmProvider) {
  busy.value = `test-${provider}`
  try {
    const r = await testLlmProvider(provider)
    r.ok ? message.success(r.message) : message.error(r.message)
    apply(await getLlmSettings())
  } catch (e) {
    message.error(e instanceof Error ? e.message : '테스트하지 못했습니다.')
  } finally {
    busy.value = null
  }
}
async function activate(provider: LlmProvider | null) {
  busy.value = 'active'
  try {
    apply(await setActiveLlmProvider(provider))
    message.success(provider ? `공용 AI 키로 ${data.value!.providers.find((p) => p.provider === provider)!.label}를 씁니다.` : '공용 AI 키를 껐습니다. 학원 키를 등록한 학원만 AI를 쓸 수 있습니다.')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '바꾸지 못했습니다.')
  } finally {
    busy.value = null
  }
}

const k = (n: number) => `${num(Math.round(n / 1000))}K`
const PURPOSE: Record<string, string> = { WORKSHEET_GENERATE: '교과과정 문항 생성', WORKSHEET_FILE: '파일 분석 문항 생성', TEST: '연결 테스트' }
type Recent = LlmSettings['recent'][number]
const recentColumns: DataTableColumns<Recent> = [
  { title: '시각', key: 'at', width: 110, render: (r) => date(r.at, 'M/D HH:mm') },
  { title: '학원', key: 'tenantName', minWidth: 140, render: (r) => r.tenantName ?? '(운영 콘솔)' },
  { title: '키', key: 'keySource', width: 90, render: (r) => (r.keySource === 'TENANT' ? '학원 키' : '공용 키') },
  { title: '용도', key: 'purpose', width: 140, render: (r) => PURPOSE[r.purpose] ?? r.purpose },
  { title: '모델', key: 'model', width: 160 },
  { title: '토큰(입력/출력)', key: 'tokens', width: 140, render: (r) => `${num(r.inputTokens)} / ${num(r.outputTokens)}` },
  { title: '결과', key: 'ok', width: 160, render: (r) => h(StatusBadge, { tone: r.ok ? 'good' : 'critical', label: r.ok ? '성공' : r.message ?? '실패' }) },
]
const activeLabel = computed(() => data.value?.providers.find((p) => p.provider === data.value?.activeProvider)?.label ?? null)
</script>

<template>
  <div class="page">
    <PageHeader title="운영사 공용 AI 키" description="학원이 학원 설정 > AI 연동에서 자기 키를 등록하지 않았을 때 쓰는 운영사 키입니다. 공용 키 사용분에만 학원별 한도·과금이 적용됩니다.">
      <NButton secondary @click="router.push('/platform/ai-billing')"><template #icon><Coins :size="15" /></template>사용량·과금</NButton>
    </PageHeader>

    <NAlert type="info" :bordered="false" class="rise block">
      <template #icon><ShieldCheck :size="18" /></template>
      API 키는 서버에 암호화해 저장하며 <b>저장 후에는 다시 볼 수 없습니다</b>(끝 4자리만 표시). 학원 키가 없는 학원은 아래에서 '사용'으로 고른 공급자 하나로 문항을 만듭니다.
    </NAlert>

    <NSpin :show="!data">
      <template v-if="data">
        <div class="grid grid-4 stats rise">
          <div class="card stat"><span class="muted">공용 키 공급자</span><b>{{ activeLabel ?? '꺼짐' }}</b></div>
          <div class="card stat"><span class="muted">{{ data.usage.month }} 호출</span><b>{{ num(data.usage.calls) }}회</b><small class="muted">실패 {{ num(data.usage.failures) }}회</small></div>
          <div class="card stat"><span class="muted">입력 토큰</span><b>{{ k(data.usage.inputTokens) }}</b></div>
          <div class="card stat"><span class="muted">출력 토큰</span><b>{{ k(data.usage.outputTokens) }}</b></div>
        </div>

        <div class="grid grid-2 providers">
          <LlmProviderCard
            v-for="p in data.providers"
            :key="`${p.provider}-${formKey}`"
            class="rise"
            :p="p"
            :active="data.activeProvider === p.provider"
            active-label="학원 키가 없는 학원에 이 공급자를 공용으로 사용"
            :busy="busy"
            @save="(input) => save(p.provider, input)"
            @test="test(p.provider)"
            @activate="activate(p.provider)"
          />
        </div>
        <div class="row off">
          <NButton v-if="data.activeProvider" size="small" quaternary type="error" :loading="busy === 'active'" @click="activate(null)">공용 AI 키 끄기</NButton>
        </div>

        <section class="card rise">
          <h3 class="card-title">최근 호출</h3>
          <p class="card-sub">학원 키 호출도 기록만 남깁니다. 학원별 사용량과 초과 과금은 [사용량·과금]에서 봅니다.</p>
          <NDataTable size="small" :columns="recentColumns" :data="data.recent" :bordered="false" :scroll-x="950" class="mt" />
        </section>
      </template>
    </NSpin>
  </div>
</template>

<style scoped>
.block {
  margin-bottom: 18px;
}
.stats {
  margin-bottom: 18px;
}
.stat {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 16px 18px;
}
.stat b {
  font-size: 20px;
}
.providers {
  margin-bottom: 8px;
}
.off {
  justify-content: flex-end;
  margin-bottom: 18px;
}
.mt {
  margin-top: 10px;
}
</style>

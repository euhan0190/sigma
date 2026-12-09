<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { NAlert, NButton, NProgress, NSpin, NSwitch, useMessage } from 'naive-ui'
import { KeyRound, ShieldCheck } from '@lucide/vue'
import LlmProviderCard from '@/components/LlmProviderCard.vue'
import { getAcademyLlm, saveAcademyLlmProvider, setAcademyLlmActive, setAcademyLlmUseShared, testAcademyLlmProvider, type AcademyLlmSettings } from '@/api/academyLlm'
import type { LlmProvider } from '@/api/llmAdmin'
import { num } from '@/utils/format'
import { useAiAgentStore } from '@/stores/aiAgent'

/** 학원 설정 > AI 연동: 학원 LLM API 키 등록, 사용할 공급자, 운영사 공용 AI 사용 여부 */
const message = useMessage()
const aiAgent = useAiAgentStore()
const data = ref<AcademyLlmSettings | null>(null)
const formKey = ref(0)
const busy = ref<string | null>(null)

function apply(d: AcademyLlmSettings) {
  data.value = d
  formKey.value++
}
onMounted(async () => {
  try {
    apply(await getAcademyLlm())
  } catch (e) {
    message.error(e instanceof Error ? e.message : 'AI 연동 설정을 불러오지 못했습니다.')
  }
})

async function run(key: string, fn: () => Promise<AcademyLlmSettings>, done: string) {
  busy.value = key
  try {
    apply(await fn())
    void aiAgent.load()
    message.success(done)
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    busy.value = null
  }
}
const save = (provider: LlmProvider, input: { enabled: boolean; model: string; baseUrl: string | null; apiKey: string | null }) =>
  run(`save-${provider}`, () => saveAcademyLlmProvider(provider, input), '저장했습니다.')
const activate = (provider: LlmProvider | null) =>
  run('active', () => setAcademyLlmActive(provider), provider ? 'AI 문제 생성에 학원 키를 씁니다.' : '학원 키를 쓰지 않습니다.')
const toggleShared = (v: boolean) => run('shared', () => setAcademyLlmUseShared(v), v ? '학원 키가 없을 때 운영사 공용 AI를 씁니다.' : '운영사 공용 AI를 쓰지 않습니다.')
async function test(provider: LlmProvider) {
  busy.value = `test-${provider}`
  try {
    const r = await testAcademyLlmProvider(provider)
    r.ok ? message.success(r.message) : message.error(r.message)
    apply(await getAcademyLlm())
  } catch (e) {
    message.error(e instanceof Error ? e.message : '테스트하지 못했습니다.')
  } finally {
    busy.value = null
  }
}

const k = (n: number | null) => (n === null ? '무제한' : `${num(Math.round(n / 1000))}K`)
const shared = computed(() => data.value?.sharedUsage ?? null)
const sharedPct = computed(() => (shared.value?.includedTokens ? Math.min(100, Math.round((shared.value.usedTokens / shared.value.includedTokens) * 100)) : 0))
const activeLabel = computed(() => data.value?.providers.find((p) => p.provider === data.value?.activeProvider)?.label ?? null)
</script>

<template>
  <NSpin :show="!data">
    <div v-if="data" class="ai">
      <NAlert type="info" :bordered="false">
        <template #icon><ShieldCheck :size="18" /></template>
        학원이 직접 발급한 LLM API 키를 등록하면 AI 문제 생성에 그 키를 씁니다(사용료는 공급자에 직접 냅니다). 키는 암호화해 저장하고 끝 4자리만 보여 줍니다.
      </NAlert>

      <section class="now" :class="{ off: !data.keySource }">
        <KeyRound :size="18" />
        <div class="grow">
          <strong v-if="data.keySource === 'TENANT'">학원 키 사용 중 · {{ activeLabel }}</strong>
          <strong v-else-if="data.keySource === 'PLATFORM'">운영사 공용 AI 사용 중 · {{ data.sharedProviderLabel }}</strong>
          <strong v-else>AI 문제 생성을 쓸 수 없습니다</strong>
          <div class="muted small">
            <template v-if="data.keySource === 'TENANT'">이번 달 학원 키 사용: {{ num(data.ownUsage.calls) }}회 · 입력 {{ k(data.ownUsage.inputTokens) }} / 출력 {{ k(data.ownUsage.outputTokens) }} 토큰</template>
            <template v-else-if="data.keySource === 'PLATFORM'">아래에서 학원 키를 등록하고 '사용할 공급자'로 고르면 학원 키로 바뀝니다.</template>
            <template v-else>학원 키를 등록하거나, 운영사 공용 AI 사용을 켜세요.</template>
          </div>
        </div>
        <NButton v-if="data.activeProvider" size="small" quaternary :loading="busy === 'active'" @click="activate(null)">학원 키 쓰지 않기</NButton>
      </section>

      <section class="shared">
        <div class="between">
          <div>
            <strong>학원 키가 없을 때 운영사 공용 AI 사용</strong>
            <div class="muted small">
              {{ data.sharedAvailable ? `운영사 공용 AI: ${data.sharedProviderLabel ?? '-'} · 요금제의 월 사용 한도와 초과 요금이 적용됩니다.` : '지금은 운영사 공용 AI가 꺼져 있습니다.' }}
            </div>
          </div>
          <NSwitch :value="data.useShared" :loading="busy === 'shared'" @update:value="toggleShared" />
        </div>
        <div v-if="data.useShared && shared" class="usage">
          <div class="between small">
            <span>이번 달 공용 AI 사용량 ({{ shared.month }})</span>
            <span class="num">{{ k(shared.usedTokens) }} / {{ k(shared.includedTokens) }} 토큰</span>
          </div>
          <NProgress v-if="shared.includedTokens" type="line" :percentage="sharedPct" :show-indicator="false" :status="shared.blocked ? 'error' : sharedPct >= 80 ? 'warning' : 'success'" :height="6" />
          <div class="muted small">
            {{ shared.blocked ? '이번 달 한도를 모두 써서 다음 달 1일까지 공용 AI를 쓸 수 없습니다.' : shared.overagePolicy === 'BLOCK' ? '한도를 다 쓰면 다음 달까지 멈춥니다.' : `한도를 넘으면 초과분이 요금에 더해집니다${shared.overageTokens ? ` (현재 초과 ${k(shared.overageTokens)})` : ''}.` }}
          </div>
        </div>
      </section>

      <h3 class="sub">학원 API 키</h3>
      <div class="grid grid-2">
        <LlmProviderCard
          v-for="p in data.providers"
          :key="`${p.provider}-${formKey}`"
          :p="p"
          :active="data.activeProvider === p.provider"
          active-label="AI 문제 생성에 이 공급자(학원 키) 사용"
          :busy="busy"
          @save="(input) => save(p.provider, input)"
          @test="test(p.provider)"
          @activate="activate(p.provider)"
        />
      </div>
    </div>
  </NSpin>
</template>

<style scoped>
.ai {
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.now,
.shared {
  padding: 14px 16px;
  border-radius: 14px;
  border: 1px solid var(--border);
  background: var(--surface);
}
.now {
  display: flex;
  align-items: center;
  gap: 12px;
  border-color: var(--brand);
}
.now.off {
  border-color: var(--critical);
}
.grow {
  flex: 1;
  min-width: 0;
}
.small {
  font-size: 12px;
}
.usage {
  margin-top: 10px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.sub {
  margin: 6px 0 0;
  font-size: 15px;
}
.shared .between {
  align-items: flex-start;
}
</style>

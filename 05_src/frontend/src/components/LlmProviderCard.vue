<script setup lang="ts">
import { reactive } from 'vue'
import { NButton, NForm, NFormItem, NInput, NRadio, NSwitch } from 'naive-ui'
import { Bot, PlugZap } from '@lucide/vue'
import StatusBadge from '@/components/StatusBadge.vue'
import SecretField from '@/components/SecretField.vue'
import type { LlmProvider, LlmProviderSetting, LlmStatus } from '@/api/llmAdmin'
import { fromNow } from '@/utils/format'

/**
 * LLM 공급자 1개 설정 카드 (운영 콘솔 공용 키, 학원 설정의 학원 키에서 같이 쓴다).
 * 부모는 저장·테스트 후 받은 새 값으로 :key를 바꿔 카드를 다시 그린다(입력 초기화).
 */
const props = defineProps<{ p: LlmProviderSetting; active: boolean; activeLabel: string; busy: string | null }>()
const emit = defineEmits<{
  save: [input: { enabled: boolean; model: string; baseUrl: string | null; apiKey: string | null }]
  test: []
  activate: []
}>()
const form = reactive({ enabled: props.p.enabled, model: props.p.model, baseUrl: props.p.baseUrl ?? '', apiKey: null as string | null })

const STATUS: Record<LlmStatus, { tone: 'good' | 'critical' | 'neutral' | 'info'; label: string }> = {
  OK: { tone: 'good', label: '연결됨' },
  ERROR: { tone: 'critical', label: '오류' },
  NOT_TESTED: { tone: 'info', label: '테스트 전' },
  OFF: { tone: 'neutral', label: '사용 안 함' },
}
const GUIDE: Record<LlmProvider, { console: string; note: string }> = {
  CLAUDE: { console: 'console.anthropic.com > API Keys', note: 'PDF·이미지 분석 지원' },
  OPENAI: { console: 'platform.openai.com > API keys', note: 'PDF·이미지 분석 지원' },
  GEMINI: { console: 'aistudio.google.com > Get API key', note: 'PDF·이미지 분석 지원' },
  DEEPSEEK: { console: 'platform.deepseek.com > API keys', note: '이미지 분석 미지원 — PDF는 글자만 추출해 보냅니다' },
}

function save() {
  emit('save', { enabled: form.enabled, model: form.model.trim(), baseUrl: form.baseUrl.trim() || null, apiKey: form.apiKey ? form.apiKey.trim() : null })
}
</script>

<template>
  <section class="card provider" :class="{ active }">
    <header class="between">
      <div class="row">
        <span class="logo"><Bot :size="18" /></span>
        <div>
          <strong>{{ p.label }}</strong>
          <div class="muted small">{{ GUIDE[p.provider].note }}</div>
        </div>
      </div>
      <StatusBadge :tone="STATUS[p.status].tone" :label="STATUS[p.status].label" />
    </header>

    <div class="use">
      <NRadio :checked="active" :disabled="!p.enabled || !p.apiKey.configured || busy === 'active'" @update:checked="emit('activate')">{{ activeLabel }}</NRadio>
    </div>

    <NForm label-placement="top" size="small" :show-feedback="false" class="form">
      <NFormItem label="사용"><NSwitch v-model:value="form.enabled" /></NFormItem>
      <NFormItem label="API 키">
        <SecretField v-model="form.apiKey" :current="p.apiKey" :placeholder="`${GUIDE[p.provider].console}에서 발급한 키`" />
      </NFormItem>
      <NFormItem :label="`모델 (기본 ${p.defaultModel})`">
        <NInput v-model:value="form.model" :placeholder="p.defaultModel" :input-props="{ spellcheck: false }" />
      </NFormItem>
      <NFormItem label="API 주소 (선택 · 프록시를 쓸 때만)">
        <NInput v-model:value="form.baseUrl" placeholder="비우면 공식 주소" :input-props="{ spellcheck: false }" />
      </NFormItem>
    </NForm>

    <footer class="between">
      <span class="muted small">{{ p.lastTestedAt ? `${fromNow(p.lastTestedAt)} 테스트 · ${p.lastTestMessage ?? ''}` : '아직 테스트하지 않았습니다' }}</span>
      <div class="row">
        <NButton size="small" secondary :loading="busy === `test-${p.provider}`" :disabled="!p.apiKey.configured" @click="emit('test')"><template #icon><PlugZap :size="14" /></template>연결 테스트</NButton>
        <NButton size="small" type="primary" :loading="busy === `save-${p.provider}`" @click="save">저장</NButton>
      </div>
    </footer>
  </section>
</template>

<style scoped>
.provider {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.provider.active {
  border-color: var(--brand);
  box-shadow: 0 0 0 1px var(--brand), var(--shadow);
}
.logo {
  width: 34px;
  height: 34px;
  border-radius: 10px;
  display: grid;
  place-items: center;
  color: #fff;
  background: var(--brand-grad);
}
.small {
  font-size: 12px;
}
.use {
  padding: 8px 10px;
  border-radius: 10px;
  background: var(--surface-2);
}
.form {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
footer {
  flex-wrap: wrap;
}
</style>

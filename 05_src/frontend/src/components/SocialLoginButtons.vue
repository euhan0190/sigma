<script setup lang="ts">
import { computed } from 'vue'
import { NSpin } from 'naive-ui'
import type { SocialProvider } from '@/api/auth'
import ProviderLogo from './ProviderLogo.vue'

/**
 * 간편 로그인 버튼. 각 사 브랜드 가이드의 색·로고·문구를 따른다.
 *  - 카카오: 배경 #FEE500, 말풍선 심볼, 글자 검정 85%
 *  - 네이버: 배경 #03C75A, 흰색 N 로고
 *  - Google: 흰 배경 + 테두리, 4색 G 로고 (다크 테마에서도 흰 버튼 유지)
 */
const props = defineProps<{ providers: SocialProvider[]; loading: SocialProvider | null }>()
const emit = defineEmits<{ select: [provider: SocialProvider] }>()

const BUTTONS: { provider: SocialProvider; label: string }[] = [
  { provider: 'kakao', label: '카카오 로그인' },
  { provider: 'naver', label: '네이버 로그인' },
  { provider: 'google', label: 'Google 계정으로 로그인' },
]
const shown = computed(() => BUTTONS.filter((b) => props.providers.includes(b.provider)))
</script>

<template>
  <div class="social">
    <button
      v-for="b in shown"
      :key="b.provider"
      type="button"
      class="btn"
      :class="b.provider"
      :disabled="!!loading"
      :aria-busy="loading === b.provider"
      @click="emit('select', b.provider)"
    >
      <span class="logo" aria-hidden="true">
        <NSpin v-if="loading === b.provider" :size="16" :stroke="b.provider === 'naver' ? '#fff' : '#191919'" />
        <ProviderLogo v-else :provider="b.provider" />
      </span>
      <span class="label">{{ b.label }}</span>
    </button>
  </div>
</template>

<style scoped>
.social {
  display: grid;
  gap: 10px;
}
.btn {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  height: 48px;
  border-radius: 12px;
  border: 1px solid transparent;
  font: inherit;
  font-size: 15px;
  font-weight: 600;
  cursor: pointer;
  transition:
    filter 0.15s,
    transform 0.15s;
}
.btn:hover:not(:disabled) {
  filter: brightness(0.96);
  transform: translateY(-1px);
}
.btn:focus-visible {
  outline: 2px solid var(--brand);
  outline-offset: 2px;
}
.btn:disabled {
  cursor: progress;
  opacity: 0.75;
}
.logo {
  position: absolute;
  left: 18px;
  display: grid;
  place-items: center;
  width: 22px;
  height: 22px;
}
.kakao {
  background: #fee500;
  color: rgba(0, 0, 0, 0.85);
}
.naver {
  background: #03c75a;
  color: #fff;
}
.google {
  background: #fff;
  color: #1f1f1f;
  border-color: #dadce0;
}
</style>

<script setup lang="ts">
import type { SocialProvider } from '@/api/auth'

/** 카카오·네이버·구글 로고 (각 사 브랜드 가이드의 공식 심볼 형태) */
withDefaults(defineProps<{ provider: SocialProvider; size?: number; naverColor?: string }>(), { size: 20, naverColor: '#fff' })
</script>

<template>
  <svg v-if="provider === 'kakao'" viewBox="0 0 24 24" :width="size" :height="size" aria-hidden="true">
    <path fill="#000" d="M12 3C6.48 3 2 6.58 2 11c0 2.85 1.86 5.35 4.66 6.77l-.95 3.48c-.08.3.26.54.52.37l4.15-2.74c.53.07 1.07.12 1.62.12 5.52 0 10-3.58 10-8S17.52 3 12 3z" />
  </svg>
  <svg v-else-if="provider === 'naver'" viewBox="0 0 24 24" :width="size * 0.75" :height="size * 0.75" aria-hidden="true">
    <path :fill="naverColor" d="M16.27 12.84 7.46 0H0v24h7.73V11.16L16.54 24H24V0h-7.73z" />
  </svg>
  <svg v-else viewBox="0 0 48 48" :width="size * 0.95" :height="size * 0.95" aria-hidden="true">
    <path fill="#EA4335" d="M24 9.5c3.54 0 6.71 1.22 9.21 3.6l6.85-6.85C35.9 2.38 30.47 0 24 0 14.62 0 6.51 5.38 2.56 13.22l7.98 6.19C12.43 13.72 17.74 9.5 24 9.5z" />
    <path fill="#4285F4" d="M46.98 24.55c0-1.57-.15-3.09-.38-4.55H24v9.02h12.94c-.58 2.96-2.26 5.48-4.78 7.18l7.73 6c4.51-4.18 7.09-10.36 7.09-17.65z" />
    <path fill="#FBBC05" d="M10.53 28.59c-.48-1.45-.76-2.99-.76-4.59s.27-3.14.76-4.59l-7.98-6.19C.92 16.46 0 20.12 0 24c0 3.88.92 7.54 2.56 10.78l7.97-6.19z" />
    <path fill="#34A853" d="M24 48c6.48 0 11.93-2.13 15.89-5.81l-7.73-6c-2.15 1.45-4.92 2.3-8.16 2.3-6.26 0-11.57-4.22-13.47-9.91l-7.98 6.19C6.51 42.62 14.62 48 24 48z" />
  </svg>
</template>

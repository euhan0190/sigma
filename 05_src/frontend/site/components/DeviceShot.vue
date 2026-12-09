<script setup lang="ts">
import { shot } from '../lib/site'

/** 실제 화면 캡처를 기기 프레임에 넣고, 번호 표시(callouts: 화면 기준 % 좌표)를 얹는다 */
defineProps<{
  name: string
  kind?: 'browser' | 'phone' | 'tablet'
  url?: string
  alt: string
  callouts?: { x: number; y: number }[]
  eager?: boolean
}>()
</script>

<template>
  <figure class="device" :class="`kind-${kind ?? 'browser'}`">
    <div v-if="(kind ?? 'browser') === 'browser'" class="browser">
      <div class="browser-bar" aria-hidden="true">
        <i></i><i></i><i></i><span>{{ url ?? 'sigma 학원관리' }}</span>
      </div>
      <div class="screen">
        <img :src="shot(name)" :alt="alt" :loading="eager ? 'eager' : 'lazy'" decoding="async" width="1800" height="1125" />
        <span v-for="(c, i) in callouts ?? []" :key="i" class="callout" :style="{ left: `${c.x}%`, top: `${c.y}%` }">{{ i + 1 }}</span>
      </div>
    </div>
    <div v-else :class="kind">
      <div class="screen">
        <img :src="shot(name)" :alt="alt" :loading="eager ? 'eager' : 'lazy'" decoding="async" :width="kind === 'phone' ? 780 : 1230" :height="kind === 'phone' ? 1688 : 1770" />
        <span v-for="(c, i) in callouts ?? []" :key="i" class="callout" :style="{ left: `${c.x}%`, top: `${c.y}%` }">{{ i + 1 }}</span>
      </div>
    </div>
  </figure>
</template>

<style scoped>
.device {
  margin: 0;
}
.screen {
  position: relative;
}
.screen img {
  width: 100%;
  height: auto;
  /* 이미지가 늦게 와도 프레임 높이가 무너지지 않게 비율을 미리 잡는다 */
  aspect-ratio: 1800 / 1125;
  background: var(--surface-2);
}
.phone .screen img {
  aspect-ratio: 780 / 1688;
}
.tablet .screen img {
  aspect-ratio: 1230 / 1770;
}
.device.kind-phone {
  display: flex;
  justify-content: center;
}
.phone .screen img {
  border-radius: 36px;
}
.tablet .screen img {
  border-radius: 20px;
}
</style>

<script setup lang="ts">
import { NButton, NInput, useMessage } from 'naive-ui'
import { Copy } from '@lucide/vue'

/** 읽기 전용 값 + 복사 버튼 (Redirect URI, 웹훅 URL 등 외부 콘솔에 등록할 값) */
const props = defineProps<{ value: string }>()
const message = useMessage()

async function copy() {
  try {
    await navigator.clipboard.writeText(props.value)
    message.success('복사했습니다.')
  } catch {
    message.warning('복사하지 못했습니다. 직접 선택해 복사하세요.')
  }
}
</script>

<template>
  <div class="copy">
    <NInput :value="value" readonly />
    <NButton secondary aria-label="복사" @click="copy"><Copy :size="15" /></NButton>
  </div>
</template>

<style scoped>
.copy {
  display: flex;
  gap: 8px;
}
.copy :deep(.n-input) {
  flex: 1;
  min-width: 0;
}
</style>

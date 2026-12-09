<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { NModal } from 'naive-ui'
import { FileText, ImageOff } from '@lucide/vue'

/**
 * 인증이 필요한 첨부 파일 보기. <img src>로는 Bearer 토큰을 보낼 수 없어 Blob으로 받아 표시한다.
 * 이미지는 썸네일 → 누르면 크게, 그 밖의 파일은 내려받기 링크.
 */
const props = defineProps<{ fileName: string; contentType: string; load: () => Promise<Blob> }>()
const url = ref<string | null>(null)
const failed = ref(false)
const open = ref(false)
const isImage = props.contentType.startsWith('image/')

onMounted(async () => {
  try {
    url.value = URL.createObjectURL(await props.load())
  } catch {
    failed.value = true
  }
})
onBeforeUnmount(() => {
  if (url.value) URL.revokeObjectURL(url.value)
})
</script>

<template>
  <div class="auth-file">
    <template v-if="isImage">
      <button v-if="url" type="button" class="thumb" :title="fileName" @click="open = true"><img :src="url" :alt="fileName" /></button>
      <div v-else class="thumb placeholder"><ImageOff v-if="failed" :size="18" /><span v-else class="muted">불러오는 중</span></div>
      <NModal v-model:show="open" preset="card" :title="fileName" style="max-width: min(960px, 96vw)">
        <img v-if="url" :src="url" :alt="fileName" class="full" />
      </NModal>
    </template>
    <a v-else-if="url" :href="url" :download="fileName" class="doc"><FileText :size="16" />{{ fileName }}</a>
    <span v-else class="muted doc"><FileText :size="16" />{{ failed ? '불러오지 못함' : fileName }}</span>
  </div>
</template>

<style scoped>
.thumb {
  width: 96px;
  height: 96px;
  padding: 0;
  border: 1px solid var(--border);
  border-radius: 12px;
  overflow: hidden;
  background: var(--surface-2);
  cursor: zoom-in;
  display: grid;
  place-items: center;
  font-size: 11px;
}
.thumb img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}
.placeholder {
  cursor: default;
}
.full {
  width: 100%;
  height: auto;
  border-radius: 8px;
}
.doc {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  color: var(--brand);
}
</style>

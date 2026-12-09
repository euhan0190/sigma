<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { NButton, NModal, NSlider } from 'naive-ui'
import { RotateCcw, ZoomIn, ZoomOut } from '@lucide/vue'

/**
 * 사진 영역 조정 (가로:세로 2:3 고정).
 * 사진을 끌어 위치를 옮기고, 슬라이더·마우스 휠로 확대·축소한다. 적용하면 고른 영역을 가로 최대 500px JPEG(data URL)로 만든다.
 */
const show = defineModel<boolean>('show', { required: true })
const props = withDefaults(defineProps<{ file: File | null; maxWidth?: number; title?: string }>(), { maxWidth: 500, title: '사진 영역 조정' })
const emit = defineEmits<{ done: [dataUrl: string] }>()

/** 화면의 자르기 틀 (2:3) */
const FW = 240
const FH = 360

const src = ref('')
const img = ref<HTMLImageElement | null>(null)
const natural = ref({ w: 0, h: 0 })
const scale = ref(1)
const pos = ref({ x: 0, y: 0 })
const error = ref('')

const minScale = computed(() => (natural.value.w ? Math.max(FW / natural.value.w, FH / natural.value.h) : 1))
const maxScale = computed(() => minScale.value * 5)
/** 슬라이더 값: 1 = 틀에 꽉 차게, 5 = 5배 확대 */
const zoom = computed({
  get: () => scale.value / minScale.value,
  set: (v: number) => zoomTo(v * minScale.value),
})

watch(
  () => [show.value, props.file] as const,
  ([open, file]) => {
    if (src.value) URL.revokeObjectURL(src.value)
    src.value = ''
    natural.value = { w: 0, h: 0 }
    error.value = ''
    if (!open || !file) return
    if (!/^image\/(jpeg|png|webp|gif|bmp)$/.test(file.type)) {
      error.value = 'JPG·PNG 같은 사진 파일만 올릴 수 있습니다.'
      return
    }
    src.value = URL.createObjectURL(file)
  },
  { immediate: true },
)

function onLoad(e: Event) {
  const el = e.target as HTMLImageElement
  img.value = el
  natural.value = { w: el.naturalWidth, h: el.naturalHeight }
  reset()
}
function onError() {
  error.value = '사진을 열 수 없습니다. 다른 파일을 골라 주세요.'
}

function reset() {
  scale.value = minScale.value
  pos.value = { x: (FW - natural.value.w * scale.value) / 2, y: (FH - natural.value.h * scale.value) / 2 }
}

/** 사진이 틀 밖으로 빠져 빈 곳이 생기지 않게 */
function clamp(p: { x: number; y: number }, s = scale.value) {
  const w = natural.value.w * s
  const h = natural.value.h * s
  return { x: Math.min(0, Math.max(FW - w, p.x)), y: Math.min(0, Math.max(FH - h, p.y)) }
}

/** 틀 가운데(또는 지정한 점)를 기준으로 확대·축소 */
function zoomTo(next: number, cx = FW / 2, cy = FH / 2) {
  const s = Math.min(maxScale.value, Math.max(minScale.value, next))
  const k = s / scale.value
  const p = { x: cx - (cx - pos.value.x) * k, y: cy - (cy - pos.value.y) * k }
  scale.value = s
  pos.value = clamp(p, s)
}

function onWheel(e: WheelEvent) {
  const rect = (e.currentTarget as HTMLElement).getBoundingClientRect()
  zoomTo(scale.value * (e.deltaY < 0 ? 1.08 : 1 / 1.08), e.clientX - rect.left, e.clientY - rect.top)
}

// 끌어서 옮기기 (마우스·터치)
let drag: { id: number; x: number; y: number; px: number; py: number } | null = null
function onDown(e: PointerEvent) {
  ;(e.currentTarget as HTMLElement).setPointerCapture(e.pointerId)
  drag = { id: e.pointerId, x: e.clientX, y: e.clientY, px: pos.value.x, py: pos.value.y }
}
function onMove(e: PointerEvent) {
  if (!drag || drag.id !== e.pointerId) return
  pos.value = clamp({ x: drag.px + e.clientX - drag.x, y: drag.py + e.clientY - drag.y })
}
function onUp() {
  drag = null
}

/** 고른 영역의 원본 크기 → 가로 최대 maxWidth, 세로는 가로 × 1.5 */
const output = computed(() => {
  const sw = FW / scale.value
  const w = Math.max(1, Math.min(props.maxWidth, Math.round(sw)))
  return { w, h: Math.round(w * 1.5) }
})

function apply() {
  if (!img.value || !natural.value.w) return
  const { w, h } = output.value
  const canvas = document.createElement('canvas')
  canvas.width = w
  canvas.height = h
  const ctx = canvas.getContext('2d')!
  ctx.fillStyle = '#fff'
  ctx.fillRect(0, 0, w, h)
  ctx.imageSmoothingEnabled = true
  ctx.imageSmoothingQuality = 'high'
  const sx = -pos.value.x / scale.value
  const sy = -pos.value.y / scale.value
  ctx.drawImage(img.value, sx, sy, FW / scale.value, FH / scale.value, 0, 0, w, h)
  emit('done', canvas.toDataURL('image/jpeg', 0.88))
  show.value = false
}
</script>

<template>
  <NModal v-model:show="show" preset="card" :title="title" style="max-width: 420px" :mask-closable="false">
    <p v-if="error" class="error">{{ error }}</p>
    <template v-else>
      <div
        class="stage"
        :style="{ width: `${FW}px`, height: `${FH}px` }"
        @wheel.prevent="onWheel"
        @pointerdown="onDown"
        @pointermove="onMove"
        @pointerup="onUp"
        @pointercancel="onUp"
      >
        <img
          v-if="src"
          :src="src"
          alt=""
          draggable="false"
          :style="{ width: `${natural.w * scale}px`, height: `${natural.h * scale}px`, transform: `translate(${pos.x}px, ${pos.y}px)` }"
          @load="onLoad"
          @error="onError"
        />
        <div class="grid" aria-hidden="true" />
      </div>
      <div class="zoom">
        <ZoomOut :size="16" />
        <NSlider v-model:value="zoom" :min="1" :max="5" :step="0.01" :tooltip="false" />
        <ZoomIn :size="16" />
        <NButton quaternary circle size="small" title="처음 위치로" @click="reset"><RotateCcw :size="15" /></NButton>
      </div>
      <p class="muted small hint">사진을 끌어 위치를 옮기고, 휠이나 슬라이더로 확대하세요. 가로:세로 2:3 · 저장 크기 {{ output.w }}×{{ output.h }}px</p>
    </template>
    <template #footer>
      <div class="row" style="justify-content: flex-end; gap: 8px">
        <NButton @click="show = false">취소</NButton>
        <NButton type="primary" :disabled="!!error || !natural.w" @click="apply">적용</NButton>
      </div>
    </template>
  </NModal>
</template>

<style scoped>
.stage {
  position: relative;
  margin: 0 auto;
  overflow: hidden;
  border-radius: 12px;
  background: var(--surface-2);
  cursor: grab;
  touch-action: none;
  user-select: none;
}
.stage:active {
  cursor: grabbing;
}
.stage img {
  position: absolute;
  left: 0;
  top: 0;
  max-width: none;
  transform-origin: 0 0;
  pointer-events: none;
}
.grid {
  position: absolute;
  inset: 0;
  pointer-events: none;
  border: 2px solid rgba(255, 255, 255, 0.9);
  border-radius: 12px;
  box-shadow: inset 0 0 0 1px rgba(0, 0, 0, 0.25);
  background:
    linear-gradient(to right, transparent calc(33.33% - 0.5px), rgba(255, 255, 255, 0.5) calc(33.33% - 0.5px), rgba(255, 255, 255, 0.5) calc(33.33% + 0.5px), transparent calc(33.33% + 0.5px)),
    linear-gradient(to right, transparent calc(66.66% - 0.5px), rgba(255, 255, 255, 0.5) calc(66.66% - 0.5px), rgba(255, 255, 255, 0.5) calc(66.66% + 0.5px), transparent calc(66.66% + 0.5px)),
    linear-gradient(to bottom, transparent calc(33.33% - 0.5px), rgba(255, 255, 255, 0.5) calc(33.33% - 0.5px), rgba(255, 255, 255, 0.5) calc(33.33% + 0.5px), transparent calc(33.33% + 0.5px)),
    linear-gradient(to bottom, transparent calc(66.66% - 0.5px), rgba(255, 255, 255, 0.5) calc(66.66% - 0.5px), rgba(255, 255, 255, 0.5) calc(66.66% + 0.5px), transparent calc(66.66% + 0.5px));
}
.zoom {
  display: flex;
  align-items: center;
  gap: 10px;
  margin: 14px auto 0;
  max-width: 300px;
}
.hint {
  text-align: center;
  margin: 8px 0 0;
}
.error {
  color: var(--critical-text);
}
</style>

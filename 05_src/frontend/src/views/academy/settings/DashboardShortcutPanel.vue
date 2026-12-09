<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { NButton, NEmpty, NInput, NPopconfirm, NSpin, useMessage } from 'naive-ui'
import { ArrowDown, ArrowUp, Check, Plus, RotateCcw, X } from '@lucide/vue'
import {
  DEFAULT_SHORTCUTS,
  getDashboardShortcuts,
  MAX_SHORTCUTS,
  resetDashboardShortcuts,
  saveDashboardShortcuts,
  SHORTCUT_CATALOG,
  type ShortcutDef,
} from '@/api/shortcuts'

/**
 * 학원 설정 > 대시보드 바로가기. 대시보드 상단에 보여 줄 바로가기를 고르고 순서·표시 이름을 정한다.
 * 첫 번째 바로가기는 강조 버튼으로 보인다.
 */
const message = useMessage()
const loading = ref(true)
const saving = ref(false)
const configured = ref(false)

interface Line {
  def: ShortcutDef
  label: string
}
const lines = ref<Line[]>([])
const saved = ref('')
const snapshot = () => JSON.stringify(lines.value.map((l) => [l.def.code, l.label.trim()]))
const dirty = computed(() => snapshot() !== saved.value)

const defOf = (code: string) => SHORTCUT_CATALOG.find((d) => d.code === code)
function apply(codes: { code: string; label: string | null }[]) {
  lines.value = codes.flatMap((s) => {
    const def = defOf(s.code)
    return def ? [{ def, label: s.label ?? '' }] : []
  })
  saved.value = snapshot()
}

onMounted(async () => {
  try {
    const s = await getDashboardShortcuts()
    configured.value = s.configured
    apply(s.configured ? s.shortcuts : DEFAULT_SHORTCUTS.map((code) => ({ code, label: null })))
  } catch (e) {
    message.error(e instanceof Error ? e.message : '바로가기를 불러오지 못했습니다.')
  } finally {
    loading.value = false
  }
})

// 카탈로그 (그룹별)
const groups = computed(() => {
  const map = new Map<string, ShortcutDef[]>()
  for (const d of SHORTCUT_CATALOG) map.set(d.group, [...(map.get(d.group) ?? []), d])
  return [...map.entries()]
})
const added = computed(() => new Set(lines.value.map((l) => l.def.code)))
const full = computed(() => lines.value.length >= MAX_SHORTCUTS)

function add(def: ShortcutDef) {
  if (added.value.has(def.code) || full.value) return
  lines.value.push({ def, label: '' })
}
function remove(i: number) {
  lines.value.splice(i, 1)
}
function move(i: number, delta: number) {
  const j = i + delta
  if (j < 0 || j >= lines.value.length) return
  const [line] = lines.value.splice(i, 1)
  lines.value.splice(j, 0, line!)
}

async function save() {
  saving.value = true
  try {
    const s = await saveDashboardShortcuts(lines.value.map((l) => ({ code: l.def.code, label: l.label.trim() || null })))
    configured.value = true
    apply(s.shortcuts)
    message.success(lines.value.length ? '대시보드 바로가기를 저장했습니다.' : '바로가기를 모두 뺐습니다. 대시보드에 바로가기가 보이지 않습니다.')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    saving.value = false
  }
}

async function reset() {
  await resetDashboardShortcuts()
  configured.value = false
  apply(DEFAULT_SHORTCUTS.map((code) => ({ code, label: null })))
  message.success('기본 바로가기로 되돌렸습니다.')
}
</script>

<template>
  <NSpin :show="loading">
    <p class="muted lead">
      대시보드 상단에 보여 줄 바로가기를 고르세요. 순서대로 보이며 첫 번째는 강조 버튼입니다. 최대 {{ MAX_SHORTCUTS }}개, 학원의 모든 직원에게 같게 보입니다.
      <span v-if="!configured" class="tag">기본값 사용 중</span>
    </p>

    <!-- 미리보기 -->
    <div class="preview">
      <span class="preview-label">미리보기</span>
      <div class="quick">
        <span v-for="(l, i) in lines" :key="l.def.code" class="chip" :class="{ primary: i === 0 }">
          <component :is="l.def.icon" :size="15" />{{ l.label.trim() || l.def.label }}
        </span>
        <span v-if="!lines.length" class="none">바로가기 없음 (대시보드에 표시하지 않음)</span>
      </div>
    </div>

    <div class="layout">
      <section class="pane">
        <h4>표시할 바로가기 <span class="muted">{{ lines.length }}/{{ MAX_SHORTCUTS }}</span></h4>
        <NEmpty v-if="!lines.length" description="오른쪽에서 바로가기를 추가하세요" />
        <div v-for="(l, i) in lines" :key="l.def.code" class="line">
          <span class="order">{{ i + 1 }}</span>
          <span class="icon"><component :is="l.def.icon" :size="16" /></span>
          <div class="grow">
            <NInput v-model:value="l.label" size="small" :placeholder="l.def.label" :maxlength="20" />
            <div class="muted small">{{ l.def.group }} · {{ l.def.label }}</div>
          </div>
          <NButton quaternary size="small" :disabled="i === 0" title="위로" @click="move(i, -1)"><ArrowUp :size="15" /></NButton>
          <NButton quaternary size="small" :disabled="i === lines.length - 1" title="아래로" @click="move(i, 1)"><ArrowDown :size="15" /></NButton>
          <NButton quaternary size="small" title="빼기" @click="remove(i)"><X :size="15" /></NButton>
        </div>
      </section>

      <section class="pane">
        <h4>추가할 수 있는 바로가기</h4>
        <div v-for="[group, defs] in groups" :key="group" class="group">
          <div class="group-name muted small">{{ group }}</div>
          <div class="catalog">
            <button v-for="d in defs" :key="d.code" class="cat" :class="{ on: added.has(d.code) }" :disabled="added.has(d.code) || full" :title="d.description ?? d.label" @click="add(d)">
              <component :is="d.icon" :size="14" />
              <span>{{ d.label }}</span>
              <Check v-if="added.has(d.code)" :size="13" class="mark" />
              <Plus v-else :size="13" class="mark" />
            </button>
          </div>
        </div>
      </section>
    </div>

    <div class="actions">
      <NPopconfirm v-if="configured" @positive-click="reset">
        <template #trigger><NButton quaternary><template #icon><RotateCcw :size="15" /></template>기본값으로 되돌리기</NButton></template>
        학생 등록·출결 체크·월 일괄 청구·메시지 발송으로 되돌릴까요?
      </NPopconfirm>
      <NButton type="primary" :loading="saving" :disabled="!dirty && configured" @click="save">저장</NButton>
    </div>
  </NSpin>
</template>

<style scoped>
.lead {
  margin: 4px 0 14px;
  font-size: 13px;
}
.tag {
  margin-left: 6px;
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 11.5px;
  background: var(--surface-2);
  color: var(--text-2);
}
.preview {
  padding: 16px 18px;
  border-radius: 16px;
  background: var(--brand-grad);
  margin-bottom: 18px;
}
.preview-label {
  font-size: 11.5px;
  color: rgba(255, 255, 255, 0.75);
}
.quick {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 8px;
}
.chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 7px 14px;
  border-radius: 999px;
  font-size: 13px;
  font-weight: 600;
  color: #fff;
  background: rgba(255, 255, 255, 0.16);
}
.chip.primary {
  background: var(--brand);
  box-shadow: 0 6px 18px -8px rgba(0, 0, 0, 0.5);
}
.none {
  color: rgba(255, 255, 255, 0.8);
  font-size: 13px;
}
.layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  gap: 18px;
}
.pane h4 {
  margin: 0 0 10px;
  font-size: 14px;
}
.line {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 10px;
  border: 1px solid var(--border);
  border-radius: 12px;
  margin-bottom: 8px;
}
.order {
  width: 20px;
  text-align: center;
  font-weight: 700;
  color: var(--text-3);
}
.icon {
  width: 32px;
  height: 32px;
  border-radius: 10px;
  display: grid;
  place-items: center;
  color: var(--brand);
  background: color-mix(in srgb, var(--brand) 14%, transparent);
}
.grow {
  flex: 1;
  min-width: 0;
}
.small {
  font-size: 12px;
}
.group {
  margin-bottom: 12px;
}
.group-name {
  margin-bottom: 6px;
}
.catalog {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.cat {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 6px 10px;
  border-radius: 10px;
  border: 1px solid var(--border);
  background: var(--surface);
  color: inherit;
  font: inherit;
  font-size: 13px;
  cursor: pointer;
}
.cat:hover:not(:disabled) {
  border-color: var(--brand);
  color: var(--brand);
}
.cat:disabled {
  cursor: default;
  opacity: 0.55;
}
.cat.on {
  border-color: var(--brand);
}
.mark {
  color: var(--text-3);
}
.actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 14px;
}
@media (max-width: 900px) {
  .layout {
    grid-template-columns: 1fr;
  }
}
</style>

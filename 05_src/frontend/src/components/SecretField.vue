<script setup lang="ts">
import { computed, ref } from 'vue'
import { NButton, NInput } from 'naive-ui'
import { Lock, PencilLine, RotateCcw } from '@lucide/vue'
import type { MaskedSecret } from '@/api/integrations'
import { fromNow } from '@/utils/format'

/**
 * 비밀 값 입력. 저장된 값은 끝 4자리만 보여주고, [변경]을 눌러야 새 값을 입력할 수 있다.
 * v-model 값: null = 기존 값 유지, 문자열 = 새 값으로 교체
 */
const props = defineProps<{ current: MaskedSecret; placeholder?: string }>()
const model = defineModel<string | null>({ required: true })
const editing = ref(!props.current.configured)
const display = computed(() => (props.current.configured ? `••••••••••••${props.current.last4}` : '설정되지 않음'))

function startEdit() {
  editing.value = true
  model.value = ''
}
function cancel() {
  editing.value = false
  model.value = null
}
</script>

<template>
  <div class="secret">
    <template v-if="editing">
      <NInput
        :value="model ?? ''"
        type="password"
        show-password-on="click"
        :placeholder="placeholder ?? '새 값을 붙여넣으세요'"
        :input-props="{ autocomplete: 'off', spellcheck: false }"
        @update:value="(v: string) => (model = v)"
      >
        <template #prefix><Lock :size="14" /></template>
      </NInput>
      <NButton v-if="current.configured" quaternary size="small" @click="cancel"><RotateCcw :size="14" style="margin-right: 4px" />취소</NButton>
    </template>
    <template v-else>
      <div class="masked" :class="{ empty: !current.configured }">
        <Lock :size="14" />
        <code>{{ display }}</code>
        <span v-if="current.updatedAt" class="muted when">{{ fromNow(current.updatedAt) }} 변경</span>
      </div>
      <NButton secondary size="small" @click="startEdit"><PencilLine :size="14" style="margin-right: 4px" />변경</NButton>
    </template>
  </div>
</template>

<style scoped>
.secret {
  display: flex;
  gap: 8px;
  align-items: center;
}
.masked {
  flex: 1;
  display: flex;
  align-items: center;
  gap: 8px;
  height: 34px;
  padding: 0 12px;
  border-radius: 10px;
  border: 1px dashed var(--border-strong);
  background: var(--surface-2);
  color: var(--text-2);
  min-width: 0;
}
.masked.empty {
  color: var(--text-3);
}
code {
  font-size: 13px;
  letter-spacing: 0.04em;
}
.when {
  margin-left: auto;
  font-size: 11.5px;
  white-space: nowrap;
}
</style>

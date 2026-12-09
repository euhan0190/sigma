<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { NAlert, NButton, NInput, NPopconfirm, NSpin, useMessage } from 'naive-ui'
import { ArrowDown, ArrowUp, Plus, RotateCcw, Trash2 } from '@lucide/vue'
import { getAgentPresets, MAX_PRESETS, resetAgentPresets, saveAgentPresets, type AgentPreset, type AgentPresets } from '@/api/aiAgent'

/** 학원 설정 > AI 에이전트: 에이전트 화면 위에 보일 빠른 질문 버튼(이름·질문·순서) 관리 (SETTINGS_WRITE) */
const message = useMessage()
const rows = ref<AgentPreset[]>([])
const customized = ref(false)
const loading = ref(true)
const busy = ref<'save' | 'reset' | null>(null)

function apply(r: AgentPresets) {
  rows.value = r.presets.map((p) => ({ ...p }))
  customized.value = r.customized
}
onMounted(async () => {
  try {
    apply(await getAgentPresets())
  } catch (e) {
    message.error(e instanceof Error ? e.message : '빠른 질문을 불러오지 못했습니다.')
  } finally {
    loading.value = false
  }
})

function add() {
  if (rows.value.length >= MAX_PRESETS) return
  rows.value.push({ label: '', prompt: '' })
}
function move(i: number, d: -1 | 1) {
  const j = i + d
  if (j < 0 || j >= rows.value.length) return
  const list = rows.value
  ;[list[i], list[j]] = [list[j]!, list[i]!]
}
function remove(i: number) {
  rows.value.splice(i, 1)
}
async function save() {
  const list = rows.value.map((r) => ({ label: r.label.trim(), prompt: r.prompt.trim() }))
  if (list.some((r) => !r.label || !r.prompt)) {
    message.warning('버튼 이름과 질문을 모두 입력하세요.')
    return
  }
  busy.value = 'save'
  try {
    apply(await saveAgentPresets(list))
    message.success('빠른 질문을 저장했습니다.')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    busy.value = null
  }
}
async function reset() {
  busy.value = 'reset'
  try {
    apply(await resetAgentPresets())
    message.success('기본 빠른 질문으로 되돌렸습니다.')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '되돌리지 못했습니다.')
  } finally {
    busy.value = null
  }
}
</script>

<template>
  <NSpin :show="loading">
    <div class="presets">
      <NAlert type="info" :bordered="false">
        AI 에이전트 화면 위쪽에 보일 <b>빠른 질문</b> 버튼입니다. 버튼을 누르면 적어 둔 질문을 그대로 보냅니다. 최대 {{ MAX_PRESETS }}개, 버튼 이름은 20자까지.
        <span v-if="!customized"> 지금은 기본 질문을 쓰고 있습니다.</span>
      </NAlert>

      <div v-for="(r, i) in rows" :key="i" class="row">
        <span class="no">{{ i + 1 }}</span>
        <NInput v-model:value="r.label" class="label" placeholder="버튼 이름" maxlength="20" show-count />
        <NInput v-model:value="r.prompt" class="prompt" type="textarea" :autosize="{ minRows: 1, maxRows: 4 }" placeholder="보낼 질문 (예: 이번 달 중학생 출석률을 반별로 비교해 줘)" maxlength="1000" />
        <div class="tools">
          <NButton size="small" quaternary :disabled="i === 0" aria-label="위로" @click="move(i, -1)"><template #icon><ArrowUp :size="15" /></template></NButton>
          <NButton size="small" quaternary :disabled="i === rows.length - 1" aria-label="아래로" @click="move(i, 1)"><template #icon><ArrowDown :size="15" /></template></NButton>
          <NButton size="small" quaternary type="error" aria-label="삭제" @click="remove(i)"><template #icon><Trash2 :size="15" /></template></NButton>
        </div>
      </div>
      <p v-if="!rows.length" class="muted empty">빠른 질문이 없습니다. 저장하면 에이전트 화면에 빠른 질문 버튼이 보이지 않습니다.</p>

      <div class="actions">
        <NButton secondary :disabled="rows.length >= MAX_PRESETS" @click="add"><template #icon><Plus :size="15" /></template>질문 추가</NButton>
        <span class="spacer" />
        <NPopconfirm @positive-click="reset">
          <template #trigger>
            <NButton quaternary :loading="busy === 'reset'" :disabled="!customized"><template #icon><RotateCcw :size="15" /></template>기본값으로</NButton>
          </template>
          학원이 바꾼 빠른 질문을 지우고 기본 질문으로 되돌릴까요?
        </NPopconfirm>
        <NButton type="primary" :loading="busy === 'save'" @click="save">저장</NButton>
      </div>
    </div>
  </NSpin>
</template>

<style scoped>
.presets {
  display: flex;
  flex-direction: column;
  gap: 10px;
  max-width: 980px;
}
.row {
  display: flex;
  gap: 8px;
  align-items: flex-start;
}
.no {
  width: 22px;
  padding-top: 6px;
  text-align: right;
  color: var(--n-text-color-3, #7f88a3);
}
.label {
  width: 200px;
  flex: none;
}
.prompt {
  flex: 1;
}
.tools {
  display: flex;
  flex: none;
}
.actions {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 6px;
}
.spacer {
  flex: 1;
}
.empty {
  margin: 4px 0;
}
@media (max-width: 700px) {
  .row {
    flex-wrap: wrap;
  }
  .label {
    width: calc(100% - 30px);
  }
  .prompt {
    flex-basis: 100%;
  }
}
</style>

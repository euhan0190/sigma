<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { NAlert, NButton, NInput, NPopconfirm, NSpin, NTag, useMessage } from 'naive-ui'
import { FileText, RotateCcw } from '@lucide/vue'
import { getReportPrompt, MAX_REPORT_PROMPT, resetReportPrompt, saveReportPrompt, type ReportPrompt } from '@/api/aiAgent'

/** 학원 설정 > AI 에이전트: 학생 리포트 작성 지침 (시스템 프롬프트 중 리포트 부분, SETTINGS_WRITE) */
const message = useMessage()
const current = ref<ReportPrompt | null>(null)
const text = ref('')
const busy = ref<'save' | 'reset' | null>(null)
const dirty = computed(() => current.value != null && text.value.trim() !== current.value.prompt.trim())

function apply(r: ReportPrompt) {
  current.value = r
  text.value = r.prompt
}
onMounted(async () => {
  try {
    apply(await getReportPrompt())
  } catch (e) {
    message.error(e instanceof Error ? e.message : '리포트 지침을 불러오지 못했습니다.')
  }
})
async function save() {
  if (!text.value.trim()) {
    message.warning('지침을 입력하세요. 기본 지침을 쓰려면 "기본값으로"를 누르세요.')
    return
  }
  busy.value = 'save'
  try {
    apply(await saveReportPrompt(text.value.trim()))
    message.success('리포트 작성 지침을 저장했습니다. 다음 질문부터 적용됩니다.')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    busy.value = null
  }
}
async function reset() {
  busy.value = 'reset'
  try {
    apply(await resetReportPrompt())
    message.success('기본 지침으로 되돌렸습니다.')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '되돌리지 못했습니다.')
  } finally {
    busy.value = null
  }
}
</script>

<template>
  <NSpin :show="!current">
    <div class="report-prompt">
      <h3><FileText :size="16" /> 학생 리포트 작성 지침 <NTag v-if="current" size="small" :type="current.customized ? 'success' : 'default'" :bordered="false">{{ current.customized ? '학원 지침' : '기본 지침' }}</NTag></h3>
      <NAlert type="info" :bordered="false">
        학생별 리포트를 쓸 때 AI가 따르는 구성·문체·포함할 항목입니다(시스템 프롬프트). 예: 소제목 순서, 분량, 말투, 넣지 말아야 할 정보.
        답의 형식(JSON)과 "숫자는 조회 결과에만 근거" 규칙은 바뀌지 않습니다.
      </NAlert>
      <NInput v-model:value="text" type="textarea" :autosize="{ minRows: 6, maxRows: 16 }" :maxlength="MAX_REPORT_PROMPT" show-count placeholder="리포트 작성 지침" />
      <div class="actions">
        <span class="spacer" />
        <NPopconfirm @positive-click="reset">
          <template #trigger>
            <NButton quaternary :loading="busy === 'reset'" :disabled="!current?.customized"><template #icon><RotateCcw :size="15" /></template>기본값으로</NButton>
          </template>
          학원 지침을 지우고 기본 지침으로 되돌릴까요?
        </NPopconfirm>
        <NButton type="primary" :loading="busy === 'save'" :disabled="!dirty" @click="save">저장</NButton>
      </div>
    </div>
  </NSpin>
</template>

<style scoped>
.report-prompt {
  display: flex;
  flex-direction: column;
  gap: 10px;
  max-width: 980px;
}
h3 {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0;
}
.actions {
  display: flex;
  align-items: center;
  gap: 8px;
}
.spacer {
  flex: 1;
}
</style>

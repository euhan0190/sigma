import { defineStore } from 'pinia'
import { ref } from 'vue'
import { getAgentStatus, type AgentStatus } from '@/api/aiAgent'

/** AI 에이전트 사용 가능 여부 (학원 자체 LLM 키가 있을 때만). 메뉴 표시와 화면 안내에 쓴다 */
export const useAiAgentStore = defineStore('aiAgent', () => {
  const status = ref<AgentStatus | null>(null)
  const available = ref(false)

  async function load() {
    try {
      status.value = await getAgentStatus()
      available.value = status.value.available
    } catch {
      // 권한이 없거나 못 불러오면 메뉴를 숨긴다
      status.value = null
      available.value = false
    }
  }

  return { status, available, load }
})

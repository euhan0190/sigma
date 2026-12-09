import { onMounted, ref } from 'vue'
import { getAiStatus } from '@/api/aiWorksheet'

/**
 * 학원에 AI 키가 켜져 있는지 (학원 자체 키 또는 허용한 운영사 공용 키 — 서버의 keySource 기준, 한도 초과와는 무관).
 * 꺼져 있으면 AI 학습지 만들기·보내기·복사를 막는다. 화면을 열 때마다 다시 확인한다 (설정에서 키를 바꿀 수 있으므로).
 */
const aiEnabled = ref<boolean | null>(null)
const aiMessage = ref<string | null>(null)

export async function refreshAiEnabled() {
  try {
    const s = await getAiStatus()
    aiEnabled.value = s.keySource != null
    aiMessage.value = s.message
  } catch {
    aiEnabled.value = false
    aiMessage.value = null
  }
}

/** @param refresh false면 다시 확인하지 않고 마지막 값만 쓴다 */
export function useAiEnabled(refresh = true) {
  if (refresh) onMounted(refreshAiEnabled)
  return { aiEnabled, aiMessage }
}

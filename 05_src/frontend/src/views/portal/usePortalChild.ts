import { ref } from 'vue'

type Child = { id: string; name: string; grade: string; school: string; classes: string[] }

// 다자녀 학부모가 선택한 자녀를 포털 화면 사이에서 공유한다 (FR-PT-007)
const childId = ref<string | null>(null)
const children = ref<Child[]>([])

export function usePortalChild() {
  return { childId, children }
}

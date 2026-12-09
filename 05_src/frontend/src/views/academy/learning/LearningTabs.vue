<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import { useAiEnabled } from '@/composables/useAiEnabled'

/**
 * 학습 관리에서 한 메뉴로 묶은 화면 사이를 오가는 탭 (예: 과제 | AI 학습지).
 * 각 화면은 주소가 따로 있어 북마크·바로가기가 그대로 동작한다.
 */
export type LearningGroup = 'tasks' | 'grades' | 'students'
const props = defineProps<{ group: LearningGroup }>()

const GROUPS: Record<LearningGroup, { label: string; to: string }[]> = {
  tasks: [
    { label: '과제', to: '/learning/assignments' },
    { label: 'AI 학습지', to: '/learning/worksheets' },
  ],
  grades: [
    { label: '시험', to: '/learning/exams' },
    { label: '단원평가 성적표', to: '/learning/unit-scores' },
  ],
  students: [
    { label: '진도 체크', to: '/learning/progress' },
    { label: '학습 리포트', to: '/learning/report' },
  ],
}
const route = useRoute()
// AI 키가 꺼진 학원은 'AI 학습지' 탭에 꺼짐 표시
const { aiEnabled } = useAiEnabled(props.group === 'tasks')
const items = computed(() => GROUPS[props.group])
const isActive = (to: string) => route.path === to || route.path.startsWith(`${to}/`)
</script>

<template>
  <nav class="learning-tabs rise" aria-label="화면 전환">
    <RouterLink v-for="t in items" :key="t.to" :to="t.to" :class="{ active: isActive(t.to) }" :aria-current="isActive(t.to) ? 'page' : undefined">{{ t.label }}<small v-if="t.to === '/learning/worksheets' && aiEnabled === false" class="off">꺼짐</small></RouterLink>
  </nav>
</template>

<style scoped>
/* 화면 전환은 밑줄 탭, 화면 안의 필터(진행 중·마감 등)는 둥근 버튼으로 구분한다 */
.learning-tabs {
  display: flex;
  gap: 4px;
  border-bottom: 1px solid var(--border);
  margin: -6px 0 18px;
}
.learning-tabs a {
  color: var(--text-2);
  text-decoration: none;
  padding: 9px 14px;
  font-size: 15px;
  font-weight: 600;
  border-bottom: 2px solid transparent;
  margin-bottom: -1px;
}
.learning-tabs a:hover {
  color: var(--text-1);
}
.off {
  margin-left: 6px;
  padding: 1px 6px;
  border-radius: 6px;
  font-size: 11px;
  font-weight: 600;
  background: var(--surface-2);
  color: var(--text-2);
}
.learning-tabs a.active {
  color: var(--brand);
  border-bottom-color: var(--brand);
}
</style>

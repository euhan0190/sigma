<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { NTabPane, NTabs } from 'naive-ui'
import PageHeader from '@/components/PageHeader.vue'
import ClassListView from './ClassListView.vue'
import CourseSettingsView from './CourseSettingsView.vue'

/** 반 관리: 반 목록과 과목·강의실을 한 메뉴에서 탭으로 관리한다 (탭은 ?tab=courses 로 바로 열 수 있다) */
const route = useRoute()
const router = useRouter()
const tab = computed({
  get: () => (route.query.tab === 'courses' ? 'courses' : 'classes'),
  set: (v: string) => router.replace({ query: { ...route.query, tab: v === 'classes' ? undefined : v } }),
})
</script>

<template>
  <div class="page">
    <PageHeader title="반 관리" description="반과 담당 강사·시간표·수강생, 반에 쓰는 과목·과정·강의실을 함께 관리합니다." />
    <NTabs v-model:value="tab" type="segment" animated class="top-tabs rise">
      <NTabPane name="classes" tab="반">
        <ClassListView embedded />
      </NTabPane>
      <NTabPane name="courses" tab="과목·강의실">
        <CourseSettingsView embedded />
      </NTabPane>
    </NTabs>
  </div>
</template>

<style scoped>
.top-tabs :deep(.n-tabs-nav) {
  max-width: 360px;
  margin-bottom: 16px;
}
</style>

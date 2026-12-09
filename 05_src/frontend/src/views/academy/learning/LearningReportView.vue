<script setup lang="ts">
import { useRoute } from 'vue-router'
import { NEmpty } from 'naive-ui'
import PageHeader from '@/components/PageHeader.vue'
import { isReal } from '@/api/client'
import StudentStudyReport from '@/views/academy/reports/StudentStudyReport.vue'
import LearningTabs from './LearningTabs.vue'

/** 학생별 학습 현황 > 학습 리포트: 통계·리포트의 '학생 학습'과 같은 화면. ?studentId= 로 바로 연다 */
const route = useRoute()
const initial = typeof route.query.studentId === 'string' ? route.query.studentId : null
const REAL = isReal('learning')
</script>

<template>
  <div class="page">
    <PageHeader title="학생별 학습 현황" description="학생 한 명의 진도·학습 기록·출결·단원평가를 기간별로 모아 봅니다. 인쇄하거나 보호자에게 문자로 보낼 수 있습니다." />
    <LearningTabs group="students" />
    <StudentStudyReport v-if="REAL" :initial-student-id="initial" />
    <NEmpty v-else class="card" style="padding: 40px 0" description="학습 리포트는 학습 관리 데이터가 연결된 학원에서 쓸 수 있습니다." />
  </div>
</template>

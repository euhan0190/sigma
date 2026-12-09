<script setup lang="ts">
import FeaturePage from '../components/FeaturePage.vue'
import { attendanceGuides } from '../content/attendance'
import { href } from '../lib/site'
</script>

<template>
  <FeaturePage
    eyebrow="출결·등하원"
    title="번호만 누르면<br /><span class='grad-text'>등원·하원이 기록됩니다</span>"
    lead="학원 입구 태블릿의 출결 등록 앱, 실시간 등하원 현황, 수업별 출결 체크와 출결 통계까지. 결석과 등하원은 보호자에게 자동으로 알립니다."
    hero-shot="checkin"
    hero-kind="tablet"
    :guides="attendanceGuides"
    :docs-href="href('docs.html?doc=06-attendance')"
  />
</template>

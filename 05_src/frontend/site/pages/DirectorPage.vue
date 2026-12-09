<script setup lang="ts">
import FeaturePage from '../components/FeaturePage.vue'
import { directorGuides } from '../content/director'
import { href } from '../lib/site'
</script>

<template>
  <FeaturePage
    eyebrow="원장·직원용 학원관리"
    title="학원 운영의 처음부터 끝까지<br /><span class='grad-text'>한 화면에서 이어집니다</span>"
    lead="대시보드, 학생, 상담·입학, 수업, 출결, 학습(AI), 수납, 소통, 직원, 통계, 설정까지 — 실제 화면과 함께 각 메뉴의 구성과 사용 순서를 소개합니다."
    hero-shot="dashboard"
    :guides="directorGuides"
    :docs-href="href('docs.html')"
  />
</template>

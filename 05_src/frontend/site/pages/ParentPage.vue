<script setup lang="ts">
import FeaturePage from '../components/FeaturePage.vue'
import { parentGuides } from '../content/parent'
import { href } from '../lib/site'
</script>

<template>
  <FeaturePage
    eyebrow="학부모 앱(포털)"
    title="아이의 학원 생활을<br /><span class='grad-text'>휴대폰 하나로</span>"
    lead="설치 없이 초대 링크로 가입합니다. 홈·시간표·출결·학습지·수납·소통 탭(학원이 열면 클리닉 신청 탭도)과 상단 알림으로 수업, 출결, 학습지, 수강료, 선생님 답변을 바로 확인합니다."
    hero-shot="portal-home"
    hero-kind="phone"
    hero-shot2="portal-attendance"
    :guides="parentGuides"
    :docs-href="href('docs.html?doc=13-parent-portal')"
  />
</template>

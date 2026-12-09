<script setup lang="ts">
import { computed, watch } from 'vue'
import { RouterView, useRoute } from 'vue-router'
import { NConfigProvider, NDialogProvider, NGlobalStyle, NLoadingBarProvider, NMessageProvider, NNotificationProvider, darkTheme, dateKoKR, koKR } from 'naive-ui'
import { themeAreaOf, useAppStore } from '@/stores/app'
import { naiveOverrides, withUi } from '@/theme/naive'
import { useUiStore } from '@/stores/ui'

const app = useAppStore()
// 화면 영역(백오피스·학부모 포털·출결 등록)마다 따로 정한 주/야 설정을 적용한다
const route = useRoute()
watch(
  () => route.path,
  (path) => app.setThemeArea(themeAreaOf(path)),
  { immediate: true },
)
const theme = computed(() => (app.isDark ? darkTheme : null))
// 학원 설정 > UI 관리의 색상 테마·모서리·밀도 (학원 백오피스 화면에서만)
const ui = useUiStore()
const overrides = computed(() => withUi(naiveOverrides(app.theme), app.theme, ui.active ? ui.current : null))
</script>

<template>
  <NConfigProvider :theme="theme" :theme-overrides="overrides" :locale="koKR" :date-locale="dateKoKR">
    <NGlobalStyle />
    <NLoadingBarProvider>
      <NDialogProvider>
        <NNotificationProvider>
          <NMessageProvider>
            <RouterView />
          </NMessageProvider>
        </NNotificationProvider>
      </NDialogProvider>
    </NLoadingBarProvider>
  </NConfigProvider>
</template>

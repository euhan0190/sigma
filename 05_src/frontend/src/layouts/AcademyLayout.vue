<script setup lang="ts">
import { computed, onMounted, onUnmounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { NProgress } from 'naive-ui'
import AppShell from './AppShell.vue'
import { useUiStore } from '@/stores/ui'
import { useAiAgentStore } from '@/stores/aiAgent'
import { academy, db } from '@/api/mock/db'
import { REAL_AUTH } from '@/api/client'
import { useAppStore } from '@/stores/app'
import { dayjs } from '@/utils/format'
import { loadCodes } from '@/api/codes'
const app = useAppStore()
const tenantName = computed(() => (REAL_AUTH ? app.me?.tenant?.name ?? '' : `${academy.name} · ${academy.branch}`))
const userName = computed(() => (REAL_AUTH ? app.me?.member?.displayName ?? app.me?.name ?? '' : academy.owner))
const ROLE: Record<string, string> = { OWNER: '원장', MANAGER: '실장', STAFF: '행정', TEACHER: '강사' }

const enrolled = computed(() => db.students.filter((s) => s.status === 'ENROLLED').length)
const limit = 200

// 학년·상태 등 공통코드 (학원 설정 > 공통코드)
onMounted(loadCodes)

// 학원 설정 > UI 관리: 메뉴 배치·표시·이름·테마. 백오피스를 떠나면(포털·운영 콘솔) 원래 모습으로
const ui = useUiStore()
const route = useRoute()
const router = useRouter()
ui.active = true
// AI 에이전트 메뉴는 학원 자체 LLM 키가 있을 때만 (학원 설정 > AI 연동)
const aiAgent = useAiAgentStore()
onMounted(aiAgent.load)
const menu = computed(() => (aiAgent.available ? ui.menu : ui.menu.filter((n) => n.id !== 'M-AC-12')))
onUnmounted(() => (ui.active = false))
onMounted(async () => {
  await ui.load()
  // 로그인 직후 한 번만 시작 화면으로 (LoginView가 표시를 남긴다)
  let fresh = false
  try {
    fresh = sessionStorage.getItem('sigma.afterLogin') === '1'
    sessionStorage.removeItem('sigma.afterLogin')
  } catch {
    /* 무시 */
  }
  const start = ui.current.startPage
  if (fresh && start && start !== '/dashboard' && route.path === '/dashboard') router.replace(start)
})
</script>

<template>
  <AppShell :menu="menu" :layout="ui.current.layout" :brand-sub="tenantName" :user-name="userName" :user-role="REAL_AUTH ? ROLE[app.me?.member?.roleCode ?? ''] ?? '' : '원장'">
    <template #sider-foot>
      <div v-if="REAL_AUTH" class="plan">
        <div class="between">
          <span class="plan-name">{{ app.me?.tenant?.planCode ?? '' }} 플랜</span>
          <RouterLink to="/settings/subscription" class="up">구독</RouterLink>
        </div>
        <div v-if="app.me?.tenant?.status === 'TRIAL' && app.me?.tenant?.trialEndsAt" class="muted usage">체험 기간 {{ dayjs(app.me.tenant.trialEndsAt).format('M월 D일') }}까지</div>
        <div v-else class="muted usage">{{ app.me?.tenant?.status }}</div>
      </div>
      <div v-else class="plan">
        <div class="between">
          <span class="plan-name">Standard 플랜</span>
          <RouterLink to="/settings/subscription" class="up">업그레이드</RouterLink>
        </div>
        <div class="muted usage">재원생 {{ enrolled }} / {{ limit }}명</div>
        <NProgress type="line" :percentage="Math.round((enrolled / limit) * 100)" :show-indicator="false" :height="6" border-radius="6px" />
        <div class="muted usage">메시지 포인트 {{ db.messagePoints.toLocaleString('ko-KR') }}P</div>
      </div>
    </template>
  </AppShell>
</template>

<style scoped>
.plan {
  border: 1px solid var(--border);
  border-radius: 14px;
  padding: 14px;
  background: linear-gradient(135deg, rgba(124, 116, 255, 0.14), rgba(34, 211, 238, 0.06));
}
.plan-name {
  font-weight: 700;
  font-size: 13px;
}
.up {
  font-size: 12px;
  font-weight: 700;
  color: var(--brand);
}
.usage {
  font-size: 11.5px;
  margin: 6px 0;
}
</style>

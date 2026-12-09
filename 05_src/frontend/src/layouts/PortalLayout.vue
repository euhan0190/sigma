<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { RouterLink, RouterView, useRoute, useRouter } from 'vue-router'
import { Armchair, CalendarCheck, CalendarDays, House, Megaphone, Moon, NotebookPen, Sun, Wallet } from '@lucide/vue'
import { getPortalPreview, getPortalProfile, listChildren, setPortalPreview } from '@/api/portal'
import { getPortalWorksheetFeature } from '@/api/portalWorksheet'
import { getPortalClinic } from '@/api/clinic'
import { logout as apiLogout } from '@/api/auth'
import { REAL_AUTH, isReal } from '@/api/client'
import { useAppStore } from '@/stores/app'
import ChangePasswordDialog from '@/components/ChangePasswordDialog.vue'
import PortalNotificationBell from '@/components/PortalNotificationBell.vue'
import { usePortalChild } from '@/views/portal/usePortalChild'

const route = useRoute()
const router = useRouter()
const app = useAppStore()
const guardian = ref({ name: '', academy: '' })
onMounted(async () => {
  guardian.value = await getPortalProfile().catch(() => ({ name: '', academy: '' }))
})
// 알림 링크의 ?child= 로 자녀를 바꾼다 (다자녀 보호자)
const { childId } = usePortalChild()
watch(
  () => route.query.child,
  (child) => {
    if (typeof child === 'string' && child) childId.value = child
  },
  { immediate: true },
)
// 보호자 계정은 로그아웃, 시연용(학원 직원)은 백오피스로 돌아간다
const portalUser = REAL_AUTH && app.session?.area === 'portal'
// 학원 직원의 학부모 화면 미리보기 (읽기 전용)
const preview = getPortalPreview()
function exitPreview() {
  setPortalPreview(null)
  router.push('/dashboard')
}
const passwordDialog = ref(false)
async function signOut() {
  await apiLogout().catch(() => undefined)
  app.logout()
  router.push('/login')
}
/** 하위 화면(예: 학습지 풀기)에서도 해당 탭을 켠다 */
const isActive = (to: string) => route.path === to || (to !== '/portal' && route.path.startsWith(`${to}/`))
// 학습지(AI) 탭: 학원에 AI 키가 켜져 있을 때만 보인다. 확인 전에는 숨겨 깜빡임을 막는다
const worksheetsOn = ref(false)
const clinicOn = ref(false)
async function checkWorksheets(id: string | null) {
  if (!id) {
    const { children } = usePortalChild()
    if (!children.value.length) children.value = await listChildren().catch(() => [])
    id = children.value[0]?.id ?? null
  }
  worksheetsOn.value = id ? (await getPortalWorksheetFeature(id).catch(() => ({ enabled: false }))).enabled : false
  // 클리닉 탭: 학원이 포털 신청을 열었을 때만 (실제 API에서만)
  clinicOn.value = !!id && isReal('portal') && (await getPortalClinic(id).catch(() => ({ open: false }))).open
}
watch(childId, checkWorksheets, { immediate: true })
const allTabs = [
  { to: '/portal', label: '홈', icon: House },
  { to: '/portal/timetable', label: '시간표', icon: CalendarDays },
  { to: '/portal/attendance', label: '출결', icon: CalendarCheck },
  { to: '/portal/clinic', label: '클리닉', icon: Armchair },
  { to: '/portal/worksheets', label: '학습지', icon: NotebookPen },
  { to: '/portal/invoices', label: '수납', icon: Wallet },
  { to: '/portal/notices', label: '소통', icon: Megaphone },
]
const tabs = computed(() => allTabs.filter((t) => (t.to !== '/portal/worksheets' || worksheetsOn.value) && (t.to !== '/portal/clinic' || clinicOn.value || route.path === '/portal/clinic')))
</script>

<template>
  <div class="portal">
    <header class="p-head">
      <div class="p-head-in">
        <div class="who">
          <div class="academy">{{ guardian.academy }}</div>
          <div class="hello">{{ guardian.name }} 보호자님</div>
        </div>
        <!-- PC: 머리글 안 가로 메뉴 (휴대폰은 아래 탭) -->
        <nav class="top-nav" aria-label="포털 메뉴">
          <RouterLink v-for="t in tabs" :key="t.to" :to="t.to" class="top-tab" :class="{ active: isActive(t.to) }">
            <component :is="t.icon" :size="16" />
            <span>{{ t.label }}</span>
          </RouterLink>
        </nav>
        <div class="actions">
          <PortalNotificationBell />
          <!-- 주/야: 학부모 포털만 따로 저장 (백오피스·출결 등록과 별개) -->
          <button type="button" class="mode" :aria-label="app.isDark ? '주간 모드로' : '야간 모드로'" :title="app.isDark ? '주간 모드로' : '야간 모드로'" @click="app.toggleTheme()">
            <component :is="app.isDark ? Sun : Moon" :size="16" />
          </button>
          <button v-if="portalUser" type="button" class="back" @click="passwordDialog = true">비밀번호 변경</button>
          <button v-if="portalUser" type="button" class="back" @click="signOut">로그아웃</button>
          <button v-else-if="preview" type="button" class="back" @click="exitPreview">미리보기 종료</button>
          <RouterLink v-else to="/dashboard" class="back">백오피스로</RouterLink>
        </div>
      </div>
    </header>
    <div v-if="preview && !portalUser" class="preview-bar">미리보기 · {{ preview.studentName }} 학생 보호자 화면 (읽기 전용)</div>
    <main class="p-body">
      <RouterView />
    </main>
    <nav class="tabbar" aria-label="포털 메뉴">
      <RouterLink v-for="t in tabs" :key="t.to" :to="t.to" class="tab" :class="{ active: isActive(t.to) }">
        <component :is="t.icon" :size="20" />
        <span>{{ t.label }}</span>
      </RouterLink>
    </nav>
    <ChangePasswordDialog v-if="portalUser" v-model:show="passwordDialog" />
  </div>
</template>

<style scoped>
/* 휴대폰: 위 머리글 + 아래 탭. PC(768px 이상): 머리글 안 가로 메뉴 + 넓은 본문 */
.portal {
  min-height: 100vh;
  display: flex;
  flex-direction: column;
  background:
    radial-gradient(circle at 20% 0%, rgba(124, 116, 255, 0.14), transparent 40%),
    radial-gradient(circle at 90% 100%, rgba(34, 211, 238, 0.1), transparent 40%),
    var(--page);
}
.p-head {
  position: sticky;
  top: 0;
  z-index: 10;
  background: var(--brand-grad);
  color: #fff;
}
.p-head-in {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 18px 16px 14px;
  max-width: 1100px;
  margin: 0 auto;
}
.who {
  min-width: 0;
}
.academy {
  font-size: 12px;
  opacity: 0.85;
}
.hello {
  font-size: 18px;
  font-weight: 800;
}
.top-nav {
  display: none;
}
.actions {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 6px;
}
.preview-bar {
  padding: 6px 14px;
  font-size: 12px;
  font-weight: 600;
  text-align: center;
  color: #5b4300;
  background: #fde68a;
}
.mode {
  width: 30px;
  height: 30px;
  border: 0;
  border-radius: 50%;
  display: grid;
  place-items: center;
  color: inherit;
  background: rgba(255, 255, 255, 0.2);
  cursor: pointer;
}
.back {
  border: 0;
  color: inherit;
  font: inherit;
  cursor: pointer;
  font-size: 11.5px;
  padding: 5px 10px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.2);
  white-space: nowrap;
}
.p-body {
  flex: 1;
  width: 100%;
  max-width: 1100px;
  margin: 0 auto;
  padding: 16px 16px 84px;
}
.tabbar {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  z-index: 10;
  display: grid;
  /* 탭 수가 학원 설정(학습지·클리닉)에 따라 바뀐다 */
  grid-auto-flow: column;
  grid-auto-columns: 1fr;
  border-top: 1px solid var(--border);
  background: var(--surface);
  padding: 6px 4px calc(10px + env(safe-area-inset-bottom));
}
.tab {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 3px;
  font-size: 11px;
  color: var(--text-3);
  padding: 6px 0;
}
.tab.active {
  color: var(--brand);
  font-weight: 700;
}

@media (min-width: 768px) {
  .p-head-in {
    padding: 14px 24px;
    gap: 24px;
  }
  .hello {
    font-size: 16px;
  }
  .top-nav {
    display: flex;
    gap: 4px;
  }
  .top-tab {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    padding: 8px 14px;
    border-radius: 999px;
    font-size: 14px;
    font-weight: 600;
    color: rgba(255, 255, 255, 0.82);
  }
  .top-tab:hover {
    background: rgba(255, 255, 255, 0.14);
  }
  .top-tab.active {
    color: #fff;
    background: rgba(255, 255, 255, 0.24);
  }
  .p-body {
    padding: 28px 24px 48px;
  }
  .tabbar {
    display: none;
  }
}
</style>

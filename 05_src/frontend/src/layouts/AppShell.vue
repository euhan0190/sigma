<script setup lang="ts">
import logo from '@/assets/logo.svg'
import { computed, h, onBeforeUnmount, onMounted, ref, watch, type VNodeChild } from 'vue'
import { RouterLink, RouterView, useRoute, useRouter } from 'vue-router'
import { NButton, NDrawer, NDrawerContent, NDropdown, NInput, NLayout, NLayoutSider, NMenu, NTooltip, type MenuOption } from 'naive-ui'
import NotificationBell from '@/components/NotificationBell.vue'
import PortalAccessDialog from '@/components/PortalAccessDialog.vue'
import ChangePasswordDialog from '@/components/ChangePasswordDialog.vue'
import TwoFactorDialog from '@/components/TwoFactorDialog.vue'
import { ClipboardCheck, Eye, KeyRound, LogOut, Menu, Moon, Search, ShieldCheck, Sun, Smartphone, Crown, School } from '@lucide/vue'
import type { MenuNode } from '@/router/menus'
import type { MenuLayout } from '@/api/uiSettings'
import { useAppStore } from '@/stores/app'
import { isReal, REAL_AUTH } from '@/api/client'
import { logout as apiLogout } from '@/api/auth'
import { getParentRequestSummary, onSummaryChanged } from '@/api/parentRequests'
import { getInquirySummary, onInquiryChanged } from '@/api/inquiryAdmin'

/** layout: 메뉴 배치 (학원 설정 > UI 관리). 휴대폰 폭에서는 늘 서랍 메뉴 */
const props = defineProps<{ menu: MenuNode[]; brandSub: string; userName: string; userRole: string; layout?: MenuLayout }>()

const app = useAppStore()
const route = useRoute()
const router = useRouter()
const mobile = ref(false)
const drawer = ref(false)

function check() {
  mobile.value = window.innerWidth < 900
}
onMounted(() => {
  check()
  window.addEventListener('resize', check)
})
onBeforeUnmount(() => window.removeEventListener('resize', check))

// 메뉴 배지: 답변 대기 중인 학부모 요청사항 수 (1분마다, 화면에서 답변·상태를 바꾸면 바로 갱신)
const pendingRequests = ref(0)
const requestBadgeEnabled = computed(() => app.session?.area !== 'portal' && !app.me?.operatorRole && app.can('CONSULT_READ'))
async function loadRequestBadge() {
  if (!requestBadgeEnabled.value) return
  try {
    pendingRequests.value = (await getParentRequestSummary()).requested
  } catch {
    // 배지를 못 불러와도 메뉴 사용에는 지장이 없다
  }
}
// 운영 콘솔 메뉴 배지: 처리할 고객 문의 수 (안 읽은 채팅 + 새 메일 문의 + 답변 대기 게시글, 30초마다)
const pendingInquiries = ref(0)
const inquiryBadgeEnabled = computed(() => app.session?.area === 'platform')
async function loadInquiryBadge() {
  if (!inquiryBadgeEnabled.value) return
  try {
    const s = await getInquirySummary()
    pendingInquiries.value = s.unreadChats + s.newInquiries + s.unansweredPosts
  } catch {
    // 배지를 못 불러와도 메뉴 사용에는 지장이 없다
  }
}
let badgeTimer = 0
let inquiryTimer = 0
let offSummary: (() => void) | null = null
let offInquiry: (() => void) | null = null
onMounted(() => {
  void loadRequestBadge()
  badgeTimer = window.setInterval(loadRequestBadge, 60_000)
  offSummary = onSummaryChanged(() => void loadRequestBadge())
  void loadInquiryBadge()
  inquiryTimer = window.setInterval(loadInquiryBadge, 30_000)
  offInquiry = onInquiryChanged(() => void loadInquiryBadge())
})
onBeforeUnmount(() => {
  window.clearInterval(badgeTimer)
  window.clearInterval(inquiryTimer)
  offSummary?.()
  offInquiry?.()
})
const MENU_BADGES: Record<string, () => number> = { '/requests': () => pendingRequests.value, '/platform/inquiries': () => pendingInquiries.value }
const badgeOf = (node: MenuNode): number =>
  node.to ? (MENU_BADGES[node.to]?.() ?? 0) : (node.children ?? []).reduce((sum, c) => sum + badgeOf(c), 0)
function withBadge(node: MenuNode, content: VNodeChild) {
  const count = badgeOf(node)
  return count > 0 ? h('span', { class: 'menu-label' }, [content, h('span', { class: 'menu-badge', 'aria-label': `처리 대기 ${count}건` }, count > 99 ? '99+' : String(count))]) : content
}

function toOption(node: MenuNode): MenuOption {
  return {
    key: node.to ?? node.id,
    label: node.to ? () => withBadge(node, h(RouterLink, { to: node.to! }, { default: () => node.label })) : () => withBadge(node, node.label),
    icon: node.icon ? () => h(node.icon!, { size: 18 }) : undefined,
    children: node.children ? childOptions(node.id, node.children) : undefined,
  }
}
/** 하위 메뉴: section 이 같은 항목이 이어지면 묶음 제목(그룹)으로 감싼다 (예: 회계 관리 > 수납 · 경비) */
function childOptions(parentId: string, children: MenuNode[]): MenuOption[] {
  const out: MenuOption[] = []
  for (const c of children) {
    const last = out[out.length - 1]
    if (c.section && last?.type === 'group' && last.key === `${parentId}:${c.section}`) {
      last.children!.push(toOption(c))
    } else if (c.section) {
      out.push({ type: 'group', key: `${parentId}:${c.section}`, label: c.section, children: [toOption(c)] })
    } else {
      out.push(toOption(c))
    }
  }
  return out
}
/** 메뉴 검색어 (공백·대소문자 무시). 상위 메뉴가 일치하면 하위 전체, 아니면 일치하는 하위만 남긴다 */
const menuQuery = ref('')
const norm = (s: string) => s.replace(/\s+/g, '').toLowerCase()
const filteredMenu = computed<MenuNode[]>(() => {
  const q = norm(menuQuery.value)
  if (!q) return props.menu
  return props.menu.flatMap((n) => {
    if (norm(n.label).includes(q)) return [n]
    const children = n.children?.filter((c) => norm(c.label).includes(q))
    return children?.length ? [{ ...n, children }] : []
  })
})
const options = computed(() => filteredMenu.value.map(toOption))
/** Enter: 첫 번째 일치 메뉴로 이동 */
function goFirstMatch() {
  const first = filteredMenu.value.flatMap((n) => (n.to ? [n] : (n.children ?? [])))[0]
  if (!first?.to) return
  router.push(first.to)
  menuQuery.value = ''
  drawer.value = false
}

/** 현재 경로에 가장 길게 일치하는 메뉴를 활성으로 표시 (메뉴의 also 주소 포함) */
const activeKey = computed(() => {
  const all = props.menu.flatMap((n) => [n, ...(n.children ?? [])]).flatMap((n) => (n.to ? [n.to, ...(n.also ?? [])].map((path) => ({ key: n.to!, path })) : []))
  return all.filter((n) => route.path === n.path || route.path.startsWith(`${n.path}/`)).sort((a, b) => b.path.length - a.path.length)[0]?.key ?? null
})
const expanded = ref<string[]>(props.menu.filter((n) => n.children?.some((c) => [c.to!, ...(c.also ?? [])].some((p) => route.path.startsWith(p)))).map((n) => n.id))
/** 검색 중에는 결과 그룹을 모두 펼침 */
const expandedKeys = computed(() => (menuQuery.value.trim() ? filteredMenu.value.filter((n) => n.children).map((n) => n.id) : expanded.value))
// 링크·바로가기로 다른 메뉴 화면에 오면 그 메뉴 그룹을 펼친다
watch(activeKey, (key) => {
  const group = props.menu.find((n) => n.children?.some((c) => c.to === key))
  if (group && !expanded.value.includes(group.id)) expanded.value = [...expanded.value, group.id]
})
/** 지금 배치: SIDE(좌측) · TOP(상단) · MIXED(상단 큰 메뉴 + 좌측 하위 메뉴) · MOBILE(서랍) */
const mode = computed(() => (mobile.value ? 'MOBILE' : (props.layout ?? 'SIDE')))
/** 지금 화면이 속한 상위 메뉴 */
const activeGroup = computed(() => props.menu.find((n) => n.to === activeKey.value || n.children?.some((c) => c.to === activeKey.value)) ?? null)
// 상단+좌측: 위에는 상위 메뉴만, 왼쪽에는 그 하위 메뉴
const groupTopOptions = computed<MenuOption[]>(() =>
  props.menu.map((n) => ({ key: n.id, label: () => withBadge(n, n.label), icon: n.icon ? () => h(n.icon!, { size: 17 }) : undefined })),
)
const groupOptions = computed(() => (activeGroup.value?.children ? childOptions(activeGroup.value.id, activeGroup.value.children) : []))
function goGroup(id: string) {
  const n = props.menu.find((x) => x.id === id)
  const to = n?.to ?? n?.children?.[0]?.to
  if (to) router.push(to)
}
function onExpand(keys: string[]) {
  if (!menuQuery.value.trim()) expanded.value = keys
}

const userMenu = [
  { label: '학원 백오피스', key: '/dashboard', icon: () => h(School, { size: 16 }) },
  { label: '학부모 포털 (모바일)', key: '/portal', icon: () => h(Smartphone, { size: 16 }) },
  { label: '출결 등록 (모바일)', key: '/checkin', icon: () => h(ClipboardCheck, { size: 16 }) },
  { label: '플랫폼 운영 콘솔', key: '/platform', icon: () => h(Crown, { size: 16 }) },
  { type: 'divider', key: 'd' },
  { label: '비밀번호 변경', key: 'password', icon: () => h(KeyRound, { size: 16 }) },
  { label: '2단계 인증 (OTP)', key: 'mfa', icon: () => h(ShieldCheck, { size: 16 }) },
  { label: '로그아웃', key: 'logout', icon: () => h(LogOut, { size: 16 }) },
]
const portalDialog = ref(false)
const passwordDialog = ref(false)
const mfaDialog = ref(false)
async function onUser(key: string) {
  if (key === 'password') {
    passwordDialog.value = true
  } else if (key === 'mfa') {
    mfaDialog.value = true
  } else if (key === 'logout') {
    if (REAL_AUTH) await apiLogout().catch(() => undefined)
    app.logout()
    router.push('/login')
  } else if (key === '/portal' && REAL_AUTH) {
    // 직원 계정에는 연결된 자녀가 없으므로: 학부모 접속 주소 안내 + 학생을 골라 학부모 화면 미리보기
    portalDialog.value = true
  } else router.push(key)
}

/** 실제 API와 연결된 화면 (그 밖의 화면은 실제 인증 모드에서 '미리보기' 표시) */
const REAL_ROUTES = [
  ...(isReal('students') ? ['/students', '/billing/tuition'] : []),
  ...(isReal('messaging') ? ['/messages/send', '/messages/history'] : []),
  ...(isReal('integrations') ? ['/platform/integrations'] : []),
  ...(isReal('attendance') ? ['/attendance/checkins', '/settings/attendance'] : []),
  ...(isReal('codes') ? ['/settings/codes'] : []),
  ...(isReal('classes') ? ['/classes', '/student-schedules', '/timetable', '/schedule', '/clinic', '/courses', '/attendance'] : []),
  ...(isReal('staff') ? ['/staff'] : []),
  ...(isReal('consult') ? ['/consultations', '/requests'] : []),
  ...(isReal('learning') ? ['/learning'] : []),
  ...(isReal('notices') ? ['/notices'] : []),
  ...(isReal('reports') ? ['/reports', '/ai-agent'] : []),
  ...(isReal('settings') ? ['/settings/subscription', '/settings/ui'] : []),
  ...(isReal('platform') ? ['/platform'] : []),
  ...(isReal('billing') ? ['/dashboard', '/billing', '/accounting'] : []),
]
// 학원 정보·알림 설정 화면은 탭마다 실제 API 여부가 다르다
const realTab = computed(
  () =>
    (route.path === '/settings' &&
      ((isReal('dashboard') && route.query.tab === 'shortcuts') ||
        (isReal('billing') && route.query.tab === 'payssam') ||
        (isReal('settings') && route.query.tab === 'ai') ||
        (isReal('reports') && route.query.tab === 'ai-agent') ||
        // 학원 정보 탭 (탭 지정이 없으면 학원 정보)
        (isReal('settings') && (!route.query.tab || route.query.tab === 'info')))) ||
    (route.path === '/settings/notifications' &&
      ((isReal('attendance') && route.query.tab === 'checkin') ||
        (isReal('billing') && route.query.tab === 'billing-messages') ||
        (isReal('messaging') && route.query.tab === 'sms-device') ||
        // 자동 알림 탭 (탭 지정이 없으면 자동 알림)
        (isReal('settings') && (!route.query.tab || route.query.tab === 'noti')))),
)
const preview = computed(() => REAL_AUTH && !realTab.value && !REAL_ROUTES.some((p) => route.path === p || route.path.startsWith(`${p}/`)))
const userMenuShown = computed(() => (REAL_AUTH ? userMenu.filter((m) => m.key === 'logout' || m.key === 'password' || m.type === 'divider' || (app.me?.operatorRole ? m.key === '/platform' : m.key !== '/platform')) : userMenu))

const keyword = ref('')
function search() {
  const q = keyword.value.trim()
  if (!q) return
  router.push({ path: '/students', query: { q } })
  // 검색은 학생 목록 검색창으로 넘기고 상단 검색창은 비운다 (지운 뒤에도 남아 있지 않게)
  keyword.value = ''
}
</script>

<template>
  <div class="app-aurora" aria-hidden="true" />
  <NLayout has-sider class="shell" :class="`layout-${mode.toLowerCase()}`">
    <NLayoutSider
      v-if="mode === 'SIDE'"
      bordered
      collapse-mode="width"
      :collapsed-width="72"
      :width="248"
      :collapsed="app.collapsed"
      show-trigger="bar"
      class="sider"
      :native-scrollbar="false"
      @collapse="app.collapsed = true"
      @expand="app.collapsed = false"
    >
      <RouterLink to="/dashboard" class="brand">
        <img :src="logo" alt="" width="34" height="34" />
        <div v-if="!app.collapsed" class="brand-text">
          <strong>Sigma</strong>
          <span>{{ brandSub }}</span>
        </div>
      </RouterLink>
      <div v-if="!app.collapsed" class="menu-search">
        <NInput v-model:value="menuQuery" size="small" placeholder="메뉴 검색" clearable @keyup.enter="goFirstMatch" @keyup.esc="menuQuery = ''">
          <template #prefix><Search :size="14" /></template>
        </NInput>
      </div>
      <NMenu
        :value="activeKey"
        :options="options"
        :collapsed="app.collapsed"
        :collapsed-width="72"
        :collapsed-icon-size="20"
        :indent="18"
        :expanded-keys="expandedKeys"
        @update:expanded-keys="onExpand"
      />
      <p v-if="!app.collapsed && !filteredMenu.length" class="menu-empty">일치하는 메뉴가 없습니다.</p>
      <div v-if="!app.collapsed" class="sider-foot">
        <slot name="sider-foot" />
      </div>
    </NLayoutSider>

    <!-- 상단+좌측: 고른 상위 메뉴의 하위 메뉴만 -->
    <NLayoutSider v-else-if="mode === 'MIXED' && groupOptions.length" bordered :width="220" class="sider" :native-scrollbar="false">
      <div class="sub-title">
        <component :is="activeGroup?.icon" v-if="activeGroup?.icon" :size="16" />
        {{ activeGroup?.label }}
      </div>
      <NMenu :value="activeKey" :options="groupOptions" :indent="18" />
      <div class="sider-foot">
        <slot name="sider-foot" />
      </div>
    </NLayoutSider>

    <NDrawer v-model:show="drawer" placement="left" :width="270">
      <NDrawerContent body-content-style="padding: 8px 0">
        <RouterLink to="/dashboard" class="brand" @click="drawer = false"><img :src="logo" alt="" width="30" height="30" /><div class="brand-text"><strong>Sigma</strong><span>{{ brandSub }}</span></div></RouterLink>
        <div class="menu-search">
          <NInput v-model:value="menuQuery" size="small" placeholder="메뉴 검색" clearable @keyup.enter="goFirstMatch" @keyup.esc="menuQuery = ''">
            <template #prefix><Search :size="14" /></template>
          </NInput>
        </div>
        <NMenu :value="activeKey" :options="options" :indent="18" :expanded-keys="expandedKeys" @update:expanded-keys="onExpand" @update:value="drawer = false" />
        <p v-if="!filteredMenu.length" class="menu-empty">일치하는 메뉴가 없습니다.</p>
      </NDrawerContent>
    </NDrawer>

    <NLayout class="main" :native-scrollbar="false">
      <header class="topbar">
        <NButton v-if="mobile" quaternary circle aria-label="메뉴 열기" @click="drawer = true"><Menu :size="20" /></NButton>
        <template v-if="mode === 'TOP' || mode === 'MIXED'">
          <RouterLink to="/dashboard" class="brand brand-top">
            <img :src="logo" alt="" width="28" height="28" />
            <div class="brand-text">
              <strong>Sigma</strong>
              <span>{{ brandSub }}</span>
            </div>
          </RouterLink>
          <NMenu v-if="mode === 'TOP'" mode="horizontal" responsive class="top-menu" :value="activeKey" :options="options" />
          <NMenu v-else mode="horizontal" responsive class="top-menu" :value="activeGroup?.id ?? null" :options="groupTopOptions" @update:value="goGroup" />
        </template>
        <div class="search" :class="{ compact: mode === 'TOP' || mode === 'MIXED' }">
          <NInput v-model:value="keyword" round placeholder="학생 이름, 학생 번호, 연락처 뒤 4자리 검색" clearable @keyup.enter="search">
            <template #prefix><Search :size="16" /></template>
          </NInput>
        </div>
        <div class="tools">
          <NTooltip>
            <template #trigger>
              <NButton quaternary circle :aria-label="app.isDark ? '라이트 모드' : '다크 모드'" @click="app.toggleTheme()">
                <component :is="app.isDark ? Sun : Moon" :size="18" />
              </NButton>
            </template>
            {{ app.isDark ? '라이트 모드' : '다크 모드' }} (학원 백오피스 화면만 · 학부모 포털·출결 등록은 각 화면에서 따로 설정)
          </NTooltip>
          <NotificationBell />
          <NDropdown :options="userMenuShown" trigger="click" @select="onUser">
            <button class="user">
              <span class="avatar">{{ userName.slice(0, 1) }}</span>
              <span class="user-text">
                <strong>{{ userName }}</strong>
                <small>{{ userRole }}</small>
              </span>
            </button>
          </NDropdown>
        </div>
      </header>
      <div v-if="preview" class="preview-banner">
        <Eye :size="15" /> <b>미리보기</b> 이 화면은 아직 실제 데이터와 연결되지 않아 <b>예시 데이터</b>를 보여줍니다. 입력한 내용은 저장되지 않습니다.
      </div>
      <div class="shell-content">
        <RouterView v-slot="{ Component }">
          <Transition name="page" mode="out-in">
            <component :is="Component" :key="route.path" />
          </Transition>
        </RouterView>
      </div>
    </NLayout>
    <PortalAccessDialog v-model:show="portalDialog" />
    <ChangePasswordDialog v-model:show="passwordDialog" />
    <TwoFactorDialog v-model:show="mfaDialog" />
  </NLayout>
</template>

<style scoped>
.shell {
  height: 100vh;
  background: transparent;
}
.sider {
  background: var(--surface-glass) !important;
  backdrop-filter: blur(16px);
  z-index: 2;
}
.brand {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 18px 19px 14px;
}
.brand img {
  filter: drop-shadow(0 6px 16px rgba(124, 116, 255, 0.45));
}
.brand-text {
  display: flex;
  flex-direction: column;
  line-height: 1.15;
}
.brand-text strong {
  font-size: 17px;
  font-weight: 800;
  letter-spacing: -0.02em;
}
.brand-text span {
  font-size: 11.5px;
  color: var(--text-3);
}
.menu-search {
  padding: 0 14px 8px;
}
.menu-empty {
  margin: 12px 0;
  text-align: center;
  font-size: 12.5px;
  color: var(--text-3);
}
.sider-foot {
  padding: 12px 14px 20px;
}
.main {
  background: transparent;
}
.topbar {
  position: sticky;
  top: 0;
  z-index: 5;
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 12px 28px;
  background: color-mix(in srgb, var(--page) 70%, transparent);
  backdrop-filter: blur(14px);
  border-bottom: 1px solid var(--border);
}
.preview-banner {
  position: relative;
  z-index: 4;
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 12px 28px 0;
  padding: 9px 14px;
  border-radius: 12px;
  font-size: 13px;
  background: color-mix(in srgb, var(--warning) 16%, transparent);
  border: 1px solid color-mix(in srgb, var(--warning) 40%, transparent);
}
.search {
  flex: 1;
  max-width: 460px;
}
.search.compact {
  flex: 0 1 220px;
}
/* 상단·상단+좌측 배치 */
.brand-top {
  padding: 0 8px 0 0;
  flex-shrink: 0;
}
.brand-top .brand-text span {
  max-width: 120px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.top-menu {
  flex: 1;
  min-width: 0;
}
.layout-top .topbar,
.layout-mixed .topbar {
  padding: 6px 20px;
}
.sub-title {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 18px 20px 10px;
  font-weight: 800;
  font-size: 15px;
}
.tools {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 6px;
}
.user {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 4px 10px 4px 4px;
  border-radius: 999px;
  border: 1px solid var(--border);
  background: var(--surface-glass);
  color: inherit;
  cursor: pointer;
  font: inherit;
  margin-left: 6px;
  flex-shrink: 0;
}
.avatar {
  width: 32px;
  height: 32px;
  border-radius: 50%;
  display: grid;
  place-items: center;
  font-weight: 800;
  color: #fff;
  background: var(--brand-grad);
}
.user-text {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  line-height: 1.2;
}
.user-text strong {
  font-size: 13px;
  white-space: nowrap;
}
.user-text small {
  font-size: 11px;
  color: var(--text-3);
}
@media (max-width: 760px) {
  .topbar {
    padding: 10px 14px;
  }
  .user-text {
    display: none;
  }
}
.page-enter-active,
.page-leave-active {
  transition:
    opacity 0.18s ease,
    transform 0.18s ease;
}
.page-enter-from {
  opacity: 0;
  transform: translateY(6px);
}
.page-leave-to {
  opacity: 0;
}
</style>

<style>
/* 사이드 메뉴 배지 (메뉴 라벨은 NMenu 안에서 그려져 scoped 스타일이 닿지 않는다) */
.menu-label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.menu-badge {
  min-width: 18px;
  height: 18px;
  padding: 0 5px;
  border-radius: 9px;
  background: #e5484d;
  color: #fff;
  font-size: 11px;
  font-weight: 700;
  line-height: 18px;
  text-align: center;
}
</style>

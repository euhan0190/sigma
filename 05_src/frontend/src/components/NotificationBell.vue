<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { NBadge, NButton, NEmpty, NPopover, NSpin } from 'naive-ui'
import { Bell, ChevronRight, CircleAlert, Info, TriangleAlert } from '@lucide/vue'
import { getNotifications, markNotificationsRead, type AppNotification, type NotificationInbox } from '@/api/notifications'
import { fromNow } from '@/utils/format'
import { useAppStore } from '@/stores/app'

/**
 * 상단 알림(종 아이콘). 누르면 지금 확인할 일 목록이 열리고, 항목을 누르면 읽음 처리 후 해당 화면으로 이동한다.
 * 1분마다 새로 불러온다. 학원 알림이므로 운영 콘솔(운영자)·학부모 포털이나 대시보드 권한이 없으면 보이지 않는다.
 */
const router = useRouter()
const app = useAppStore()
const enabled = computed(() => app.session?.area === 'academy' && !app.me?.operatorRole && app.can('DASHBOARD_READ'))
const show = ref(false)
const loading = ref(false)
const inbox = ref<NotificationInbox>({ unread: 0, items: [] })

async function load() {
  if (!enabled.value) return
  loading.value = true
  try {
    inbox.value = await getNotifications()
  } catch {
    // 알림을 못 불러와도 화면 사용에는 지장이 없게 조용히 넘어간다
  } finally {
    loading.value = false
  }
}
let timer = 0
onMounted(() => {
  load()
  timer = window.setInterval(load, 60_000)
})
onBeforeUnmount(() => window.clearInterval(timer))

function toggle(v: boolean) {
  show.value = v
  if (v) load()
}

async function open(n: AppNotification) {
  show.value = false
  if (!n.read) inbox.value = await markNotificationsRead([n.key]).catch(() => inbox.value)
  router.push(n.link)
}

async function readAll() {
  const keys = inbox.value.items.filter((n) => !n.read).map((n) => n.key)
  if (keys.length) inbox.value = await markNotificationsRead(keys)
}

const ICON = { CRITICAL: CircleAlert, WARNING: TriangleAlert, INFO: Info }
</script>

<template>
  <NPopover v-if="enabled" trigger="click" placement="bottom-end" :show="show" :show-arrow="false" raw @update:show="toggle">
    <template #trigger>
      <NBadge :value="inbox.unread" :max="9" :show="inbox.unread > 0">
        <NButton quaternary circle :aria-label="`알림 ${inbox.unread}건`"><Bell :size="18" /></NButton>
      </NBadge>
    </template>
    <div class="panel">
      <div class="head">
        <strong>알림</strong>
        <span v-if="inbox.unread" class="count">{{ inbox.unread }}</span>
        <NButton text size="small" class="read-all" :disabled="!inbox.unread" @click="readAll">모두 읽음</NButton>
      </div>
      <NSpin :show="loading && !inbox.items.length">
        <NEmpty v-if="!inbox.items.length" description="확인할 알림이 없습니다" class="empty" />
        <ul v-else class="list">
          <li v-for="n in inbox.items" :key="n.key">
            <button class="item" :class="[n.severity.toLowerCase(), { read: n.read }]" @click="open(n)">
              <span class="icon"><component :is="ICON[n.severity]" :size="16" /></span>
              <span class="text">
                <span class="title">{{ n.title }}<i v-if="!n.read" class="dot" /></span>
                <span class="body">{{ n.body }}</span>
                <span v-if="n.at" class="at">{{ fromNow(n.at) }}</span>
              </span>
              <ChevronRight :size="15" class="go" />
            </button>
          </li>
        </ul>
      </NSpin>
      <p class="foot">학원 데이터를 바탕으로 지금 확인할 일을 보여 줍니다. 상황이 바뀌면 다시 알려 드립니다.</p>
    </div>
  </NPopover>
</template>

<style scoped>
.panel {
  width: 360px;
  max-width: calc(100vw - 32px);
  background: var(--surface);
  border: 1px solid var(--border);
  border-radius: 16px;
  box-shadow: var(--shadow);
  overflow: hidden;
}
.head {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 14px 16px 10px;
  border-bottom: 1px solid var(--border);
}
.count {
  min-width: 20px;
  padding: 0 6px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 700;
  text-align: center;
  color: #fff;
  background: var(--critical);
}
.read-all {
  margin-left: auto;
}
.empty {
  padding: 32px 0;
}
.list {
  list-style: none;
  margin: 0;
  padding: 6px;
  max-height: 420px;
  overflow-y: auto;
}
.item {
  width: 100%;
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 10px;
  border: 0;
  border-radius: 12px;
  background: none;
  color: inherit;
  font: inherit;
  text-align: left;
  cursor: pointer;
}
.item:hover {
  background: var(--surface-2);
}
.icon {
  flex: none;
  width: 30px;
  height: 30px;
  border-radius: 9px;
  display: grid;
  place-items: center;
}
.critical .icon {
  color: var(--critical-text);
  background: color-mix(in srgb, var(--critical) 16%, transparent);
}
.warning .icon {
  color: var(--warning);
  background: color-mix(in srgb, var(--warning) 16%, transparent);
}
.info .icon {
  color: var(--brand);
  background: color-mix(in srgb, var(--brand) 14%, transparent);
}
.text {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.title {
  font-weight: 700;
  font-size: 13.5px;
  display: flex;
  align-items: center;
  gap: 6px;
}
.dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--critical);
}
.body {
  font-size: 12.5px;
  color: var(--text-2);
  line-height: 1.45;
}
.at {
  font-size: 11.5px;
  color: var(--text-3);
}
.read .title,
.read .body {
  color: var(--text-3);
}
.go {
  flex: none;
  margin-top: 6px;
  color: var(--text-3);
}
.foot {
  margin: 0;
  padding: 10px 16px 12px;
  font-size: 11.5px;
  color: var(--text-3);
  border-top: 1px solid var(--border);
}
</style>

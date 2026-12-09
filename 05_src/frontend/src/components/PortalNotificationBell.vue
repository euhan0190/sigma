<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { NDrawer, NDrawerContent, NEmpty, NPopover, NSpin } from 'naive-ui'
import { Bell, CalendarClock, Megaphone, MessageSquareText, NotebookPen, Wallet } from '@lucide/vue'
import { getPortalNotifications, markPortalNotificationsRead, type PortalInbox, type PortalNotification, type PortalNotificationType } from '@/api/parentRequests'
import { fromNow } from '@/utils/format'

/**
 * 학부모 포털 상단 알림(종). 안 읽은 수를 배지로 보여 주고, 누르면 목록이 열린다.
 * 항목을 누르면 읽음 처리 후 관련 화면으로 이동한다(링크의 child로 자녀 전환). 1분마다, 화면을 옮길 때마다 새로 불러온다.
 */
const route = useRoute()
const router = useRouter()
const show = ref(false)
const loading = ref(false)
const inbox = ref<PortalInbox>({ unread: 0, items: [] })
const mobile = ref(window.innerWidth < 768)
function onResize() {
  mobile.value = window.innerWidth < 768
}

async function load() {
  loading.value = true
  try {
    inbox.value = await getPortalNotifications()
  } catch {
    // 알림을 못 불러와도 포털 사용에는 지장이 없게 조용히 넘어간다
  } finally {
    loading.value = false
  }
}
let timer = 0
onMounted(() => {
  void load()
  timer = window.setInterval(load, 60_000)
  window.addEventListener('resize', onResize)
})
onBeforeUnmount(() => {
  window.clearInterval(timer)
  window.removeEventListener('resize', onResize)
})
watch(() => route.fullPath, () => void load())

function toggle(v: boolean) {
  show.value = v
  if (v) void load()
}

async function open(n: PortalNotification) {
  show.value = false
  if (!n.read) inbox.value = await markPortalNotificationsRead([n.key]).catch(() => inbox.value)
  router.push(n.link)
}

async function readAll() {
  const keys = inbox.value.items.filter((n) => !n.read).map((n) => n.key)
  if (keys.length) inbox.value = await markPortalNotificationsRead(keys).catch(() => inbox.value)
}

const ICON: Record<PortalNotificationType, typeof Bell> = {
  REQUEST_REPLY: MessageSquareText,
  WORKSHEET_NEW: NotebookPen,
  WORKSHEET_GRADED: NotebookPen,
  NOTICE: Megaphone,
  INVOICE_DUE: Wallet,
}
const badge = computed(() => (inbox.value.unread > 99 ? '99+' : String(inbox.value.unread)))
</script>

<template>
  <div class="pbell">
    <NPopover v-if="!mobile" trigger="click" placement="bottom-end" :show="show" :show-arrow="false" raw @update:show="toggle">
      <template #trigger>
        <button type="button" class="bell" :aria-label="`알림 ${inbox.unread}건`">
          <Bell :size="17" />
          <span v-if="inbox.unread" class="count">{{ badge }}</span>
        </button>
      </template>
      <div class="panel">
        <div class="head">
          <strong>알림</strong>
          <button type="button" class="read-all" :disabled="!inbox.unread" @click="readAll">모두 읽음</button>
        </div>
        <NSpin :show="loading && !inbox.items.length">
          <NEmpty v-if="!inbox.items.length" description="새 알림이 없어요" class="empty" />
          <ul v-else class="list">
            <li v-for="n in inbox.items" :key="n.key">
              <button type="button" class="item" :class="{ read: n.read }" @click="open(n)">
                <span class="icon" :class="n.type.toLowerCase()"><component :is="ICON[n.type] ?? Bell" :size="16" /></span>
                <span class="text">
                  <span class="t">{{ n.title }}<i v-if="!n.read" class="dot" /></span>
                  <span class="b">{{ n.body }}</span>
                  <span v-if="n.at" class="at"><CalendarClock :size="11" /> {{ fromNow(n.at) }}</span>
                </span>
              </button>
            </li>
          </ul>
        </NSpin>
      </div>
    </NPopover>

    <template v-else>
      <button type="button" class="bell" :aria-label="`알림 ${inbox.unread}건`" @click="toggle(true)">
        <Bell :size="17" />
        <span v-if="inbox.unread" class="count">{{ badge }}</span>
      </button>
      <NDrawer :show="show" placement="bottom" height="75vh" @update:show="toggle">
        <NDrawerContent closable :native-scrollbar="false" body-content-style="padding: 0 0 16px">
          <template #header>
            <div class="head sheet">
              <strong>알림</strong>
              <button type="button" class="read-all" :disabled="!inbox.unread" @click="readAll">모두 읽음</button>
            </div>
          </template>
          <NSpin :show="loading && !inbox.items.length">
            <NEmpty v-if="!inbox.items.length" description="새 알림이 없어요" class="empty" />
            <ul v-else class="list">
              <li v-for="n in inbox.items" :key="n.key">
                <button type="button" class="item" :class="{ read: n.read }" @click="open(n)">
                  <span class="icon" :class="n.type.toLowerCase()"><component :is="ICON[n.type] ?? Bell" :size="16" /></span>
                  <span class="text">
                    <span class="t">{{ n.title }}<i v-if="!n.read" class="dot" /></span>
                    <span class="b">{{ n.body }}</span>
                    <span v-if="n.at" class="at"><CalendarClock :size="11" /> {{ fromNow(n.at) }}</span>
                  </span>
                </button>
              </li>
            </ul>
          </NSpin>
        </NDrawerContent>
      </NDrawer>
    </template>
  </div>
</template>

<style scoped>
.bell {
  position: relative;
  width: 34px;
  height: 34px;
  border-radius: 50%;
  display: grid;
  place-items: center;
  border: 1px solid rgba(255, 255, 255, 0.35);
  background: rgba(255, 255, 255, 0.16);
  color: #fff;
  cursor: pointer;
}
.count {
  position: absolute;
  top: -5px;
  right: -6px;
  min-width: 18px;
  height: 18px;
  padding: 0 5px;
  border-radius: 9px;
  background: #e5484d;
  color: #fff;
  font-size: 11px;
  font-weight: 800;
  line-height: 18px;
  text-align: center;
  box-shadow: 0 0 0 2px rgba(255, 255, 255, 0.85);
}
.panel {
  width: 340px;
  max-height: 460px;
  overflow: auto;
  border-radius: 16px;
  background: var(--surface);
  border: 1px solid var(--border);
  box-shadow: 0 18px 40px -16px rgba(0, 0, 0, 0.35);
}
.head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 14px;
  border-bottom: 1px solid var(--border);
}
.head.sheet {
  padding: 0;
  border: 0;
  width: 100%;
  gap: 12px;
}
.read-all {
  border: 0;
  background: none;
  color: var(--brand);
  font: inherit;
  font-size: 12.5px;
  cursor: pointer;
}
.read-all:disabled {
  color: var(--text-2);
  cursor: default;
  opacity: 0.6;
}
.empty {
  padding: 36px 0;
}
.list {
  list-style: none;
  margin: 0;
  padding: 4px 0;
}
.item {
  width: 100%;
  display: flex;
  gap: 10px;
  padding: 11px 14px;
  border: 0;
  background: none;
  color: var(--text);
  text-align: left;
  font: inherit;
  cursor: pointer;
}
.item:hover {
  background: var(--surface-2);
}
.item.read {
  opacity: 0.62;
}
.icon {
  flex: none;
  width: 30px;
  height: 30px;
  border-radius: 10px;
  display: grid;
  place-items: center;
  background: color-mix(in srgb, var(--brand) 12%, var(--surface));
  color: var(--brand);
}
.icon.invoice_due {
  background: rgba(229, 72, 77, 0.12);
  color: #e5484d;
}
.icon.request_reply {
  background: rgba(12, 163, 12, 0.12);
  color: #0ca30c;
}
.text {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}
.t {
  font-weight: 700;
  font-size: 13.5px;
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #e5484d;
}
.b {
  font-size: 12.5px;
  color: var(--text-2);
  overflow: hidden;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  line-clamp: 2;
  -webkit-box-orient: vertical;
}
.at {
  font-size: 11px;
  color: var(--text-2);
  display: inline-flex;
  align-items: center;
  gap: 3px;
}
</style>

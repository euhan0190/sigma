<script setup lang="ts">
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { NButton, NDatePicker, NInput, useDialog, useMessage } from 'naive-ui'
import { ChevronDown, MessageCircle, Pin, Send } from '@lucide/vue'
import StatusBadge from '@/components/StatusBadge.vue'
import RequestThread from '@/components/RequestThread.vue'
import { getPortalNotices, getPortalPreview, listChildren } from '@/api/portal'
import {
  REQUEST_CATEGORY,
  REQUEST_STATUS,
  cancelPortalRequest,
  createPortalRequest,
  listPortalRequests,
  replyPortalRequest,
  type PortalRequest,
  type RequestCategory,
} from '@/api/parentRequests'
import { usePortalChild } from './usePortalChild'
import { date, fromNow } from '@/utils/format'

/** 소통: 공지사항 + 요청사항(상담 요청·문의) 작성과 이력 (FR-PT-006) */
const route = useRoute()
const message = useMessage()
const dialog = useDialog()
const { childId, children } = usePortalChild()
const readOnly = !!getPortalPreview()

// ---------------------------------------------------------------- 공지
const notices = ref<Awaited<ReturnType<typeof getPortalNotices>>>([])
const openNotice = ref<string | null>(null)

// ---------------------------------------------------------------- 요청사항
const requests = ref<PortalRequest[]>([])
const openRequest = ref<string | null>(null)
const loaded = ref(false)

async function loadRequests() {
  if (!childId.value) return
  try {
    requests.value = await listPortalRequests(childId.value)
  } catch (e) {
    message.error(e instanceof Error ? e.message : '요청사항을 불러오지 못했습니다.')
  } finally {
    loaded.value = true
  }
}

onMounted(async () => {
  const [n] = await Promise.all([getPortalNotices(), children.value.length ? Promise.resolve() : listChildren().then((c) => (children.value = c))])
  notices.value = n
  childId.value ??= children.value[0]?.id ?? null
  await loadRequests()
  applyDeepLink()
})
watch(childId, loadRequests)
watch(() => [route.query.request, route.query.notice], applyDeepLink)

/** 알림에서 들어오면 해당 요청·공지를 펼치고 그 위치로 스크롤한다 */
async function applyDeepLink() {
  const r = route.query.request
  const n = route.query.notice
  let target: string | null = null
  if (typeof r === 'string') {
    if (!requests.value.some((x) => x.id === r)) await loadRequests()
    openRequest.value = r
    target = `req-${r}`
  } else if (typeof n === 'string') {
    openNotice.value = n
    target = `notice-${n}`
  }
  if (!target) return
  await nextTick()
  document.getElementById(target)?.scrollIntoView({ behavior: 'smooth', block: 'center' })
}

const CATEGORIES = Object.entries(REQUEST_CATEGORY).map(([value, label]) => ({ value: value as RequestCategory, label }))
const form = ref({ category: 'CONSULT' as RequestCategory, content: '', preferredAt: null as number | null })
const sending = ref(false)
const childName = computed(() => children.value.find((c) => c.id === childId.value)?.name ?? '')

async function send() {
  if (!childId.value) return
  const content = form.value.content.trim()
  if (!content) return message.warning('내용을 입력해 주세요.')
  if (content.length > 2000) return message.warning('2,000자까지 쓸 수 있어요.')
  sending.value = true
  try {
    const created = await createPortalRequest(childId.value, {
      category: form.value.category,
      content,
      preferredAt: form.value.category === 'CONSULT' && form.value.preferredAt ? new Date(form.value.preferredAt).toISOString() : null,
    })
    form.value = { category: form.value.category, content: '', preferredAt: null }
    requests.value = [created, ...requests.value.filter((r) => r.id !== created.id)]
    openRequest.value = created.id
    message.success('요청사항을 보냈어요. 선생님이 답변하면 알림으로 알려 드릴게요.')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '보내지 못했어요.')
  } finally {
    sending.value = false
  }
}

const followUp = ref<Record<string, string>>({})
const followSending = ref<string | null>(null)
async function sendFollowUp(r: PortalRequest) {
  const content = (followUp.value[r.id] ?? '').trim()
  if (!content || !childId.value) return
  followSending.value = r.id
  try {
    const updated = await replyPortalRequest(childId.value, r.id, content)
    replace(updated)
    followUp.value[r.id] = ''
    message.success('추가 글을 보냈어요.')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '보내지 못했어요.')
  } finally {
    followSending.value = null
  }
}

function cancel(r: PortalRequest) {
  dialog.warning({
    title: '요청 취소',
    content: '이 요청사항을 취소할까요? 취소한 요청에는 답변을 받을 수 없어요.',
    positiveText: '취소하기',
    negativeText: '닫기',
    onPositiveClick: async () => {
      if (!childId.value) return
      try {
        replace(await cancelPortalRequest(childId.value, r.id))
        message.success('요청을 취소했어요.')
      } catch (e) {
        message.error(e instanceof Error ? e.message : '취소하지 못했어요.')
      }
    },
  })
}

function replace(updated: PortalRequest) {
  requests.value = requests.value.map((x) => (x.id === updated.id ? updated : x))
}
const lastStaffReply = (r: PortalRequest) => [...r.replies].reverse().find((x) => x.authorType === 'STAFF')
const preview = (s: string) => (s.length > 60 ? `${s.slice(0, 60)}…` : s)
</script>

<template>
  <div class="notices">
    <h2 class="title">공지사항</h2>
    <article
      v-for="n in notices"
      :id="`notice-${n.id}`"
      :key="n.id"
      class="notice rise"
      :class="{ open: openNotice === n.id }"
      @click="openNotice = openNotice === n.id ? null : n.id"
    >
      <div class="between">
        <strong><Pin v-if="n.pinned" :size="13" /> {{ n.title }}</strong>
        <span class="muted small">{{ fromNow(n.publishedAt) }}</span>
      </div>
      <p v-if="openNotice === n.id" class="text-2">{{ n.content }}</p>
    </article>
    <p v-if="!notices.length" class="muted small empty-line">등록된 공지가 없어요.</p>

    <h2 class="title req-title">요청사항</h2>
    <div v-if="children.length > 1" class="kids">
      <button v-for="c in children" :key="c.id" :class="{ on: c.id === childId }" @click="childId = c.id">{{ c.name }} <small>{{ c.grade }}</small></button>
    </div>

    <section v-if="!readOnly" class="compose rise">
      <h3><MessageCircle :size="16" /> {{ childName }} 요청 보내기</h3>
      <div class="cats" role="radiogroup" aria-label="요청 유형">
        <button v-for="c in CATEGORIES" :key="c.value" type="button" role="radio" :aria-checked="form.category === c.value" :class="{ on: form.category === c.value }" @click="form.category = c.value">
          {{ c.label }}
        </button>
      </div>
      <NInput
        v-model:value="form.content"
        type="textarea"
        :rows="3"
        maxlength="2000"
        :placeholder="form.category === 'CONSULT' ? '상담받고 싶은 내용을 남겨 주세요.' : form.category === 'ABSENCE' ? '결석·지각·조퇴 날짜와 사유를 알려 주세요.' : '궁금한 점이나 요청을 남겨 주세요.'"
      />
      <div v-if="form.category === 'CONSULT'" class="pref">
        <span class="muted small">희망 상담 일시 (선택)</span>
        <NDatePicker v-model:value="form.preferredAt" type="datetime" clearable format="M월 d일 HH:mm" :is-date-disabled="(t: number) => t < Date.now() - 86_400_000" />
      </div>
      <NButton type="primary" block round :loading="sending" style="margin-top: 10px" @click="send">
        <template #icon><Send :size="15" /></template>보내기
      </NButton>
    </section>
    <p v-else class="muted small empty-line">미리보기에서는 요청을 보낼 수 없어요.</p>

    <h3 class="sub">요청 이력 · 상담 이력</h3>
    <p v-if="loaded && !requests.length" class="muted small empty-line">아직 보낸 요청이 없어요.</p>
    <article v-for="r in requests" :id="`req-${r.id}`" :key="r.id" class="req rise" :class="{ open: openRequest === r.id }">
      <button type="button" class="req-head" @click="openRequest = openRequest === r.id ? null : r.id">
        <div class="req-top">
          <span class="cat">{{ REQUEST_CATEGORY[r.category] }}</span>
          <StatusBadge :tone="REQUEST_STATUS[r.status].tone" :label="REQUEST_STATUS[r.status].label" />
          <span class="grow" />
          <span class="muted small">{{ date(r.createdAt, 'M/D') }}</span>
          <ChevronDown :size="16" class="chev" />
        </div>
        <p class="req-text">{{ openRequest === r.id ? '' : preview(r.content) }}</p>
        <p v-if="openRequest !== r.id && lastStaffReply(r)" class="answer-peek">
          <b>{{ lastStaffReply(r)!.authorName }}</b> {{ preview(lastStaffReply(r)!.content) }}
        </p>
      </button>
      <div v-if="openRequest === r.id" class="req-body">
        <div v-if="r.preferredAt" class="muted small">희망 일시 {{ date(r.preferredAt, 'M월 D일(dd) HH:mm') }}</div>
        <RequestThread :first="{ content: r.content, createdAt: r.createdAt, authorName: '나' }" :replies="r.replies" mine="GUARDIAN" />
        <p v-if="r.status === 'REQUESTED' && !r.replies.some((x) => x.authorType === 'STAFF')" class="muted small wait">선생님이 확인하고 답변을 드릴 거예요.</p>
        <template v-if="!readOnly && r.status !== 'CANCELED'">
          <div class="follow">
            <NInput v-model:value="followUp[r.id]" type="textarea" :autosize="{ minRows: 1, maxRows: 4 }" maxlength="2000" placeholder="추가로 남길 말이 있으면 적어 주세요." />
            <NButton type="primary" secondary :loading="followSending === r.id" :disabled="!(followUp[r.id] ?? '').trim()" @click="sendFollowUp(r)">보내기</NButton>
          </div>
          <NButton v-if="r.status === 'REQUESTED'" text size="small" class="cancel" @click="cancel(r)">요청 취소</NButton>
        </template>
      </div>
    </article>
  </div>
</template>

<style scoped>
.title {
  font-size: 18px;
  margin: 4px 0 14px;
}
.req-title {
  margin-top: 26px;
}
.sub {
  font-size: 15px;
  margin: 20px 0 10px;
}
.notice {
  padding: 14px 16px;
  border-radius: 16px;
  background: var(--surface);
  border: 1px solid var(--border);
  margin-bottom: 8px;
  cursor: pointer;
}
.notice.open {
  border-color: var(--brand);
}
.notice strong {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
.notice p {
  margin: 10px 0 0;
  font-size: 13px;
  line-height: 1.6;
  white-space: pre-wrap;
}
.small {
  font-size: 11.5px;
}
.empty-line {
  margin: 6px 2px 10px;
}
.kids {
  display: flex;
  gap: 6px;
  margin-bottom: 10px;
  flex-wrap: wrap;
}
.kids button {
  padding: 7px 14px;
  border-radius: 999px;
  border: 1px solid var(--border);
  background: var(--surface);
  color: var(--text);
  font: inherit;
  font-size: 13px;
  cursor: pointer;
}
.kids button.on {
  background: var(--brand);
  border-color: var(--brand);
  color: #fff;
}
.compose {
  padding: 16px;
  border-radius: 18px;
  background: var(--surface);
  border: 1px solid var(--border);
}
.compose h3 {
  margin: 0 0 10px;
  font-size: 15px;
  display: flex;
  gap: 6px;
  align-items: center;
}
.cats {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
  margin-bottom: 10px;
}
.cats button {
  padding: 6px 12px;
  border-radius: 999px;
  border: 1px solid var(--border);
  background: var(--surface-2);
  color: var(--text-2);
  font: inherit;
  font-size: 12.5px;
  cursor: pointer;
}
.cats button.on {
  border-color: var(--brand);
  color: var(--brand);
  background: color-mix(in srgb, var(--brand) 10%, var(--surface));
  font-weight: 700;
}
.pref {
  display: flex;
  flex-direction: column;
  gap: 4px;
  margin-top: 10px;
}
.req {
  border-radius: 16px;
  background: var(--surface);
  border: 1px solid var(--border);
  margin-bottom: 8px;
  overflow: hidden;
}
.req.open {
  border-color: var(--brand);
}
.req-head {
  width: 100%;
  text-align: left;
  padding: 12px 14px;
  background: none;
  border: 0;
  color: var(--text);
  font: inherit;
  cursor: pointer;
}
.req-top {
  display: flex;
  align-items: center;
  gap: 6px;
}
.grow {
  flex: 1;
}
.chev {
  color: var(--text-2);
  transition: transform 0.2s;
}
.req.open .chev {
  transform: rotate(180deg);
}
.cat {
  font-size: 11.5px;
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--surface-2);
  color: var(--text-2);
}
.req-text {
  margin: 8px 0 0;
  font-size: 13.5px;
  line-height: 1.5;
}
.req-text:empty {
  display: none;
}
.answer-peek {
  margin: 6px 0 0;
  padding: 8px 10px;
  border-radius: 10px;
  background: color-mix(in srgb, var(--brand) 8%, var(--surface));
  font-size: 12.5px;
  line-height: 1.5;
}
.answer-peek b {
  margin-right: 4px;
}
.req-body {
  padding: 0 14px 14px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.wait {
  text-align: center;
}
.follow {
  display: flex;
  gap: 8px;
  align-items: flex-end;
}
.cancel {
  align-self: flex-start;
  color: var(--text-2);
}
/* PC: 읽기 좋은 폭으로 가운데 */
@media (min-width: 900px) {
  .notices {
    max-width: 820px;
    margin: 0 auto;
  }
}
</style>

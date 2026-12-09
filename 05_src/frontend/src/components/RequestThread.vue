<script setup lang="ts">
import type { AuthorType, RequestReply } from '@/api/parentRequests'
import { date } from '@/utils/format'

/**
 * 요청사항 대화(말풍선). 첫 글(요청 내용)과 답변·추가 글을 시간순으로 보여 준다.
 * mine: 오른쪽에 둘 글쓴이 (학원 화면은 STAFF, 학부모 포털은 GUARDIAN)
 */
const props = defineProps<{
  first: { content: string; createdAt: string; authorName: string }
  replies: RequestReply[]
  mine: AuthorType
}>()
const firstMine = props.mine === 'GUARDIAN'
</script>

<template>
  <div class="thread">
    <div class="msg" :class="{ mine: firstMine }">
      <div class="who">{{ first.authorName }} · {{ date(first.createdAt, 'M/D HH:mm') }}</div>
      <div class="bubble">{{ first.content }}</div>
    </div>
    <div v-for="r in replies" :key="r.id" class="msg" :class="{ mine: r.authorType === mine, staff: r.authorType === 'STAFF' }">
      <div class="who">{{ r.authorName }} · {{ date(r.createdAt, 'M/D HH:mm') }}</div>
      <div class="bubble">{{ r.content }}</div>
    </div>
  </div>
</template>

<style scoped>
.thread {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.msg {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  max-width: 88%;
}
.msg.mine {
  align-self: flex-end;
  align-items: flex-end;
}
.who {
  font-size: 11px;
  color: var(--text-3, var(--text-2));
  margin: 0 4px 3px;
}
.bubble {
  padding: 10px 13px;
  border-radius: 14px 14px 14px 4px;
  background: var(--surface-2);
  border: 1px solid var(--border);
  font-size: 13.5px;
  line-height: 1.55;
  white-space: pre-wrap;
  word-break: break-word;
}
.msg.mine .bubble {
  border-radius: 14px 14px 4px 14px;
  background: color-mix(in srgb, var(--brand) 14%, var(--surface));
  border-color: color-mix(in srgb, var(--brand) 30%, var(--border));
}
</style>

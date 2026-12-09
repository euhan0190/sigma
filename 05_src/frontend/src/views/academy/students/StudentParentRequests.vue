<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { NButton, NCollapse, NCollapseItem, NEmpty } from 'naive-ui'
import { MessageSquareReply } from '@lucide/vue'
import StatusBadge from '@/components/StatusBadge.vue'
import RequestThread from '@/components/RequestThread.vue'
import { REQUEST_CATEGORY, REQUEST_STATUS, listStudentParentRequests, type RequestDetail } from '@/api/parentRequests'
import { date } from '@/utils/format'

/** 학생 상세 '상담 기록' 탭: 이 학생의 학부모 요청사항과 답변 (답변 등록은 요청사항 화면에서) */
const props = defineProps<{ studentId: string }>()
const router = useRouter()
const rows = ref<RequestDetail[]>([])
const loaded = ref(false)

async function load() {
  try {
    rows.value = await listStudentParentRequests(props.studentId)
  } catch {
    rows.value = []
  } finally {
    loaded.value = true
  }
}
onMounted(load)
watch(() => props.studentId, load)
</script>

<template>
  <div class="parent-requests">
    <h4 class="sub">학부모 요청사항 {{ rows.length }}건</h4>
    <NEmpty v-if="loaded && !rows.length" description="학부모가 보낸 요청사항이 없습니다" size="small" />
    <NCollapse v-else>
      <NCollapseItem v-for="r in rows" :key="r.id" :name="r.id">
        <template #header>
          <div class="head">
            <StatusBadge :tone="REQUEST_STATUS[r.status].tone" :label="REQUEST_STATUS[r.status].label" />
            <span class="cat">{{ REQUEST_CATEGORY[r.category] }}</span>
            <span class="preview">{{ r.content }}</span>
            <span class="muted small">{{ date(r.createdAt, 'YYYY.MM.DD') }}</span>
          </div>
        </template>
        <RequestThread :first="{ content: r.content, createdAt: r.createdAt, authorName: `${r.guardianName ?? ''} 보호자`.trim() }" :replies="r.replies" mine="STAFF" />
        <div class="go">
          <NButton size="small" secondary @click="router.push({ path: '/requests', query: { id: r.id } })">
            <template #icon><MessageSquareReply :size="14" /></template>요청/상담이력에서 답변하기
          </NButton>
        </div>
      </NCollapseItem>
    </NCollapse>
  </div>
</template>

<style scoped>
.parent-requests {
  margin-top: 22px;
  padding-top: 14px;
  border-top: 1px solid var(--border);
}
.sub {
  margin: 0 0 10px;
  font-size: 13px;
  color: var(--text-2);
}
.head {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}
.cat {
  font-size: 11.5px;
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--surface-2);
  color: var(--text-2);
  flex: none;
}
.preview {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 13px;
}
.small {
  font-size: 12px;
  flex: none;
}
.go {
  display: flex;
  justify-content: flex-end;
  margin-top: 10px;
}
</style>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ChevronRight, NotebookPen } from '@lucide/vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { listChildren } from '@/api/portal'
import { getPortalWorksheetFeature, listPortalWorksheets, type PortalWorksheetRow } from '@/api/portalWorksheet'
import { usePortalChild } from './usePortalChild'
import { dayjs } from '@/utils/format'

/** 받은 학습지 (학원에서 보낸 AI 학습지) */
const router = useRouter()
const { childId, children } = usePortalChild()
const rows = ref<PortalWorksheetRow[]>([])
const loaded = ref(false)
/** 학원이 AI 학습지를 쓰지 않으면(키 꺼짐) 안내만 보여 준다 */
const enabled = ref(true)

async function load() {
  if (!childId.value) return
  enabled.value = (await getPortalWorksheetFeature(childId.value).catch(() => ({ enabled: true }))).enabled
  rows.value = enabled.value ? await listPortalWorksheets(childId.value) : []
  loaded.value = true
}
onMounted(async () => {
  if (!children.value.length) children.value = await listChildren()
  childId.value ??= children.value[0]?.id ?? null
  await load()
})
watch(childId, load)

const todo = computed(() => rows.value.filter((r) => r.status === 'SENT'))
const done = computed(() => rows.value.filter((r) => r.status !== 'SENT'))
const overdue = (r: PortalWorksheetRow) => !!r.dueOn && dayjs(r.dueOn).endOf('day').isBefore(dayjs())
</script>

<template>
  <div class="ws">
    <div v-if="children.length > 1" class="kids">
      <button v-for="c in children" :key="c.id" :class="{ on: c.id === childId }" @click="childId = c.id">{{ c.name }} <small>{{ c.grade }}</small></button>
    </div>

    <div v-if="loaded && !enabled" class="empty rise">학원에서 지금은 학습지를 보내지 않고 있어요.</div>
    <template v-else>
    <h2 class="title">풀어야 할 학습지 <span class="cnt">{{ todo.length }}</span></h2>
    <div v-if="loaded && !todo.length" class="empty rise">새로 받은 학습지가 없어요.</div>
    <button v-for="r in todo" :key="r.id" type="button" class="item rise" @click="router.push(`/portal/worksheets/${r.id}`)">
      <span class="icon"><NotebookPen :size="18" /></span>
      <div class="grow">
        <strong>{{ r.title }}</strong>
        <div class="muted small">
          {{ r.subjectName }} · {{ r.questionCount }}문항 · {{ r.answerMode === 'IMAGE' ? '풀이 사진 제출' : '답 입력' }}
          <template v-if="r.dueOn"> · <span :class="{ late: overdue(r) }">{{ dayjs(r.dueOn).format('M/D(dd)') }}까지</span></template>
        </div>
      </div>
      <ChevronRight :size="18" class="muted" />
    </button>

    <h2 class="title">제출한 학습지</h2>
    <div v-if="loaded && !done.length" class="empty rise">아직 제출한 학습지가 없어요.</div>
    <div v-if="done.length" class="list">
      <button v-for="r in done" :key="r.id" type="button" class="row-item" @click="router.push(`/portal/worksheets/${r.id}`)">
        <div class="grow">
          <strong>{{ r.title }}</strong>
          <div class="muted small">{{ r.subjectName }} · 제출 {{ r.submittedAt ? dayjs(r.submittedAt).format('M/D HH:mm') : '-' }}</div>
        </div>
        <span v-if="r.status === 'GRADED'" class="score">{{ r.score }}<small>/{{ r.maxScore }}</small></span>
        <StatusBadge v-else tone="info" label="채점 중" />
      </button>
    </div>
    </template>
  </div>
</template>

<style scoped>
.kids {
  display: flex;
  gap: 8px;
  margin-bottom: 6px;
}
.kids button {
  flex: 1;
  padding: 10px;
  border-radius: 14px;
  border: 1px solid var(--border);
  background: var(--surface);
  color: inherit;
  font: inherit;
  font-weight: 700;
  cursor: pointer;
}
.kids button.on {
  border-color: var(--brand);
  color: var(--brand);
}
.title {
  font-size: 17px;
  margin: 16px 0 10px;
  display: flex;
  align-items: center;
  gap: 6px;
}
.cnt {
  font-size: 12px;
  padding: 1px 8px;
  border-radius: 999px;
  color: #fff;
  background: var(--brand);
}
.empty {
  padding: 18px;
  text-align: center;
  color: var(--text-3);
  font-size: 14px;
  border-radius: 18px;
  background: var(--surface);
  border: 1px dashed var(--border);
}
.item {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 14px;
  margin-bottom: 8px;
  border-radius: 18px;
  background: var(--surface);
  border: 1px solid var(--border);
  color: inherit;
  font: inherit;
  text-align: left;
  cursor: pointer;
}
.icon {
  width: 38px;
  height: 38px;
  border-radius: 12px;
  display: grid;
  place-items: center;
  color: #fff;
  background: var(--brand-grad);
  flex: none;
}
.grow {
  flex: 1;
  min-width: 0;
}
.small {
  font-size: 12px;
  margin-top: 2px;
}
.late {
  color: var(--critical);
  font-weight: 700;
}
.list {
  border-radius: 18px;
  background: var(--surface);
  border: 1px solid var(--border);
  padding: 4px 14px;
}
.row-item {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 12px 0;
  border: 0;
  border-bottom: 1px solid var(--border);
  background: none;
  color: inherit;
  font: inherit;
  text-align: left;
  cursor: pointer;
}
.row-item:last-child {
  border-bottom: none;
}
.score {
  font-size: 18px;
  font-weight: 800;
  color: var(--brand);
}
.score small {
  font-size: 12px;
  color: var(--text-3);
  font-weight: 600;
}
</style>

<script setup lang="ts">
import { computed, h, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { NAlert, NButton, NDataTable, NEmpty, NInput, type DataTableColumns } from 'naive-ui'
import { FileUp, Search, Sparkles } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import { LEVEL_LABEL, listWorksheets, type WorksheetRow } from '@/api/aiWorksheet'
import { date } from '@/utils/format'
import WorksheetGenerateDrawer from './WorksheetGenerateDrawer.vue'
import LearningTabs from './LearningTabs.vue'
import { useAiEnabled } from '@/composables/useAiEnabled'

/** AI 학습지 목록 */
const router = useRouter()
const rows = ref<WorksheetRow[]>([])
const loading = ref(true)
const q = ref('')
const generating = ref(false)
const { aiEnabled } = useAiEnabled()

onMounted(async () => {
  try {
    rows.value = await listWorksheets()
  } finally {
    loading.value = false
  }
})
const shown = computed(() => {
  const k = q.value.trim()
  return k ? rows.value.filter((r) => `${r.title} ${r.subjectName} ${r.grade}`.includes(k)) : rows.value
})

const columns: DataTableColumns<WorksheetRow> = [
  {
    title: '학습지',
    key: 'title',
    minWidth: 240,
    render: (r) =>
      h('div', { class: 'ws-title' }, [
        h('strong', r.title),
        h('div', { class: 'ws-sub' }, [r.source === 'FILE' ? h(FileUp, { size: 12 }) : h(Sparkles, { size: 12 }), ` ${r.subjectName} · ${r.grade} · ${LEVEL_LABEL[r.level]}`]),
      ]),
  },
  { title: '문항', key: 'questionCount', width: 80, render: (r) => `${r.questionCount}문항 · ${r.totalPoints}점` },
  { title: '보냄', key: 'sentCount', width: 70, render: (r) => `${r.sentCount}명` },
  { title: '제출', key: 'submittedCount', width: 70, render: (r) => `${r.submittedCount}명` },
  { title: '채점 완료', key: 'gradedCount', width: 90, render: (r) => `${r.gradedCount}명` },
  { title: '만든 사람', key: 'createdBy', width: 100 },
  { title: '만든 날', key: 'createdAt', width: 110, render: (r) => date(r.createdAt) },
]
</script>

<template>
  <div class="page">
    <PageHeader title="과제·학습지" description="진도표 단원이나 교재 파일로 AI가 문항을 만들고, 학생에게 보내 학부모 포털에서 풀게 합니다.">
      <NButton type="primary" :disabled="aiEnabled === false" @click="generating = true"><template #icon><Sparkles :size="16" /></template>새 학습지 만들기</NButton>
    </PageHeader>
    <LearningTabs group="tasks" />
    <NAlert v-if="aiEnabled === false" type="warning" class="ai-off rise" title="AI 연동이 꺼져 있습니다">
      학원 설정 &gt; AI 연동에서 API 키를 등록하고 켜면 AI 학습지를 만들고 보낼 수 있습니다. 이미 받은 답안 확인·채점은 제출·채점에서 계속할 수 있고, 학부모 포털의 학습지 메뉴는 숨겨집니다.
      <div style="margin-top: 8px"><NButton size="small" type="warning" @click="router.push({ path: '/settings', query: { tab: 'ai' } })">AI 연동 설정</NButton></div>
    </NAlert>

    <section class="card rise">
      <div class="between bar">
        <NInput v-model:value="q" clearable placeholder="제목·과목·학년 검색" style="max-width: 280px">
          <template #prefix><Search :size="14" /></template>
        </NInput>
        <NButton text @click="router.push('/learning/submissions')">제출·채점 보기 →</NButton>
      </div>
      <NEmpty v-if="!loading && !rows.length" description="아직 만든 학습지가 없습니다.">
        <template #extra><NButton size="small" type="primary" :disabled="aiEnabled === false" @click="generating = true">첫 학습지 만들기</NButton></template>
      </NEmpty>
      <NDataTable
        v-else
        :columns="columns"
        :data="shown"
        :loading="loading"
        :bordered="false"
        :scroll-x="780"
        :row-props="(r: WorksheetRow) => ({ style: 'cursor: pointer', onClick: () => router.push(`/learning/worksheets/${r.id}`) })"
        :pagination="{ pageSize: 15 }"
      />
    </section>

    <WorksheetGenerateDrawer v-model:show="generating" />
  </div>
</template>

<style scoped>
.ai-off {
  margin-bottom: 16px;
}
.bar {
  margin-bottom: 12px;
  flex-wrap: wrap;
}
:deep(.ws-title strong) {
  display: block;
}
:deep(.ws-sub) {
  font-size: 12px;
  color: var(--text-3);
  display: flex;
  align-items: center;
  gap: 2px;
  margin-top: 2px;
}
</style>

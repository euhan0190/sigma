<script setup lang="ts">
import logo from '@/assets/logo.svg'
import { onMounted, ref, watch } from 'vue'
import { NButton, NForm, NFormItem, NInput, NTabPane, NTabs, useMessage } from 'naive-ui'
import { Bot, CreditCard, Download, LayoutGrid, MessageSquareText, School } from '@lucide/vue'
import { useRoute, useRouter } from 'vue-router'
import DashboardShortcutPanel from './DashboardShortcutPanel.vue'
import AcademyLlmPanel from './AcademyLlmPanel.vue'
import AgentPresetPanel from './AgentPresetPanel.vue'
import ReportPromptPanel from './ReportPromptPanel.vue'
import PaySsamPanel from './PaySsamPanel.vue'
import PageHeader from '@/components/PageHeader.vue'
import { getAcademyProfile } from '@/api/admin'
import { isReal } from '@/api/client'
import { saveAcademyProfile } from '@/api/settingsReal'

/** 학원 정보·결제선생·AI 연동·바로가기·데이터 관리 (FR-AC-100, 105). 알림 탭은 알림 설정(/settings/notifications)으로 옮겼다 */
const message = useMessage()
const route = useRoute()
const router = useRouter()
const tab = ref(typeof route.query.tab === 'string' ? route.query.tab : 'info')
// 탭을 주소에 남긴다 (새로고침·링크 공유, 실제 데이터 탭의 '미리보기' 표시 구분)
watch(tab, (value) => router.replace({ query: { ...route.query, tab: value } }))
const profile = ref<Awaited<ReturnType<typeof getAcademyProfile>> | null>(null)
const REAL = isReal('settings')
onMounted(async () => {
  profile.value = await getAcademyProfile()
})

const saving = ref(false)
/** 학원 정보 저장 */
async function save() {
  if (!REAL) return message.success('저장했습니다.')
  if (!profile.value?.name || !profile.value.branch) return message.warning('학원 이름과 지점 이름을 입력하세요.')
  saving.value = true
  try {
    profile.value = await saveAcademyProfile(profile.value)
    message.success('학원 정보를 저장했습니다.')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    saving.value = false
  }
}
function exportAll() {
  message.info('전체 데이터 내보내기를 시작했습니다. 완료되면 이메일로 다운로드 링크를 보냅니다. (감사 로그 기록)')
}
</script>

<template>
  <div class="page">
    <PageHeader title="학원 정보" description="학원 기본 정보, 결제선생·AI 연동, 대시보드 바로가기, 데이터 관리" />
    <section v-if="profile" class="card rise">
      <NTabs v-model:value="tab" type="line" animated>
        <NTabPane name="info">
          <template #tab><School :size="15" style="margin-right: 6px" />학원 정보</template>
          <div class="info-layout">
            <div class="logo-box">
              <div class="logo"><img :src="logo" alt="학원 로고" width="72" height="72" /></div>
              <NButton size="small" secondary>로고 변경</NButton>
            </div>
            <NForm label-placement="top" class="form">
              <NFormItem label="학원 이름"><NInput v-model:value="profile.name" /></NFormItem>
              <NFormItem label="지점"><NInput v-model:value="profile.branch" /></NFormItem>
              <NFormItem label="대표자"><NInput v-model:value="profile.owner" /></NFormItem>
              <NFormItem label="대표 전화"><NInput v-model:value="profile.phone" /></NFormItem>
              <NFormItem label="사업자등록번호"><NInput v-model:value="profile.businessNo" /></NFormItem>
              <NFormItem label="학원 등록번호"><NInput v-model:value="profile.academyRegNo" /></NFormItem>
              <NFormItem label="주소" class="full"><NInput v-model:value="profile.address" /></NFormItem>
            </NForm>
          </div>
          <div class="actions"><NButton type="primary" :loading="saving" @click="save">저장</NButton></div>
        </NTabPane>
        <NTabPane name="payssam">
          <template #tab><CreditCard :size="15" style="margin-right: 6px" />결제선생</template>
          <PaySsamPanel />
        </NTabPane>
        <NTabPane name="ai">
          <template #tab><Bot :size="15" style="margin-right: 6px" />AI 연동</template>
          <AcademyLlmPanel />
        </NTabPane>
        <NTabPane name="ai-agent">
          <template #tab><MessageSquareText :size="15" style="margin-right: 6px" />AI 에이전트</template>
          <AgentPresetPanel />
          <div class="agent-divider" />
          <ReportPromptPanel />
        </NTabPane>
        <NTabPane name="shortcuts">
          <template #tab><LayoutGrid :size="15" style="margin-right: 6px" />대시보드 바로가기</template>
          <DashboardShortcutPanel />
        </NTabPane>
        <NTabPane name="data">
          <template #tab><Download :size="15" style="margin-right: 6px" />데이터 관리</template>
          <div class="data-box">
            <h3>전체 데이터 내보내기</h3>
            <p class="muted">학생·보호자·수강·출결·청구·수납 데이터를 CSV/Excel로 내려받습니다. 해지 후에도 30일 동안 내려받을 수 있으며, 이후에는 모든 데이터가 파기됩니다.</p>
            <NButton type="primary" @click="exportAll"><template #icon><Download :size="16" /></template>내보내기 요청</NButton>
          </div>
        </NTabPane>
      </NTabs>
    </section>
  </div>
</template>

<style scoped>
.info-layout {
  display: grid;
  grid-template-columns: 160px 1fr;
  gap: 24px;
  padding-top: 8px;
}
.logo-box {
  display: grid;
  gap: 10px;
  justify-items: center;
  align-content: start;
}
.logo {
  width: 120px;
  height: 120px;
  border-radius: 28px;
  display: grid;
  place-items: center;
  background: var(--surface-2);
  border: 1px dashed var(--border-strong);
}
.form {
  display: grid;
  grid-template-columns: 1fr 1fr;
  column-gap: 16px;
}
.full {
  grid-column: span 2;
}
.actions {
  display: flex;
  justify-content: flex-end;
}
.data-box {
  max-width: 560px;
  padding: 8px 0;
}
.data-box h3 {
  margin: 8px 0;
}
@media (max-width: 800px) {
  .info-layout,
  .form {
    grid-template-columns: 1fr;
  }
  .full {
    grid-column: auto;
  }
}
.agent-divider {
  height: 1px;
  margin: 22px 0;
  background: rgba(127, 136, 163, 0.2);
}
</style>

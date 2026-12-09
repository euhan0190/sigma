<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { NButton, NRadio, NRadioGroup, NSkeleton, useMessage } from 'naive-ui'
import { Save } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import { getCheckinSetting, saveCheckinSetting, type CheckinSetting, type StudyOnCheckout } from '@/api/checkin'
import { useAppStore } from '@/stores/app'

/** 학원 설정 > 출결 설정: 출결 등록 앱(키오스크) 동작 */
const app = useAppStore()
const message = useMessage()
const canWrite = computed(() => app.can('SETTINGS_WRITE'))
const saved = ref<CheckinSetting | null>(null)
const form = ref<CheckinSetting>({ studyOnCheckout: 'REQUIRED' })
const saving = ref(false)

const STUDY_OPTIONS: { value: StudyOnCheckout; label: string; desc: string }[] = [
  { value: 'REQUIRED', label: '필수', desc: "진도표가 있는 학생은 '오늘 학습'을 등록해야 하원할 수 있습니다." },
  { value: 'OPTIONAL', label: '선택', desc: "'오늘 학습' 탭은 보이지만, 등록하지 않아도 바로 하원할 수 있습니다." },
  { value: 'OFF', label: '사용 안 함', desc: "'오늘 학습' 탭을 숨기고 등원·하원만 받습니다." },
]

onMounted(async () => {
  try {
    saved.value = await getCheckinSetting()
    form.value = { ...saved.value }
  } catch (e) {
    message.error(e instanceof Error ? e.message : '설정을 불러오지 못했습니다.')
  }
})

const dirty = computed(() => !!saved.value && saved.value.studyOnCheckout !== form.value.studyOnCheckout)

async function save() {
  saving.value = true
  try {
    saved.value = await saveCheckinSetting(form.value)
    form.value = { ...saved.value }
    message.success('출결 설정을 저장했습니다. 출결 등록 앱에서 다음 학생부터 적용됩니다.')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <div class="page">
    <PageHeader title="출결 설정" description="출결 등록 앱(키오스크)에서 등원·하원할 때의 동작을 정합니다." />
    <section class="card rise">
      <h3 class="card-title">하원 시 학습 등록</h3>
      <p class="card-sub muted">학생이 하원할 때 오늘 공부한 진도(진도표 항목·문제집)를 등록하게 할지 정합니다.</p>
      <NSkeleton v-if="!saved" text :repeat="3" />
      <NRadioGroup v-else v-model:value="form.studyOnCheckout" :disabled="!canWrite" class="options">
        <label v-for="o in STUDY_OPTIONS" :key="o.value" class="option" :class="{ on: form.studyOnCheckout === o.value }">
          <NRadio :value="o.value" />
          <span>
            <strong>{{ o.label }}</strong>
            <span class="muted desc">{{ o.desc }}</span>
          </span>
        </label>
      </NRadioGroup>
      <div class="actions">
        <NButton type="primary" :loading="saving" :disabled="!canWrite || !dirty" @click="save">
          <template #icon><Save :size="16" /></template>저장
        </NButton>
      </div>
    </section>
  </div>
</template>

<style scoped>
.card {
  max-width: 760px;
}
.desc {
  font-size: 13px;
}
.options {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-top: 14px;
  width: 100%;
}
.option {
  display: flex;
  gap: 10px;
  align-items: flex-start;
  padding: 12px 14px;
  border: 1px solid var(--border);
  border-radius: 10px;
  cursor: pointer;
}
.option.on {
  border-color: var(--brand);
}
.option > span {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.actions {
  margin-top: 16px;
  display: flex;
  justify-content: flex-end;
}
</style>

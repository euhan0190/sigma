<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { NAlert, NButton, NCheckbox, NCheckboxGroup, NDrawer, NDrawerContent, NEmpty, NForm, NFormItem, NInput, NInputNumber, NProgress, NRadioButton, NRadioGroup, NSelect, NSpin, NTabPane, NTabs, useMessage } from 'naive-ui'
import { FileUp, Sparkles, X } from '@lucide/vue'
import { listSubjectsAndRooms } from '@/api/academy'
import { generateWorksheet, getAiStatus, LEVEL_LABEL, listCurriculum, QUESTION_TYPE_LABEL, type AiStatus, type CurriculumUnit, type Level, type QuestionType } from '@/api/aiWorksheet'
import { GRADES } from '@/utils/labels'
import { num } from '@/utils/format'

/** 새 학습지: 교과과정 단원 또는 첨부 파일로 AI 문항 생성 → 생성되면 학습지 상세로 이동 */
const show = defineModel<boolean>('show', { required: true })
const router = useRouter()
const message = useMessage()

const status = ref<AiStatus | null>(null)
const subjects = ref<{ label: string; value: string }[]>([])
const units = ref<CurriculumUnit[]>([])
const form = ref({
  mode: 'CURRICULUM' as 'CURRICULUM' | 'FILE',
  subjectId: '',
  grade: '중1',
  unitIds: [] as string[],
  count: 10,
  level: 'MIXED' as Level,
  types: ['MULTIPLE_CHOICE', 'SHORT_ANSWER'] as QuestionType[],
  title: '',
  instructions: '',
})
const file = ref<File | null>(null)
const busy = ref(false)
const MAX_FILE = 10 * 1024 * 1024
const ACCEPT = '.pdf,.png,.jpg,.jpeg,.webp,.txt,application/pdf,image/png,image/jpeg,image/webp,text/plain'

watch(show, async (v) => {
  if (!v) return
  status.value = null
  const [s, setup] = await Promise.all([getAiStatus().catch((e: unknown) => ({ available: false, keySource: null, message: e instanceof Error ? e.message : 'AI 상태를 확인하지 못했습니다.' }) as AiStatus), listSubjectsAndRooms()])
  status.value = s
  subjects.value = setup.subjects.map((x) => ({ label: x.name, value: x.id }))
  if (!subjects.value.some((o) => o.value === form.value.subjectId)) form.value.subjectId = setup.subjects.find((x) => x.name === '수학')?.id ?? subjects.value[0]?.value ?? ''
})
watch(
  () => [form.value.subjectId, show.value] as const,
  async ([id, open]) => {
    if (open && id) units.value = await listCurriculum(id)
  },
)
const gradeUnits = computed(() => units.value.filter((u) => u.grade === form.value.grade).sort((a, b) => (a.semester ?? 0) - (b.semester ?? 0) || a.sortOrder - b.sortOrder))
watch(
  () => [form.value.subjectId, form.value.grade],
  () => (form.value.unitIds = []),
)

const usage = computed(() => (status.value?.keySource === 'PLATFORM' ? (status.value.usage ?? null) : null))
function goSettings() {
  show.value = false
  router.push({ path: '/settings', query: { tab: 'ai' } })
}
const usagePct = computed(() => (usage.value?.includedTokens ? Math.min(100, Math.round((usage.value.usedTokens / usage.value.includedTokens) * 100)) : 0))
const k = (tokens: number) => `${num(Math.round(tokens / 1000))}K`

function pick(e: Event) {
  const f = (e.target as HTMLInputElement).files?.[0] ?? null
  ;(e.target as HTMLInputElement).value = ''
  if (!f) return
  if (f.size > MAX_FILE) return message.warning('파일은 10MB 이하만 첨부할 수 있습니다.')
  if (f.type.startsWith('image/') && status.value && !status.value.supportsImages) return message.warning(`${status.value.providerLabel ?? '현재 AI'}는 이미지 분석을 지원하지 않습니다. PDF나 텍스트 파일을 올리세요.`)
  file.value = f
}

const canSubmit = computed(() => {
  const f = form.value
  if (!status.value?.available || usage.value?.blocked) return false
  if (!f.subjectId || !f.grade || !f.types.length || f.count < 1) return false
  return f.mode === 'CURRICULUM' ? f.unitIds.length > 0 : !!file.value
})

async function submit() {
  if (!canSubmit.value) return
  busy.value = true
  try {
    const w = await generateWorksheet({ ...form.value, file: file.value })
    message.success(`${w.questions.length}문항을 만들었습니다. 확인·수정한 뒤 학생에게 보내세요.`)
    show.value = false
    file.value = null
    router.push(`/learning/worksheets/${w.id}`)
  } catch (e) {
    message.error(e instanceof Error ? e.message : '문항을 만들지 못했습니다.')
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <NDrawer v-model:show="show" width="min(560px, 100vw)" placement="right" :mask-closable="!busy" :close-on-esc="!busy">
    <NDrawerContent title="AI 문제 생성" :closable="!busy">
      <NSpin :show="busy">
        <template #description>
          <div class="spin-text">
            <strong>AI가 문항을 만들고 있습니다</strong>
            <span>문항 수와 첨부 파일에 따라 1~2분 걸릴 수 있습니다. 창을 닫지 마세요.</span>
          </div>
        </template>

        <div v-if="!status" class="muted loading">AI 연동 상태를 확인하는 중…</div>
        <template v-else>
          <NAlert v-if="!status.available" type="warning" :bordered="false" class="block">
            {{ status.message ?? 'AI 문제 생성을 쓸 수 없습니다.' }}
            <div class="alert-link"><NButton size="tiny" @click="goSettings">학원 설정 &gt; AI 연동</NButton></div>
          </NAlert>
          <div v-else class="ai-head">
            <div class="row">
              <Sparkles :size="16" class="brand" />
              <span class="small">{{ status.providerLabel }} · <code>{{ status.model }}</code></span>
              <span class="key-badge" :class="{ own: status.keySource === 'TENANT' }">{{ status.keySource === 'TENANT' ? '학원 키 사용' : '운영사 공용 AI' }}</span>
            </div>
            <div v-if="status.keySource === 'TENANT'" class="muted tiny">학원 설정 &gt; AI 연동에 등록한 학원 키로 만듭니다. 사용료는 공급자에 직접 청구됩니다.</div>
            <div v-else-if="usage" class="usage">
              <div class="between small">
                <span>이번 달 AI 사용량</span>
                <span class="num">{{ k(usage.usedTokens) }} / {{ usage.includedTokens === null ? '무제한' : k(usage.includedTokens) }} 토큰</span>
              </div>
              <NProgress v-if="usage.includedTokens" type="line" :percentage="usagePct" :show-indicator="false" :status="usage.blocked ? 'error' : usagePct >= 80 ? 'warning' : 'success'" :height="6" />
              <div class="muted tiny">
                <template v-if="usage.blocked">이번 달 사용량을 모두 써서 다음 달 1일까지 생성할 수 없습니다.</template>
                <template v-else-if="usage.overagePolicy === 'BLOCK'">포함량을 다 쓰면 다음 달까지 생성이 멈춥니다.</template>
                <template v-else>포함량을 넘으면 초과분이 요금에 더해집니다{{ usage.overageTokens ? ` (현재 초과 ${k(usage.overageTokens)})` : '' }}.</template>
              </div>
            </div>
          </div>

          <NTabs v-model:value="form.mode" type="segment" class="block">
            <NTabPane name="CURRICULUM" tab="교과과정 선택" />
            <NTabPane name="FILE" tab="파일 첨부" :disabled="!status.supportsFiles" />
          </NTabs>

          <NForm label-placement="top" :show-require-mark="false">
            <div class="two">
              <NFormItem label="과목"><NSelect v-model:value="form.subjectId" :options="subjects" /></NFormItem>
              <NFormItem label="학년"><NSelect v-model:value="form.grade" :options="GRADES" /></NFormItem>
            </div>

            <NFormItem v-if="form.mode === 'CURRICULUM'" :label="`단원 (${form.unitIds.length}개 선택)`">
              <div class="units">
                <NEmpty v-if="!gradeUnits.length" size="small" description="이 학년의 진도표(대단원)가 없습니다.">
                  <template #extra><NButton size="tiny" @click="router.push('/learning/progress-plans')">진도표 입력</NButton></template>
                </NEmpty>
                <NCheckboxGroup v-else v-model:value="form.unitIds">
                  <div class="unit-list">
                    <NCheckbox v-for="u in gradeUnits" :key="u.id" :value="u.id" :label="u.semester ? `${u.semester}학기 · ${u.title}` : u.title" />
                  </div>
                </NCheckboxGroup>
              </div>
            </NFormItem>

            <NFormItem v-else label="분석할 파일 (PDF·이미지·텍스트, 10MB 이하)">
              <div class="file-box">
                <div v-if="file" class="file">
                  <FileUp :size="16" />
                  <span class="grow">{{ file.name }} <span class="muted">({{ Math.ceil(file.size / 1024) }}KB)</span></span>
                  <NButton quaternary circle size="tiny" aria-label="파일 빼기" @click="file = null"><X :size="14" /></NButton>
                </div>
                <label v-else class="drop">
                  <input type="file" :accept="ACCEPT" hidden @change="pick" />
                  <FileUp :size="20" />
                  <span>교재·기출 문제·학습지 파일을 선택하세요</span>
                  <span class="muted tiny">AI가 내용을 분석해 비슷한 유형의 문항을 새로 만듭니다{{ status.supportsImages ? '' : ' (현재 AI는 이미지 미지원)' }}</span>
                </label>
              </div>
            </NFormItem>

            <div class="two">
              <NFormItem label="문항 수"><NInputNumber v-model:value="form.count" :min="1" :max="30" style="width: 100%" /></NFormItem>
              <NFormItem label="난이도">
                <NRadioGroup v-model:value="form.level" size="small">
                  <NRadioButton v-for="(label, key) in LEVEL_LABEL" :key="key" :value="key" :label="label" />
                </NRadioGroup>
              </NFormItem>
            </div>
            <NFormItem label="문항 유형">
              <NCheckboxGroup v-model:value="form.types">
                <div class="row">
                  <NCheckbox v-for="(label, key) in QUESTION_TYPE_LABEL" :key="key" :value="key" :label="label" />
                </div>
              </NCheckboxGroup>
            </NFormItem>
            <NFormItem label="제목 (비우면 AI가 지음)"><NInput v-model:value="form.title" maxlength="100" placeholder="예: 중1 일차방정식 단원평가" /></NFormItem>
            <NFormItem label="추가 요청 (선택)">
              <NInput v-model:value="form.instructions" type="textarea" :rows="3" maxlength="500" show-count placeholder="예: 서술형은 실생활 문제로, 객관식 보기는 5개로" />
            </NFormItem>
          </NForm>
        </template>
      </NSpin>

      <template #footer>
        <div class="row" style="justify-content: flex-end; width: 100%">
          <NButton :disabled="busy" @click="show = false">취소</NButton>
          <NButton type="primary" :loading="busy" :disabled="!canSubmit" @click="submit"><template #icon><Sparkles :size="15" /></template>문항 만들기</NButton>
        </div>
      </template>
    </NDrawerContent>
  </NDrawer>
</template>

<style scoped>
.loading {
  padding: 24px 0;
}
.block {
  margin-bottom: 14px;
}
.ai-head {
  padding: 12px 14px;
  border-radius: 12px;
  background: var(--surface-2);
  margin-bottom: 14px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.brand {
  color: var(--brand);
}
.key-badge {
  margin-left: auto;
  font-size: 11px;
  font-weight: 700;
  padding: 2px 8px;
  border-radius: 999px;
  color: var(--text-2);
  background: var(--surface);
  border: 1px solid var(--border);
}
.key-badge.own {
  color: var(--good);
  border-color: var(--good);
}
.alert-link {
  margin-top: 6px;
}
.usage {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.small {
  font-size: 13px;
}
.tiny {
  font-size: 11.5px;
}
.two {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
}
.units {
  width: 100%;
  max-height: 240px;
  overflow: auto;
  padding: 8px 10px;
  border: 1px solid var(--border);
  border-radius: 10px;
}
.unit-list {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 6px 12px;
}
.file-box {
  width: 100%;
}
.drop {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 6px;
  padding: 22px 12px;
  border: 1.5px dashed var(--border);
  border-radius: 12px;
  cursor: pointer;
  text-align: center;
  color: var(--text-2);
}
.drop:hover {
  border-color: var(--brand);
}
.file {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 12px;
  border: 1px solid var(--border);
  border-radius: 10px;
}
.grow {
  flex: 1;
  min-width: 0;
  word-break: break-all;
}
.spin-text {
  display: flex;
  flex-direction: column;
  gap: 4px;
  text-align: center;
  font-size: 13px;
}
@media (max-width: 560px) {
  .two,
  .unit-list {
    grid-template-columns: 1fr;
  }
}
</style>

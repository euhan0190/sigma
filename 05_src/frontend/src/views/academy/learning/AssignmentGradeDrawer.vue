<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { NAlert, NButton, NDrawer, NDrawerContent, NInput, NInputNumber, NSpin, useMessage } from 'naive-ui'
import { Check, X } from '@lucide/vue'
import StatusBadge from '@/components/StatusBadge.vue'
import AuthFile from '@/components/AuthFile.vue'
import { ASSIGNMENT_STATUS, getAssignment, getWorksheetFile, gradeAssignment, QUESTION_TYPE_LABEL, type AssignmentDetail } from '@/api/aiWorksheet'
import { date } from '@/utils/format'

/** 제출 답안 확인·채점 (문항별 점수 + 피드백) */
const props = defineProps<{ assignmentId: string | null }>()
const emit = defineEmits<{ graded: []; close: [] }>()
const message = useMessage()
const detail = ref<AssignmentDetail | null>(null)
const scores = ref<Record<string, number | null>>({})
const feedback = ref('')
const saving = ref(false)

watch(
  () => props.assignmentId,
  async (id) => {
    detail.value = null
    if (!id) return
    try {
      const d = await getAssignment(id)
      detail.value = d
      scores.value = Object.fromEntries(d.questions.map((q) => [q.id, q.response?.score ?? (q.response?.isCorrect === true ? q.points : q.response?.isCorrect === false ? 0 : null)]))
      feedback.value = d.feedback ?? ''
    } catch (e) {
      message.error(e instanceof Error ? e.message : '제출 내역을 불러오지 못했습니다.')
      emit('close')
    }
  },
  { immediate: true },
)

const total = computed(() => Object.values(scores.value).reduce<number>((s, v) => s + (v ?? 0), 0))
const ungraded = computed(() => Object.values(scores.value).filter((v) => v === null).length)

function answerText(q: AssignmentDetail['questions'][number]) {
  const t = q.response?.answerText
  if (!t) return '(답 없음)'
  if (q.type === 'MULTIPLE_CHOICE' && q.choices) return `${t}번 ${q.choices[Number(t) - 1] ?? ''}`
  return t
}
function correctText(q: AssignmentDetail['questions'][number]) {
  if (q.type === 'MULTIPLE_CHOICE' && q.choices) return `${q.answer}번 ${q.choices[Number(q.answer) - 1] ?? ''}`
  return q.answer.split('|').join(' 또는 ')
}

async function save() {
  const d = detail.value!
  if (ungraded.value) return message.warning(`점수를 입력하지 않은 문항이 ${ungraded.value}개 있습니다.`)
  saving.value = true
  try {
    detail.value = await gradeAssignment(d.id, { scores: d.questions.map((q) => ({ questionId: q.id, score: scores.value[q.id] ?? 0 })), feedback: feedback.value.trim() || null })
    message.success(`${d.studentName} 학생 채점을 저장했습니다. (${total.value}/${d.maxScore}점) 학부모 포털에 결과가 보입니다.`)
    emit('graded')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '채점을 저장하지 못했습니다.')
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <NDrawer :show="!!assignmentId" width="min(720px, 100vw)" placement="right" @update:show="(v: boolean) => !v && emit('close')">
    <NDrawerContent :title="detail ? `${detail.studentName} · ${detail.worksheetTitle}` : '제출 답안'" closable>
      <NSpin :show="!detail">
        <template v-if="detail">
          <div class="meta">
            <StatusBadge :tone="ASSIGNMENT_STATUS[detail.status].tone" :label="ASSIGNMENT_STATUS[detail.status].label" />
            <span class="muted">{{ detail.answerMode === 'TEXT' ? '글자 답' : '사진 제출' }}</span>
            <span v-if="detail.submittedAt" class="muted">제출 {{ date(detail.submittedAt, 'M/D HH:mm') }}</span>
            <span v-if="detail.autoGraded" class="muted">· 자동 채점</span>
          </div>
          <NAlert v-if="detail.status === 'SENT'" type="default" :bordered="false" class="block">아직 제출하지 않았습니다.</NAlert>

          <div v-if="detail.files.length" class="files block">
            <div class="label">첨부 사진 {{ detail.files.length }}장</div>
            <div class="thumbs">
              <AuthFile v-for="f in detail.files" :key="f.id" :file-name="f.fileName" :content-type="f.contentType" :load="() => getWorksheetFile(f.id)" />
            </div>
          </div>

          <ol class="qs">
            <li v-for="q in detail.questions" :key="q.id" class="q" :class="{ ok: q.response?.isCorrect === true, bad: q.response?.isCorrect === false }">
              <div class="between">
                <span class="q-no">{{ q.no }}. {{ QUESTION_TYPE_LABEL[q.type] }} · {{ q.points }}점</span>
                <span v-if="q.response?.isCorrect === true" class="mark ok"><Check :size="14" />정답</span>
                <span v-else-if="q.response?.isCorrect === false" class="mark bad"><X :size="14" />오답</span>
              </div>
              <div class="stem">{{ q.stem }}</div>
              <ol v-if="q.choices" class="choices">
                <li v-for="(c, i) in q.choices" :key="i" :class="{ correct: String(i + 1) === q.answer }">{{ c }}</li>
              </ol>
              <div v-if="detail.status !== 'SENT'" class="answers">
                <div><span class="k">학생 답</span><span class="v">{{ detail.answerMode === 'IMAGE' && !q.response?.answerText ? '(사진 참고)' : answerText(q) }}</span></div>
                <div><span class="k">정답</span><span class="v">{{ correctText(q) }}</span></div>
                <div v-if="q.explanation" class="muted expl">{{ q.explanation }}</div>
              </div>
              <div v-if="detail.status !== 'SENT'" class="score row">
                <span class="k">점수</span>
                <NInputNumber v-model:value="scores[q.id]" size="small" :min="0" :max="q.points" :precision="1" placeholder="채점" style="width: 110px" />
                <span class="muted">/ {{ q.points }}</span>
                <NButton size="tiny" quaternary @click="scores[q.id] = q.points">만점</NButton>
                <NButton size="tiny" quaternary @click="scores[q.id] = 0">0점</NButton>
              </div>
            </li>
          </ol>

          <div v-if="detail.status !== 'SENT'" class="block">
            <div class="label">선생님 피드백 (학부모 포털에 보임)</div>
            <NInput v-model:value="feedback" type="textarea" :rows="3" maxlength="1000" show-count placeholder="잘한 점, 보완할 점" />
          </div>
        </template>
      </NSpin>
      <template v-if="detail && detail.status !== 'SENT'" #footer>
        <div class="between" style="width: 100%">
          <span>합계 <b class="num">{{ total }}</b> / {{ detail.maxScore }}점<span v-if="ungraded" class="muted"> · 미채점 {{ ungraded }}문항</span></span>
          <NButton type="primary" :loading="saving" @click="save">{{ detail.status === 'GRADED' ? '채점 수정' : '채점 완료' }}</NButton>
        </div>
      </template>
    </NDrawerContent>
  </NDrawer>
</template>

<style scoped>
.meta {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  font-size: 13px;
  margin-bottom: 12px;
}
.block {
  margin-bottom: 14px;
}
.label {
  font-size: 13px;
  font-weight: 600;
  margin-bottom: 6px;
}
.thumbs {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}
.qs {
  list-style: none;
  padding: 0;
  margin: 0 0 14px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.q {
  border: 1px solid var(--border);
  border-left: 4px solid var(--border);
  border-radius: 12px;
  padding: 12px 14px;
}
.q.ok {
  border-left-color: var(--good);
}
.q.bad {
  border-left-color: var(--critical);
}
.q-no {
  font-size: 12px;
  font-weight: 700;
  color: var(--text-3);
}
.mark {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  font-size: 12px;
  font-weight: 700;
}
.mark.ok {
  color: var(--good);
}
.mark.bad {
  color: var(--critical);
}
.stem {
  white-space: pre-wrap;
  margin: 6px 0;
  line-height: 1.6;
}
.choices {
  margin: 0 0 6px;
  padding-left: 22px;
  font-size: 14px;
}
.choices li.correct {
  font-weight: 700;
  color: var(--good);
}
.answers {
  background: var(--surface-2);
  border-radius: 8px;
  padding: 8px 10px;
  font-size: 13px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.k {
  display: inline-block;
  width: 52px;
  color: var(--text-3);
  font-size: 12px;
}
.v {
  white-space: pre-wrap;
}
.expl {
  white-space: pre-wrap;
  font-size: 12px;
}
.score {
  margin-top: 8px;
}
</style>

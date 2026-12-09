<script setup lang="ts">
import { computed, h, onMounted, ref } from 'vue'
import { onBeforeRouteLeave, useRoute, useRouter } from 'vue-router'
import { useAiEnabled } from '@/composables/useAiEnabled'
import { NAlert, NButton, NDataTable, NEmpty, NInput, NInputNumber, NPopconfirm, NRadio, NSelect, NSpin, NTabPane, NTabs, useDialog, useMessage, type DataTableColumns } from 'naive-ui'
import { ArrowDown, ArrowUp, ChevronLeft, Copy, Plus, Send, Trash2, X } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import {
  ASSIGNMENT_STATUS,
  cancelAssignment,
  copyWorksheet,
  deleteWorksheet,
  getWorksheet,
  LEVEL_LABEL,
  listWorksheetAssignments,
  QUESTION_TYPE_LABEL,
  saveWorksheet,
  type AssignmentRow,
  type Question,
  type QuestionType,
  type WorksheetDetail,
} from '@/api/aiWorksheet'
import { date } from '@/utils/format'
import WorksheetSendDrawer from './WorksheetSendDrawer.vue'
import AssignmentGradeDrawer from './AssignmentGradeDrawer.vue'

/** 학습지 상세: 문항 확인·수정 → 학생에게 보내기 → 보낸 현황·채점 */
const route = useRoute()
const router = useRouter()
/** AI 키가 꺼져 있으면 복사·보내기를 막는다 (보기·채점은 그대로) */
const { aiEnabled } = useAiEnabled()
const message = useMessage()
const dialog = useDialog()
const ws = ref<WorksheetDetail | null>(null)
const title = ref('')
const questions = ref<Question[]>([])
const saved = ref('')
const saving = ref(false)
const tab = ref<'questions' | 'assignments'>(route.query.tab === 'assignments' ? 'assignments' : 'questions')
const assignments = ref<AssignmentRow[]>([])
const sending = ref(false)
const grading = ref<string | null>(null)

const id = computed(() => String(route.params.id))
const locked = computed(() => (ws.value?.sentCount ?? 0) > 0)
const snapshot = () => JSON.stringify({ t: title.value, q: questions.value })
const dirty = computed(() => !!ws.value && saved.value !== snapshot())
const totalPoints = computed(() => questions.value.reduce((s, q) => s + (q.points || 0), 0))

function apply(w: WorksheetDetail) {
  ws.value = w
  title.value = w.title
  questions.value = JSON.parse(JSON.stringify(w.questions))
  saved.value = snapshot()
}
async function load() {
  try {
    apply(await getWorksheet(id.value))
    assignments.value = await listWorksheetAssignments(id.value)
  } catch (e) {
    message.error(e instanceof Error ? e.message : '학습지를 불러오지 못했습니다.')
    router.replace('/learning/worksheets')
  }
}
onMounted(load)
onBeforeRouteLeave(() => (dirty.value ? window.confirm('저장하지 않은 수정 내용이 있습니다. 나갈까요?') : true))

const TYPES = Object.entries(QUESTION_TYPE_LABEL).map(([value, label]) => ({ value, label }))
const LEVELS = (['EASY', 'MEDIUM', 'HARD'] as const).map((v) => ({ value: v, label: LEVEL_LABEL[v] }))

function changeType(q: Question, type: QuestionType) {
  q.type = type
  if (type === 'MULTIPLE_CHOICE') {
    q.choices = q.choices?.length ? q.choices : ['', '', '', '', '']
    if (!/^[1-5]$/.test(q.answer)) q.answer = '1'
  } else {
    q.choices = null
    if (/^[1-5]$/.test(q.answer)) q.answer = ''
  }
  if (type === 'ESSAY' && q.points < 2) q.points = 2
}
function addQuestion() {
  questions.value.push({ type: 'MULTIPLE_CHOICE', stem: '', choices: ['', '', '', '', ''], answer: '1', explanation: '', level: 'MEDIUM', points: 1 })
}
function move(i: number, dir: -1 | 1) {
  const list = questions.value
  const j = i + dir
  if (j < 0 || j >= list.length) return
  ;[list[i], list[j]] = [list[j]!, list[i]!]
}
function removeChoice(q: Question, i: number) {
  q.choices!.splice(i, 1)
  const ans = Number(q.answer)
  if (ans === i + 1) q.answer = '1'
  else if (ans > i + 1) q.answer = String(ans - 1)
}

function validate(): string | null {
  if (!title.value.trim()) return '제목을 입력하세요.'
  if (!questions.value.length) return '문항이 하나 이상 있어야 합니다.'
  for (const [i, q] of questions.value.entries()) {
    const n = `${i + 1}번`
    if (!q.stem.trim()) return `${n} 문제를 입력하세요.`
    if (q.type === 'MULTIPLE_CHOICE') {
      if (!q.choices || q.choices.length < 2 || q.choices.some((c) => !c.trim())) return `${n} 보기를 모두 입력하세요.`
      if (!(Number(q.answer) >= 1 && Number(q.answer) <= q.choices.length)) return `${n} 정답 보기를 고르세요.`
    } else if (!q.answer.trim()) return `${n} 정답(모범 답안)을 입력하세요.`
  }
  return null
}
async function save() {
  const err = validate()
  if (err) return message.warning(err)
  saving.value = true
  try {
    apply(await saveWorksheet(id.value, { title: title.value.trim(), questions: questions.value.map((q) => ({ ...q, stem: q.stem.trim(), answer: q.answer.trim(), choices: q.choices?.map((c) => c.trim()) ?? null })) }))
    message.success('학습지를 저장했습니다.')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    saving.value = false
  }
}

async function copy() {
  try {
    const c = await copyWorksheet(id.value)
    message.success('복사본을 만들었습니다. 문항을 고친 뒤 보내세요.')
    saved.value = snapshot()
    await router.push(`/learning/worksheets/${c.id}`)
    await load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '복사하지 못했습니다.')
  }
}
function remove() {
  dialog.warning({
    title: '학습지 삭제',
    content: `'${ws.value!.title}' 학습지를 삭제할까요? 아직 제출하지 않은 학생에게 보낸 것도 함께 취소됩니다.`,
    positiveText: '삭제',
    negativeText: '취소',
    onPositiveClick: async () => {
      try {
        await deleteWorksheet(id.value)
        saved.value = snapshot()
        message.success('학습지를 삭제했습니다.')
        router.replace('/learning/worksheets')
      } catch (e) {
        message.error(e instanceof Error ? e.message : '삭제하지 못했습니다.')
      }
    },
  })
}
function openSend() {
  if (dirty.value) return message.warning('수정한 내용을 먼저 저장하세요.')
  sending.value = true
}
async function afterSend() {
  await load()
  tab.value = 'assignments'
}
async function cancel(a: AssignmentRow) {
  try {
    await cancelAssignment(a.id)
    message.success(`${a.studentName} 학생에게 보낸 것을 취소했습니다.`)
    await load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '취소하지 못했습니다.')
  }
}

const assignmentColumns: DataTableColumns<AssignmentRow> = [
  { title: '학생', key: 'studentName', render: (r) => `${r.studentName} (${r.grade})` },
  { title: '상태', key: 'status', width: 110, render: (r) => h(StatusBadge, { tone: ASSIGNMENT_STATUS[r.status].tone, label: ASSIGNMENT_STATUS[r.status].label }) },
  { title: '방식', key: 'answerMode', width: 80, render: (r) => (r.answerMode === 'TEXT' ? '글자 답' : '사진') },
  { title: '보낸 날', key: 'sentAt', width: 90, render: (r) => date(r.sentAt, 'M/D') },
  { title: '기한', key: 'dueOn', width: 80, render: (r) => (r.dueOn ? date(r.dueOn, 'M/D') : '-') },
  { title: '제출', key: 'submittedAt', width: 100, render: (r) => (r.submittedAt ? date(r.submittedAt, 'M/D HH:mm') : '-') },
  { title: '점수', key: 'score', width: 90, render: (r) => (r.score === null ? '-' : `${r.score}/${r.maxScore}`) },
  {
    title: '',
    key: 'actions',
    width: 100,
    render: (r) =>
      r.status === 'SENT'
        ? h(NPopconfirm, { onPositiveClick: () => cancel(r) }, { trigger: () => h(NButton, { size: 'tiny', quaternary: true }, () => '보내기 취소'), default: () => '이 학생에게 보낸 학습지를 취소할까요?' })
        : h(NButton, { size: 'tiny', type: r.status === 'SUBMITTED' ? 'primary' : 'default', secondary: true, onClick: () => (grading.value = r.id) }, () => (r.status === 'SUBMITTED' ? '채점하기' : '답안 보기')),
  },
]
</script>

<template>
  <div class="page">
    <NSpin :show="!ws">
      <template v-if="ws">
        <NButton text class="back" @click="router.push('/learning/worksheets')"><template #icon><ChevronLeft :size="15" /></template>AI 학습지 목록</NButton>
        <PageHeader :title="ws.title" :description="`${ws.subjectName} · ${ws.grade} · ${LEVEL_LABEL[ws.level]} · ${questions.length}문항 ${totalPoints}점`">
          <NButton secondary :disabled="aiEnabled === false" @click="copy"><template #icon><Copy :size="15" /></template>복사</NButton>
          <NButton secondary type="error" @click="remove"><template #icon><Trash2 :size="15" /></template>삭제</NButton>
          <NButton type="primary" :disabled="aiEnabled === false" @click="openSend"><template #icon><Send :size="15" /></template>학생에게 보내기</NButton>
        </PageHeader>
        <NAlert v-if="aiEnabled === false" type="warning" class="ai-off" title="AI 연동이 꺼져 있어 이 학습지를 복사하거나 보낼 수 없습니다">
          학원 설정 &gt; AI 연동에서 API 키를 켜면 다시 쓸 수 있습니다. 이미 받은 답안은 '보낸 현황'과 제출·채점에서 계속 채점할 수 있습니다.
        </NAlert>

        <section class="card rise info">
          <div><span class="k">만든 방법</span>{{ ws.source === 'FILE' ? `파일 분석 · ${ws.sourceFileName ?? ''}` : '교과과정 단원' }}</div>
          <div v-if="ws.units.length"><span class="k">단원</span>{{ ws.units.map((u) => u.title).join(', ') }}</div>
          <div v-if="ws.instructions"><span class="k">추가 요청</span>{{ ws.instructions }}</div>
          <div><span class="k">AI</span>{{ ws.provider ?? '-' }} <code v-if="ws.model">{{ ws.model }}</code></div>
          <div><span class="k">만든 사람</span>{{ ws.createdBy }} · {{ date(ws.createdAt, 'YYYY.MM.DD HH:mm') }}</div>
        </section>

        <NTabs v-model:value="tab" type="line" class="card rise tabs">
          <NTabPane name="questions" :tab="`문항 ${questions.length}`">
            <NAlert v-if="locked" type="info" :bordered="false" class="lock">이미 학생에게 보낸 학습지라 문항을 바꿀 수 없습니다. 고치려면 [복사]해서 새 학습지로 만드세요.</NAlert>
            <NAlert v-else type="default" :bordered="false" class="lock">AI가 만든 문항은 틀릴 수 있습니다. 보내기 전에 문제·정답·해설을 확인하고 필요하면 고치세요.</NAlert>

            <div v-if="!locked" class="title-edit">
              <NInput v-model:value="title" maxlength="100" placeholder="학습지 제목" />
            </div>

            <ol class="qs">
              <li v-for="(q, i) in questions" :key="i" class="q">
                <div class="q-head">
                  <span class="q-no">{{ i + 1 }}</span>
                  <template v-if="!locked">
                    <NSelect :value="q.type" size="small" :options="TYPES" style="width: 100px" @update:value="(v: QuestionType) => changeType(q, v)" />
                    <NSelect v-model:value="q.level" size="small" :options="LEVELS" style="width: 90px" placeholder="난이도" />
                    <NInputNumber v-model:value="q.points" size="small" :min="0" :max="100" style="width: 96px"><template #suffix>점</template></NInputNumber>
                    <span class="grow" />
                    <NButton quaternary circle size="tiny" aria-label="위로" :disabled="i === 0" @click="move(i, -1)"><ArrowUp :size="13" /></NButton>
                    <NButton quaternary circle size="tiny" aria-label="아래로" :disabled="i === questions.length - 1" @click="move(i, 1)"><ArrowDown :size="13" /></NButton>
                    <NButton quaternary circle size="tiny" type="error" aria-label="문항 삭제" @click="questions.splice(i, 1)"><Trash2 :size="13" /></NButton>
                  </template>
                  <span v-else class="muted small">{{ QUESTION_TYPE_LABEL[q.type] }}{{ q.level ? ` · ${LEVEL_LABEL[q.level]}` : '' }} · {{ q.points }}점</span>
                </div>

                <template v-if="locked">
                  <div class="stem">{{ q.stem }}</div>
                  <ol v-if="q.choices" class="choices">
                    <li v-for="(c, ci) in q.choices" :key="ci" :class="{ correct: String(ci + 1) === q.answer }">{{ c }}</li>
                  </ol>
                  <div class="answer"><span class="k">정답</span>{{ q.type === 'MULTIPLE_CHOICE' ? `${q.answer}번` : q.answer.split('|').join(' 또는 ') }}</div>
                  <div v-if="q.explanation" class="muted expl">{{ q.explanation }}</div>
                </template>
                <template v-else>
                  <NInput v-model:value="q.stem" type="textarea" :autosize="{ minRows: 2, maxRows: 10 }" placeholder="문제 (수식은 x^2, √2, 3/4 처럼 입력)" />
                  <div v-if="q.type === 'MULTIPLE_CHOICE'" class="choice-edit">
                    <div v-for="(_, ci) in q.choices!" :key="ci" class="row">
                      <NRadio :checked="q.answer === String(ci + 1)" :aria-label="`${ci + 1}번을 정답으로`" @update:checked="q.answer = String(ci + 1)" />
                      <span class="c-no">{{ ci + 1 }}</span>
                      <NInput v-model:value="q.choices![ci]" size="small" placeholder="보기" />
                      <NButton quaternary circle size="tiny" :disabled="q.choices!.length <= 2" aria-label="보기 삭제" @click="removeChoice(q, ci)"><X :size="13" /></NButton>
                    </div>
                    <NButton v-if="q.choices!.length < 5" size="tiny" quaternary @click="q.choices!.push('')"><template #icon><Plus :size="13" /></template>보기 추가</NButton>
                    <div class="muted small">○ 를 눌러 정답 보기를 고르세요.</div>
                  </div>
                  <NInput v-else-if="q.type === 'SHORT_ANSWER'" v-model:value="q.answer" size="small" placeholder="정답 (여러 개 인정하려면 | 로 구분. 예: 3/4|0.75)" class="mt" />
                  <NInput v-else v-model:value="q.answer" type="textarea" :autosize="{ minRows: 2, maxRows: 6 }" placeholder="모범 답안 (채점 기준)" class="mt" />
                  <NInput v-model:value="q.explanation" type="textarea" :autosize="{ minRows: 1, maxRows: 6 }" placeholder="해설 (제출 후 학부모 포털에 보임)" class="mt" />
                </template>
              </li>
            </ol>
            <NEmpty v-if="!questions.length" description="문항이 없습니다." />

            <div v-if="!locked" class="save-bar">
              <NButton @click="addQuestion"><template #icon><Plus :size="15" /></template>문항 추가</NButton>
              <span class="grow" />
              <span v-if="dirty" class="muted small">저장하지 않은 변경</span>
              <NButton type="primary" :loading="saving" :disabled="!dirty" @click="save">저장</NButton>
            </div>
          </NTabPane>

          <NTabPane name="assignments" :tab="`보낸 현황 ${assignments.length}`">
            <NEmpty v-if="!assignments.length" description="아직 보낸 학생이 없습니다.">
              <template #extra><NButton size="small" type="primary" :disabled="aiEnabled === false" @click="openSend">학생에게 보내기</NButton></template>
            </NEmpty>
            <NDataTable v-else size="small" :columns="assignmentColumns" :data="assignments" :bordered="false" :scroll-x="760" />
          </NTabPane>
        </NTabs>

        <WorksheetSendDrawer v-model:show="sending" :worksheet-id="ws.id" :grade="ws.grade" :has-essay="questions.some((q) => q.type === 'ESSAY')" @sent="afterSend" />
        <AssignmentGradeDrawer :assignment-id="grading" @close="grading = null" @graded="load" />
      </template>
    </NSpin>
  </div>
</template>

<style scoped>
.ai-off {
  margin-bottom: 16px;
}
.back {
  margin-bottom: 8px;
}
.info {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 22px;
  font-size: 13px;
  margin-bottom: 18px;
  padding: 14px 18px;
}
.k {
  color: var(--text-3);
  margin-right: 6px;
  font-size: 12px;
}
.lock {
  margin-bottom: 12px;
}
.title-edit {
  margin-bottom: 12px;
}
.qs {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.q {
  border: 1px solid var(--border);
  border-radius: 14px;
  padding: 12px 14px;
  background: var(--surface);
}
.q-head {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  margin-bottom: 8px;
}
.q-no {
  width: 26px;
  height: 26px;
  border-radius: 50%;
  display: grid;
  place-items: center;
  font-weight: 800;
  font-size: 13px;
  color: #fff;
  background: var(--brand-grad);
  flex: none;
}
.grow {
  flex: 1;
}
.small {
  font-size: 12px;
}
.stem {
  white-space: pre-wrap;
  line-height: 1.7;
}
.choices {
  margin: 6px 0;
  padding-left: 22px;
}
.choices li.correct {
  font-weight: 700;
  color: var(--good);
}
.answer {
  font-size: 13px;
  margin-top: 4px;
}
.expl {
  white-space: pre-wrap;
  font-size: 12.5px;
  margin-top: 4px;
}
.choice-edit {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin-top: 8px;
}
.c-no {
  width: 16px;
  font-size: 12px;
  color: var(--text-3);
  text-align: center;
}
.mt {
  margin-top: 8px;
}
.save-bar {
  position: sticky;
  bottom: 0;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 12px 0 2px;
  margin-top: 12px;
  background: linear-gradient(transparent, var(--surface-glass) 30%);
}
</style>

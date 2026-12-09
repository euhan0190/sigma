<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { NButton, NInput, NSpin, useDialog, useMessage } from 'naive-ui'
import { Camera, Check, ChevronLeft, ImagePlus, X } from '@lucide/vue'
import AuthFile from '@/components/AuthFile.vue'
import { getPortalPreview, listChildren } from '@/api/portal'
import { REAL_AUTH } from '@/api/client'
import { getPortalWorksheet, getPortalWorksheetFile, submitPortalWorksheet, type PortalWorksheet } from '@/api/portalWorksheet'
import { QUESTION_TYPE_LABEL } from '@/api/aiWorksheet'
import { useAppStore } from '@/stores/app'
import { usePortalChild } from './usePortalChild'
import { dayjs } from '@/utils/format'

/** 학습지 풀기·제출, 제출 후 결과(점수·정답·해설) */
const route = useRoute()
const router = useRouter()
const message = useMessage()
const dialog = useDialog()
const app = useAppStore()
const { childId, children } = usePortalChild()
const ws = ref<PortalWorksheet | null>(null)
const answers = ref<Record<string, string>>({})
const photos = ref<{ file: File; url: string }[]>([])
const submitting = ref(false)
const MAX_PHOTOS = 5
const MAX_SIZE = 10 * 1024 * 1024

/** 학원 직원의 '학부모 화면 미리보기'는 읽기 전용 */
const readOnly = computed(() => REAL_AUTH && !!getPortalPreview() && app.session?.area !== 'portal')
const solving = computed(() => ws.value?.status === 'SENT')

onMounted(async () => {
  if (!children.value.length) children.value = await listChildren()
  childId.value ??= children.value[0]?.id ?? null
  if (!childId.value) return
  try {
    ws.value = await getPortalWorksheet(childId.value, String(route.params.id))
  } catch (e) {
    message.error(e instanceof Error ? e.message : '학습지를 불러오지 못했습니다.')
    router.replace('/portal/worksheets')
  }
})
onBeforeUnmount(() => photos.value.forEach((p) => URL.revokeObjectURL(p.url)))

function addPhotos(e: Event) {
  const input = e.target as HTMLInputElement
  const files = [...(input.files ?? [])]
  input.value = ''
  for (const f of files) {
    if (photos.value.length >= MAX_PHOTOS) {
      message.warning(`사진은 ${MAX_PHOTOS}장까지 올릴 수 있어요.`)
      break
    }
    if (!f.type.startsWith('image/') && !/\.(heic|heif)$/i.test(f.name)) {
      message.warning('사진 파일만 올릴 수 있어요.')
      continue
    }
    if (f.size > MAX_SIZE) {
      message.warning(`${f.name}: 10MB 이하 사진만 올릴 수 있어요.`)
      continue
    }
    photos.value.push({ file: f, url: URL.createObjectURL(f) })
  }
}
function removePhoto(i: number) {
  URL.revokeObjectURL(photos.value[i]!.url)
  photos.value.splice(i, 1)
}

const unanswered = computed(() => (ws.value && ws.value.answerMode === 'TEXT' ? ws.value.questions.filter((q) => !answers.value[q.id]?.trim()).length : 0))

function confirmSubmit() {
  const w = ws.value!
  if (w.answerMode === 'IMAGE' && !photos.value.length) return message.warning('풀이 사진을 1장 이상 올려 주세요.')
  dialog.warning({
    title: '제출할까요?',
    content: unanswered.value ? `답하지 않은 문항이 ${unanswered.value}개 있어요. 제출하면 고칠 수 없습니다.` : '제출하면 답을 고칠 수 없습니다.',
    positiveText: '제출',
    negativeText: '더 풀기',
    onPositiveClick: submit,
  })
}
async function submit() {
  const w = ws.value!
  submitting.value = true
  try {
    const list = w.answerMode === 'TEXT' ? w.questions.map((q) => ({ questionId: q.id, answerText: answers.value[q.id]?.trim() ?? '' })).filter((a) => a.answerText) : []
    ws.value = await submitPortalWorksheet(childId.value!, w.id, list, photos.value.map((p) => p.file))
    photos.value.forEach((p) => URL.revokeObjectURL(p.url))
    photos.value = []
    window.scrollTo({ top: 0, behavior: 'smooth' })
    message.success(ws.value.status === 'GRADED' ? `제출했어요. ${ws.value.score}/${ws.value.maxScore}점이에요.` : '제출했어요. 선생님이 채점하면 점수가 보여요.')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '제출하지 못했어요. 다시 시도해 주세요.')
  } finally {
    submitting.value = false
  }
}

function choiceText(q: PortalWorksheet['questions'][number], v: string | null) {
  if (!v) return '(답 없음)'
  return q.type === 'MULTIPLE_CHOICE' && q.choices ? `${v}번 ${q.choices[Number(v) - 1] ?? ''}` : v.split('|').join(' 또는 ')
}
</script>

<template>
  <div class="solve">
    <button type="button" class="back" @click="router.push('/portal/worksheets')"><ChevronLeft :size="16" />학습지 목록</button>
    <NSpin :show="!ws">
      <template v-if="ws">
        <header class="head rise">
          <div class="muted small">{{ ws.subjectName }} · {{ ws.questions.length }}문항 · {{ ws.maxScore }}점</div>
          <h2>{{ ws.title }}</h2>
          <div v-if="solving && ws.dueOn" class="small">제출 기한 {{ dayjs(ws.dueOn).format('M월 D일 (dd)') }}</div>
          <div v-if="!solving" class="result">
            <template v-if="ws.status === 'GRADED'">
              <span class="big">{{ ws.score }}</span><span class="of">/ {{ ws.maxScore }}점</span>
            </template>
            <span v-else class="pending">제출 완료 · 선생님이 채점 중이에요</span>
          </div>
        </header>

        <div v-if="ws.feedback" class="feedback rise">
          <div class="small muted">선생님 한마디</div>
          <div>{{ ws.feedback }}</div>
        </div>

        <div v-if="solving && ws.answerMode === 'IMAGE'" class="guide rise">종이에 문제를 풀고, 풀이를 사진으로 찍어 아래에 올린 뒤 제출하세요.</div>

        <ol class="qs">
          <li v-for="q in ws.questions" :key="q.id" class="q rise" :class="{ ok: q.isCorrect === true, bad: q.isCorrect === false }">
            <div class="q-top">
              <span class="no">{{ q.no }}</span>
              <span class="muted small">{{ QUESTION_TYPE_LABEL[q.type] }} · {{ q.points }}점</span>
              <span v-if="q.isCorrect === true" class="mark ok"><Check :size="14" />정답</span>
              <span v-else-if="q.isCorrect === false" class="mark bad"><X :size="14" />오답</span>
              <span v-else-if="!solving && q.score !== null" class="mark">{{ q.score }}점</span>
            </div>
            <div class="stem">{{ q.stem }}</div>

            <!-- 풀기 -->
            <template v-if="solving && ws.answerMode === 'TEXT'">
              <div v-if="q.type === 'MULTIPLE_CHOICE' && q.choices" class="choices">
                <button
                  v-for="(c, i) in q.choices"
                  :key="i"
                  type="button"
                  class="choice"
                  :class="{ on: answers[q.id] === String(i + 1) }"
                  :disabled="readOnly"
                  @click="answers[q.id] = String(i + 1)"
                >
                  <span class="c-no">{{ i + 1 }}</span><span>{{ c }}</span>
                </button>
              </div>
              <NInput v-else-if="q.type === 'SHORT_ANSWER'" v-model:value="answers[q.id]" :disabled="readOnly" placeholder="답 입력 (분수는 3/4 처럼)" />
              <NInput v-else v-model:value="answers[q.id]" type="textarea" :disabled="readOnly" :autosize="{ minRows: 3, maxRows: 10 }" placeholder="풀이와 답을 써 주세요" />
            </template>
            <ol v-else-if="q.choices" class="choice-list">
              <li v-for="(c, i) in q.choices" :key="i" :class="{ correct: q.correctAnswer === String(i + 1), mine: q.myAnswer === String(i + 1) }">{{ c }}</li>
            </ol>

            <!-- 결과 -->
            <div v-if="!solving" class="answers">
              <div v-if="ws.answerMode === 'TEXT'"><span class="k">내 답</span>{{ choiceText(q, q.myAnswer) }}</div>
              <div v-if="q.correctAnswer"><span class="k">정답</span>{{ choiceText(q, q.correctAnswer) }}</div>
              <div v-if="q.explanation" class="expl">{{ q.explanation }}</div>
            </div>
          </li>
        </ol>

        <!-- 사진 -->
        <section v-if="solving" class="photos rise">
          <div class="between">
            <strong>풀이 사진 {{ ws.answerMode === 'IMAGE' ? '(필수)' : '(선택)' }}</strong>
            <span class="muted small">{{ photos.length }}/{{ MAX_PHOTOS }}</span>
          </div>
          <div class="thumbs">
            <div v-for="(p, i) in photos" :key="p.url" class="thumb">
              <img :src="p.url" :alt="p.file.name" />
              <button type="button" class="del" aria-label="사진 빼기" @click="removePhoto(i)"><X :size="12" /></button>
            </div>
          </div>
          <div v-if="photos.length < MAX_PHOTOS && !readOnly" class="pick">
            <label class="pick-btn"><input type="file" accept="image/*" capture="environment" hidden @change="addPhotos" /><Camera :size="16" />카메라로 찍기</label>
            <label class="pick-btn"><input type="file" accept="image/*,.heic,.heif" multiple hidden @change="addPhotos" /><ImagePlus :size="16" />앨범에서 고르기</label>
          </div>
        </section>
        <section v-else-if="ws.files.length" class="photos rise">
          <strong>제출한 사진</strong>
          <div class="thumbs">
            <AuthFile v-for="f in ws.files" :key="f.id" :file-name="f.fileName" :content-type="f.contentType" :load="() => getPortalWorksheetFile(childId!, f.id)" />
          </div>
        </section>

        <div v-if="solving" class="submit-bar">
          <span v-if="readOnly" class="muted small">미리보기에서는 제출할 수 없습니다</span>
          <span v-else-if="unanswered" class="muted small">남은 문항 {{ unanswered }}개</span>
          <NButton type="primary" size="large" block :loading="submitting" :disabled="readOnly" @click="confirmSubmit">제출하기</NButton>
        </div>
      </template>
    </NSpin>
  </div>
</template>

<style scoped>
.solve {
  padding-bottom: 16px;
}
.back {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  border: 0;
  background: none;
  color: var(--text-2);
  font: inherit;
  font-size: 13px;
  padding: 4px 0 10px;
  cursor: pointer;
}
.head {
  padding: 16px;
  border-radius: 18px;
  background: var(--surface);
  border: 1px solid var(--border);
}
.head h2 {
  margin: 4px 0;
  font-size: 19px;
}
.small {
  font-size: 12px;
}
.result {
  margin-top: 8px;
}
.big {
  font-size: 34px;
  font-weight: 900;
  color: var(--brand);
}
.of {
  margin-left: 4px;
  color: var(--text-3);
  font-weight: 700;
}
.pending {
  font-weight: 700;
  color: var(--brand);
}
.feedback,
.guide {
  margin-top: 10px;
  padding: 12px 14px;
  border-radius: 14px;
  background: var(--surface-2);
  white-space: pre-wrap;
  font-size: 14px;
}
.qs {
  list-style: none;
  margin: 12px 0 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.q {
  padding: 14px;
  border-radius: 18px;
  background: var(--surface);
  border: 1px solid var(--border);
  border-left: 4px solid var(--border);
}
.q.ok {
  border-left-color: var(--good);
}
.q.bad {
  border-left-color: var(--critical);
}
.q-top {
  display: flex;
  align-items: center;
  gap: 8px;
}
.no {
  width: 26px;
  height: 26px;
  border-radius: 50%;
  display: grid;
  place-items: center;
  color: #fff;
  font-weight: 800;
  font-size: 13px;
  background: var(--brand-grad);
}
.mark {
  margin-left: auto;
  display: inline-flex;
  align-items: center;
  gap: 2px;
  font-size: 12px;
  font-weight: 800;
}
.mark.ok {
  color: var(--good);
}
.mark.bad {
  color: var(--critical);
}
.stem {
  white-space: pre-wrap;
  line-height: 1.7;
  margin: 10px 0;
  font-size: 15px;
}
.choices {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.choice {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 11px 12px;
  border-radius: 12px;
  border: 1.5px solid var(--border);
  background: var(--surface);
  color: inherit;
  font: inherit;
  text-align: left;
  cursor: pointer;
}
.choice.on {
  border-color: var(--brand);
  background: color-mix(in srgb, var(--brand) 10%, transparent);
  font-weight: 700;
}
.c-no {
  width: 22px;
  height: 22px;
  border-radius: 50%;
  display: grid;
  place-items: center;
  font-size: 12px;
  border: 1px solid var(--border);
  flex: none;
}
.choice.on .c-no {
  background: var(--brand);
  border-color: var(--brand);
  color: #fff;
}
.choice-list {
  margin: 0 0 8px;
  padding-left: 22px;
  font-size: 14px;
}
.choice-list li.mine {
  text-decoration: underline;
}
.choice-list li.correct {
  color: var(--good);
  font-weight: 700;
}
.answers {
  padding: 10px 12px;
  border-radius: 12px;
  background: var(--surface-2);
  font-size: 14px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.k {
  display: inline-block;
  width: 42px;
  font-size: 12px;
  color: var(--text-3);
}
.expl {
  white-space: pre-wrap;
  font-size: 13px;
  color: var(--text-2);
}
.photos {
  margin-top: 12px;
  padding: 14px;
  border-radius: 18px;
  background: var(--surface);
  border: 1px solid var(--border);
}
.thumbs {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 10px;
}
.thumb {
  position: relative;
  width: 88px;
  height: 88px;
  border-radius: 12px;
  overflow: hidden;
  border: 1px solid var(--border);
}
.thumb img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}
.del {
  position: absolute;
  top: 4px;
  right: 4px;
  width: 22px;
  height: 22px;
  border-radius: 50%;
  border: 0;
  display: grid;
  place-items: center;
  color: #fff;
  background: rgba(0, 0, 0, 0.55);
  cursor: pointer;
}
.pick {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 8px;
  margin-top: 10px;
}
.pick-btn {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  padding: 11px;
  border-radius: 12px;
  border: 1.5px dashed var(--border);
  cursor: pointer;
  font-size: 14px;
  font-weight: 600;
}
.submit-bar {
  position: sticky;
  bottom: calc(70px + env(safe-area-inset-bottom));
  margin-top: 14px;
  display: flex;
  flex-direction: column;
  gap: 6px;
  align-items: center;
}
@media (min-width: 768px) {
  .submit-bar {
    bottom: 12px;
  }
}
</style>

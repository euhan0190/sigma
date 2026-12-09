<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { NButton, NDatePicker, NEmpty, NInput, NModal, NSelect, NSpin, NTag, useMessage } from 'naive-ui'
import { BookOpen, CalendarCheck, CheckCheck, NotebookPen, Printer, Send } from '@lucide/vue'
import StatCard from '@/components/StatCard.vue'
import { listStudents, listSubjectsAndRooms } from '@/api/academy'
import { STUDY_STATUS, getStudyReport, planLabel, type StudyReport } from '@/api/progress'
import { sendStudyReport, studyReportMessage } from '@/api/learningHub'
import { dayjs } from '@/utils/format'

/**
 * 학생 학습 리포트: 학생 한 명의 진도(진도표·대단원별 완료·진행중), 기간 내 학습 기록(문제집·상태), 출결, 단원평가.
 * 상담·학부모 안내용으로 인쇄하거나 보호자에게 문자로 보낼 수 있다.
 *
 * @prop fixedStudentId 학생 상세처럼 학생이 정해진 곳에 넣을 때 (학생 선택을 숨긴다)
 * @prop initialStudentId 처음 열 학생 (학생별 학습 현황에서 넘어올 때)
 */
const props = defineProps<{ fixedStudentId?: string; initialStudentId?: string | null }>()
const message = useMessage()
const subjectId = ref('')
const students = ref<{ label: string; value: string }[]>([])
const studentId = ref<string | null>(props.fixedStudentId ?? props.initialStudentId ?? null)
const range = ref<[number, number]>([dayjs().startOf('month').valueOf(), dayjs().valueOf()])
const report = ref<StudyReport | null>(null)
const loading = ref(false)

onMounted(async () => {
  const [setup, list] = await Promise.all([listSubjectsAndRooms(), listStudents({ status: 'ENROLLED' })])
  subjectId.value = setup.subjects.find((s) => s.name === '수학')?.id ?? setup.subjects[0]?.id ?? ''
  students.value = list.sort((a, b) => a.name.localeCompare(b.name)).map((s) => ({ label: `${s.name} (${s.grade || '-'})`, value: s.id }))
  if (studentId.value) void load()
})
async function load() {
  if (!studentId.value || !subjectId.value) return
  loading.value = true
  try {
    report.value = await getStudyReport(studentId.value, subjectId.value, dayjs(range.value[0]).format('YYYY-MM-DD'), dayjs(range.value[1]).format('YYYY-MM-DD'))
  } finally {
    loading.value = false
  }
}
watch([studentId, range], load)

function quick(kind: 'month' | 'last' | '3m') {
  const now = dayjs()
  if (kind === 'month') range.value = [now.startOf('month').valueOf(), now.valueOf()]
  if (kind === 'last') range.value = [now.subtract(1, 'month').startOf('month').valueOf(), now.subtract(1, 'month').endOf('month').valueOf()]
  if (kind === '3m') range.value = [now.subtract(2, 'month').startOf('month').valueOf(), now.valueOf()]
}

const printPage = () => window.print()

// 보호자에게 보내기: 요약 문구를 만들어 고친 뒤 문자로 보낸다
const sendOpen = ref(false)
const sendText = ref('')
const sending = ref(false)
function openSend() {
  if (!report.value) return
  sendText.value = studyReportMessage(report.value)
  sendOpen.value = true
}
async function send() {
  if (!report.value || !sendText.value.trim()) return
  sending.value = true
  try {
    await sendStudyReport(report.value.student.id, report.value.student.name, sendText.value.trim())
    sendOpen.value = false
    message.success(`${report.value.student.name} 학생 보호자에게 학습 리포트를 보냈습니다. 커뮤니케이션 > 발송 이력에서 결과를 확인하세요.`)
  } catch (e) {
    message.error(e instanceof Error ? e.message : '보내지 못했습니다.')
  } finally {
    sending.value = false
  }
}
const pct = (n: number, total: number) => (total ? Math.round((n / total) * 100) : 0)
/** 학습 기록을 날짜별로 묶는다 */
const days = computed(() => {
  const map = new Map<string, StudyReport['logs']>()
  for (const l of report.value?.logs ?? []) map.set(l.studiedOn, [...(map.get(l.studiedOn) ?? []), l])
  return [...map.entries()]
})
/** 기록이 있는 진도표만 먼저, 그다음 학생 학년 진도표 */
const plans = computed(() => [...(report.value?.plans ?? [])].sort((a, b) => Number(b.done + b.inProgress > 0) - Number(a.done + a.inProgress > 0)))
const maxWorkbook = computed(() => Math.max(1, ...(report.value?.workbooks.map((w) => w.count) ?? [1])))
const scored = computed(() => plans.value.flatMap((p) => p.units.filter((u) => u.score != null || u.retest).map((u) => ({ ...u, plan: planLabel(p) }))))
</script>

<template>
  <div class="report">
    <div class="card rise toolbar no-print">
      <NSelect v-if="!fixedStudentId" v-model:value="studentId" :options="students" filterable placeholder="학생 선택" style="width: 220px" />
      <NDatePicker v-model:value="range" type="daterange" style="width: 260px" />
      <div class="chips">
        <button @click="quick('month')">이번 달</button>
        <button @click="quick('last')">지난달</button>
        <button @click="quick('3m')">최근 3개월</button>
      </div>
      <NButton secondary :disabled="!report" style="margin-left: auto" @click="printPage"><template #icon><Printer :size="15" /></template>인쇄</NButton>
      <NButton type="primary" :disabled="!report" @click="openSend"><template #icon><Send :size="15" /></template>보호자에게 보내기</NButton>
    </div>

    <NEmpty v-if="!studentId" class="card" description="학생을 고르면 진도와 학습 기록 리포트를 보여 줍니다." />
    <NSpin v-else :show="loading">
      <template v-if="report">
        <section class="card rise head">
          <div>
            <h2>{{ report.student.name }} <span class="muted">{{ report.student.grade }}</span></h2>
            <div class="muted small">
              학생 번호 {{ report.student.studentNo }}{{ report.student.schoolName ? ` · ${report.student.schoolName}` : '' }}{{ report.student.classes ? ` · ${report.student.classes}` : '' }}
            </div>
          </div>
          <div class="muted small period">{{ dayjs(report.from).format('YYYY.M.D') }} ~ {{ dayjs(report.to).format('YYYY.M.D') }} 학습 리포트</div>
        </section>

        <div class="grid grid-4 kpis">
          <StatCard label="학습한 날" :value="report.summary.studyDays" unit="일" :icon="CalendarCheck" accent="#7c74ff" :hint="`기록 ${report.summary.entries}건`" />
          <StatCard label="완료한 항목" :value="report.summary.doneInPeriod" unit="개" :icon="CheckCheck" accent="#22c55e" :hint="`진행중 ${report.summary.inProgressInPeriod}개`" />
          <StatCard label="출석" :value="report.summary.attended" :unit="`/${report.summary.lessons}회`" :icon="BookOpen" accent="#22d3ee" :hint="report.summary.absent ? `결석 ${report.summary.absent}회` : '결석 없음'" />
          <StatCard label="사용한 문제집" :value="report.workbooks.filter((w) => w.name !== '(선택 안 함)').length" unit="권" :icon="NotebookPen" accent="#fab219" />
        </div>

        <section class="card rise">
          <h3 class="card-title">진도 현황</h3>
          <p class="muted small">진도표 전체 기준 (기간과 관계없이 지금까지). 진행중은 노란색으로 표시합니다.</p>
          <NEmpty v-if="!plans.length" description="진도표가 없습니다." />
          <div v-for="p in plans" :key="`${p.grade}-${p.semester}`" class="plan">
            <div class="plan-head">
              <strong>{{ planLabel(p) }}</strong>
              <span class="muted small">{{ p.grade }}{{ p.semester ? ` ${p.semester}학기` : '' }}{{ p.lastStudiedOn ? ` · 마지막 학습 ${dayjs(p.lastStudiedOn).format('M/D')}` : '' }}</span>
              <span class="pct">{{ pct(p.done, p.total) }}%</span>
            </div>
            <div class="track">
              <div class="done" :style="{ width: `${pct(p.done, p.total)}%` }" />
              <div class="doing" :style="{ width: `${pct(p.inProgress, p.total)}%` }" />
            </div>
            <table class="units">
              <tbody>
                <tr v-for="u in p.units" :key="u.unitId">
                  <td class="t">{{ u.title }}</td>
                  <td class="bar-cell">
                    <div class="track small-track">
                      <div class="done" :style="{ width: `${pct(u.done, u.total)}%` }" />
                      <div class="doing" :style="{ width: `${pct(u.inProgress, u.total)}%` }" />
                    </div>
                  </td>
                  <td class="n muted">{{ u.done }}/{{ u.total }}<template v-if="u.inProgress"> · 진행중 {{ u.inProgress }}</template></td>
                  <td class="s">
                    <NTag v-if="u.retest" size="small" type="warning" :bordered="false">재시{{ u.score != null ? ` ${u.score}` : '' }}</NTag>
                    <span v-else-if="u.score != null">{{ u.score }}점</span>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </section>

        <div class="two-col">
          <section class="card rise">
            <h3 class="card-title">학습 기록 ({{ report.logs.length }}건)</h3>
            <NEmpty v-if="!days.length" description="이 기간에 학습 기록이 없습니다. 출결 체크 > 오늘 학습에서 기록하세요." />
            <div v-for="[d, logs] in days" :key="d" class="day">
              <div class="date">{{ dayjs(d).format('M월 D일 (dd)') }}</div>
              <ul>
                <li v-for="(l, i) in logs" :key="i">
                  <NTag size="tiny" :bordered="false" :type="l.status === 'DONE' ? 'success' : 'warning'">{{ STUDY_STATUS[l.status] }}</NTag>
                  <span class="c">{{ l.content }}</span>
                  <span class="muted small">{{ l.course }} · {{ l.unit }}{{ l.workbook ? ` · ${l.workbook}` : '' }}</span>
                </li>
              </ul>
            </div>
          </section>
          <div class="side">
            <section class="card rise">
              <h3 class="card-title">문제집별 학습</h3>
              <NEmpty v-if="!report.workbooks.length" description="기록 없음" />
              <div v-for="w in report.workbooks" :key="w.name" class="wb">
                <span class="name">{{ w.name }}</span>
                <div class="wb-track"><div :style="{ width: `${(w.count / maxWorkbook) * 100}%` }" /></div>
                <span class="muted small">{{ w.count }}</span>
              </div>
            </section>
            <section class="card rise">
              <h3 class="card-title">단원평가</h3>
              <NEmpty v-if="!scored.length" description="점수 없음" />
              <div v-for="u in scored" :key="u.unitId" class="score">
                <span>{{ u.title }} <span class="muted small">{{ u.plan }}</span></span>
                <NTag v-if="u.retest" size="small" type="warning" :bordered="false">재시</NTag>
                <strong v-else>{{ u.score }}</strong>
              </div>
            </section>
          </div>
        </div>
      </template>
    </NSpin>
    <NModal v-model:show="sendOpen" preset="card" title="보호자에게 학습 리포트 보내기" style="max-width: 520px">
      <p class="muted send-hint">대표 보호자에게 문자(길면 LMS)로 보냅니다. 내용을 고쳐서 보낼 수 있고, #{학원명}은 학원 이름으로 바뀝니다.</p>
      <NInput v-model:value="sendText" type="textarea" :autosize="{ minRows: 6, maxRows: 14 }" maxlength="1000" show-count />
      <template #footer>
        <div class="send-foot">
          <NButton @click="sendOpen = false">취소</NButton>
          <NButton type="primary" :loading="sending" :disabled="!sendText.trim()" @click="send">보내기</NButton>
        </div>
      </template>
    </NModal>
  </div>
</template>

<style scoped>
.send-hint {
  margin: 0 0 10px;
  font-size: 13px;
}
.send-foot {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
.report {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  padding: 12px 16px;
}
.chips {
  display: flex;
  gap: 6px;
}
.chips button {
  border: 1px solid var(--border);
  background: var(--surface);
  color: var(--text-2);
  border-radius: 999px;
  padding: 4px 11px;
  font: inherit;
  font-size: 12.5px;
  cursor: pointer;
}
.head {
  display: flex;
  justify-content: space-between;
  align-items: flex-end;
  gap: 12px;
  flex-wrap: wrap;
}
h2 {
  margin: 0;
  font-size: 22px;
}
.small {
  font-size: 12px;
}
.plan {
  margin-top: 16px;
}
.plan-head {
  display: flex;
  align-items: baseline;
  gap: 10px;
  margin-bottom: 6px;
}
.pct {
  margin-left: auto;
  font-weight: 800;
  color: var(--brand);
}
.track {
  display: flex;
  height: 10px;
  border-radius: 999px;
  background: var(--border);
  overflow: hidden;
}
.small-track {
  height: 6px;
}
.track .done {
  background: #22c55e;
}
.track .doing {
  background: #f59e0b;
}
.units {
  width: 100%;
  border-collapse: collapse;
  margin-top: 8px;
  font-size: 13px;
}
.units td {
  padding: 5px 6px;
  border-bottom: 1px solid var(--border);
}
.units .t {
  width: 34%;
}
.units .bar-cell {
  width: 30%;
}
.units .n {
  white-space: nowrap;
  font-size: 12px;
}
.units .s {
  text-align: right;
  white-space: nowrap;
}
.two-col {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 320px;
  gap: 16px;
  align-items: start;
}
.side {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.day {
  margin-top: 12px;
}
.date {
  font-weight: 700;
  font-size: 13.5px;
  margin-bottom: 4px;
}
.day ul {
  list-style: none;
  margin: 0;
  padding: 0;
}
.day li {
  display: flex;
  gap: 8px;
  align-items: baseline;
  flex-wrap: wrap;
  padding: 4px 0;
  border-bottom: 1px dashed var(--border);
  font-size: 13.5px;
}
.wb {
  display: grid;
  grid-template-columns: 90px 1fr 28px;
  gap: 8px;
  align-items: center;
  margin-top: 8px;
  font-size: 13px;
}
.wb-track {
  height: 8px;
  border-radius: 999px;
  background: var(--border);
  overflow: hidden;
}
.wb-track div {
  height: 100%;
  background: var(--brand);
}
.score {
  display: flex;
  justify-content: space-between;
  gap: 8px;
  padding: 6px 0;
  border-bottom: 1px solid var(--border);
  font-size: 13px;
}
@media (max-width: 960px) {
  .two-col {
    grid-template-columns: 1fr;
  }
}
@media print {
  .no-print {
    display: none !important;
  }
}
</style>

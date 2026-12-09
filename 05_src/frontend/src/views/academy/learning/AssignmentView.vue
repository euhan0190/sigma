<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { NButton, NDatePicker, NDrawer, NDrawerContent, NEmpty, NInput, NModal, NPopconfirm, NProgress, NRadioButton, NRadioGroup, NSelect, NSwitch, useMessage } from 'naive-ui'
import { useRouter } from 'vue-router'
import { BookOpen, CalendarDays, NotebookPen, Plus, UserMinus, Users } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import LearningTabs from './LearningTabs.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { createAssignment, listAssignments, listClassGroups, listStudents, type StudentRow } from '@/api/academy'
import { isReal } from '@/api/client'
import { addAssignmentStudents, listSubmissions, removeAssignmentStudent, saveSubmissions, type SubmissionStatus } from '@/api/learningReal'
import { curriculumUnitOptions } from '@/api/learningHub'
import { dayjs } from '@/utils/format'

/** 과제 관리 (FR-AC-050) — 반 전체 또는 학생을 골라 과제를 낸다 */
const message = useMessage()
const router = useRouter()
const list = ref<Awaited<ReturnType<typeof listAssignments>>>([])
const tab = ref<'open' | 'closed'>('open')
const REAL = isReal('learning')
const classOptions = ref<{ label: string; value: string }[]>([])
const students = ref<StudentRow[]>([])
const unitOptions = ref<Awaited<ReturnType<typeof curriculumUnitOptions>>>([])
async function load() {
  list.value = await listAssignments()
}
onMounted(async () => {
  void load()
  classOptions.value = (await listClassGroups()).filter((c) => c.status === 'ACTIVE').map((c) => ({ label: c.name, value: c.id }))
  if (!classOptions.value.some((o) => o.value === form.value.classGroupId)) form.value.classGroupId = classOptions.value[0]?.value ?? null
  students.value = await listStudents({ status: 'ENROLLED' }).catch(() => [])
  unitOptions.value = await curriculumUnitOptions()
})
const studentLabel = (s: StudentRow) => `${s.name} (${s.grade || '-'})${s.classNames.length ? ` · ${s.classNames.join(', ')}` : ''}`
const className = (id: string | null) => classOptions.value.find((o) => o.value === id)?.label
const shown = computed(() => list.value.filter((a) => (tab.value === 'open' ? dayjs(a.dueAt).isAfter(dayjs()) : !dayjs(a.dueAt).isAfter(dayjs()))))

const modal = ref(false)
const form = ref<{ target: 'CLASS' | 'STUDENTS'; classGroupId: string | null; studentIds: string[]; title: string; due: number; unitId: string | null }>({
  target: 'CLASS',
  classGroupId: null,
  studentIds: [],
  title: '',
  unitId: null,
  due: dayjs().add(3, 'day').hour(23).minute(59).valueOf(),
})
// 학생 선택: 반을 고르면 그 반 학생만 목록에 보인다 (반을 비우면 전체 재원생)
const studentOptions = computed(() => {
  const cls = form.value.target === 'STUDENTS' ? className(form.value.classGroupId) : undefined
  return students.value.filter((s) => !cls || s.classNames.includes(cls)).map((s) => ({ label: studentLabel(s), value: s.id }))
})
function pickAllInClass() {
  form.value.studentIds = [...new Set([...form.value.studentIds, ...studentOptions.value.map((o) => o.value)])]
}
async function save() {
  const f = form.value
  if (f.target === 'CLASS' && !f.classGroupId) return message.warning('반을 선택하세요.')
  if (f.target === 'STUDENTS' && !f.studentIds.length) return message.warning('과제를 낼 학생을 고르세요.')
  if (!f.title) return message.warning('과제 제목을 입력하세요.')
  try {
    await createAssignment({
      classGroupId: f.classGroupId,
      studentIds: f.target === 'STUDENTS' ? f.studentIds : undefined,
      title: f.title,
      dueAt: new Date(f.due).toISOString(),
      unitId: f.unitId,
    })
  } catch (e) {
    return message.error(e instanceof Error ? e.message : '과제를 등록하지 못했습니다.')
  }
  const n = f.target === 'STUDENTS' ? `학생 ${f.studentIds.length}명에게 ` : ''
  f.title = ''
  f.studentIds = []
  f.unitId = null
  modal.value = false
  message.success(`${n}과제를 등록했습니다. 학생·보호자 포털에 표시됩니다.`)
  load()
}

// 제출 현황 (실제 연결): 학생별 제출 체크
type Sub = Awaited<ReturnType<typeof listSubmissions>>[number]
const opened = ref<{ id: string; title: string } | null>(null)
const subs = ref<Sub[]>([])
async function openSubs(a: { id: string; title: string }) {
  if (!REAL) return
  opened.value = a
  adding.value = []
  subs.value = await listSubmissions(a.id)
}
// 과제를 받은 학생 더하기·빼기
const adding = ref<string[]>([])
const addOptions = computed(() => students.value.filter((s) => !subs.value.some((x) => x.studentId === s.id)).map((s) => ({ label: studentLabel(s), value: s.id })))
async function addStudents() {
  if (!opened.value || !adding.value.length) return
  try {
    await addAssignmentStudents(opened.value.id, adding.value)
    message.success(`학생 ${adding.value.length}명에게 과제를 냈습니다.`)
    adding.value = []
    subs.value = await listSubmissions(opened.value.id)
    load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '학생을 더하지 못했습니다.')
  }
}
async function removeStudent(s: Sub) {
  if (!opened.value) return
  try {
    await removeAssignmentStudent(opened.value.id, s.studentId)
    subs.value = subs.value.filter((x) => x.studentId !== s.studentId)
    load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '학생을 빼지 못했습니다.')
  }
}
async function toggle(s: Sub, done: boolean) {
  const status: SubmissionStatus = done ? 'SUBMITTED' : 'NOT_SUBMITTED'
  try {
    await saveSubmissions(opened.value!.id, [{ studentId: s.studentId, status }])
    s.status = status
    load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  }
}
</script>

<template>
  <div class="page">
    <PageHeader title="과제·학습지" description="반 전체 또는 학생을 골라 과제를 내고 제출 현황을 확인합니다. AI로 문제를 만들어 보내려면 'AI 학습지' 탭을 쓰세요.">
      <NButton secondary @click="router.push('/learning/submissions')">제출·채점 보기</NButton>
      <NButton type="primary" @click="modal = true"><template #icon><Plus :size="16" /></template>과제 내기</NButton>
    </PageHeader>
    <LearningTabs group="tasks" />
    <div class="tabs rise">
      <button :class="{ active: tab === 'open' }" @click="tab = 'open'">진행 중</button>
      <button :class="{ active: tab === 'closed' }" @click="tab = 'closed'">마감</button>
    </div>
    <div class="grid grid-3">
      <article v-for="(a, i) in shown" :key="a.id" class="card rise" :class="{ clickable: REAL }" :style="{ animationDelay: `${i * 0.03}s` }" @click="openSubs(a)">
        <div class="between">
          <span class="muted small"><NotebookPen :size="13" /> {{ a.className }}<StatusBadge v-if="a.target === 'STUDENTS'" tone="info" label="학생 선택" /></span>
          <StatusBadge v-if="tab === 'open' && dayjs(a.dueAt).diff(dayjs(), 'hour') < 24" tone="warning" label="마감 임박" />
          <StatusBadge v-else-if="tab === 'closed' && a.submitted < a.total" tone="serious" :label="`미제출 ${a.total - a.submitted}명`" />
          <StatusBadge v-else-if="tab === 'closed'" tone="good" label="전원 제출" />
        </div>
        <h3>{{ a.title }}</h3>
        <div class="muted small"><CalendarDays :size="13" /> {{ dayjs(a.dueAt).format('M월 D일 (dd) HH:mm') }} 마감 · {{ a.teacher }}</div>
        <div v-if="a.unitTitle" class="muted small"><BookOpen :size="13" /> {{ a.unitTitle }}</div>
        <div v-if="a.target === 'STUDENTS' && a.students?.length" class="muted small who" :title="a.students.join(', ')">
          <Users :size="13" /> {{ a.students.slice(0, 4).join(', ') }}<template v-if="a.students.length > 4"> 외 {{ a.students.length - 4 }}명</template>
        </div>
        <div class="prog">
          <NProgress type="line" :percentage="a.total ? Math.round((a.submitted / a.total) * 100) : 0" :height="10" border-radius="10px" :color="'#3987e5'" />
          <span class="num">{{ a.submitted }}/{{ a.total }}</span>
        </div>
      </article>
    </div>
    <NEmpty v-if="!shown.length" class="card rise" style="padding: 36px 0" :description="tab === 'open' ? '진행 중인 과제가 없습니다' : '마감된 과제가 없습니다'" />

    <NDrawer :show="!!opened" :width="420" @update:show="(v: boolean) => !v && (opened = null)">
      <NDrawerContent v-if="opened" :title="`제출 현황 · ${opened.title}`" closable>
        <div class="add">
          <NSelect v-model:value="adding" :options="addOptions" multiple filterable clearable max-tag-count="responsive" placeholder="과제를 낼 학생 추가" />
          <NButton type="primary" secondary :disabled="!adding.length" @click="addStudents">추가</NButton>
        </div>
        <div v-for="s in subs" :key="s.studentId" class="sub">
          <span>{{ s.name }}</span>
          <span class="muted small">{{ s.submittedAt ? dayjs(s.submittedAt).format('M/D HH:mm') : '' }}</span>
          <NSwitch :value="s.status === 'SUBMITTED' || s.status === 'COMPLETED'" @update:value="(v: boolean) => toggle(s, v)">
            <template #checked>제출</template>
            <template #unchecked>미제출</template>
          </NSwitch>
          <NPopconfirm @positive-click="removeStudent(s)">
            <template #trigger>
              <NButton quaternary circle size="tiny" aria-label="과제에서 빼기"><UserMinus :size="14" /></NButton>
            </template>
            {{ s.name }} 학생을 이 과제에서 뺄까요? 제출 기록도 지워집니다.
          </NPopconfirm>
        </div>
        <p v-if="!subs.length" class="muted">과제를 받은 학생이 없습니다.</p>
      </NDrawerContent>
    </NDrawer>

    <NModal v-model:show="modal" preset="card" title="과제 내기" style="max-width: 520px">
      <div class="form">
        <NRadioGroup v-model:value="form.target">
          <NRadioButton value="CLASS">반 전체</NRadioButton>
          <NRadioButton value="STUDENTS">학생 선택</NRadioButton>
        </NRadioGroup>
        <NSelect v-model:value="form.classGroupId" :options="classOptions" :clearable="form.target === 'STUDENTS'" :placeholder="form.target === 'STUDENTS' ? '반 (선택 — 고르면 그 반 학생만 보입니다)' : '반 선택'" />
        <template v-if="form.target === 'STUDENTS'">
          <NSelect v-model:value="form.studentIds" :options="studentOptions" multiple filterable clearable placeholder="학생 이름으로 검색 (여러 명 선택)" />
          <div class="between muted small">
            <span>{{ form.studentIds.length }}명 선택</span>
            <NButton text size="small" type="primary" :disabled="!studentOptions.length" @click="pickAllInClass">{{ form.classGroupId ? '이 반 학생 모두 선택' : '재원생 모두 선택' }}</NButton>
          </div>
        </template>
        <NInput v-model:value="form.title" placeholder="과제 제목 (예: 워크북 p.42~55)" />
        <NSelect v-model:value="form.unitId" :options="unitOptions" filterable clearable placeholder="진도표 단원 (선택 — 학생별 학습 현황에 함께 표시)" />
        <NDatePicker v-model:value="form.due" type="datetime" />
      </div>
      <template #footer>
        <div class="row" style="justify-content: flex-end">
          <NButton @click="modal = false">취소</NButton>
          <NButton type="primary" @click="save">등록</NButton>
        </div>
      </template>
    </NModal>
  </div>
</template>

<style scoped>
.clickable {
  cursor: pointer;
}
.sub {
  display: grid;
  grid-template-columns: 1fr auto auto auto;
  gap: 12px;
  align-items: center;
  padding: 10px 2px;
  border-bottom: 1px solid var(--border);
}
.tabs {
  display: inline-flex;
  padding: 4px;
  border-radius: 12px;
  background: var(--surface-2);
  margin-bottom: 16px;
}
.tabs button {
  border: none;
  background: transparent;
  color: var(--text-2);
  font: inherit;
  padding: 7px 16px;
  border-radius: 9px;
  cursor: pointer;
}
.tabs button.active {
  background: var(--surface);
  color: var(--text-1);
  font-weight: 700;
  box-shadow: var(--shadow);
}
.small {
  font-size: 12.5px;
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
h3 {
  margin: 10px 0 6px;
  font-size: 16px;
}
.prog {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 14px;
}
.prog span {
  font-size: 12.5px;
  font-weight: 700;
}
.form {
  display: grid;
  gap: 12px;
}
.add {
  display: grid;
  grid-template-columns: 1fr auto;
  gap: 8px;
  margin-bottom: 8px;
}
.who {
  margin-top: 4px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  display: block;
}
</style>

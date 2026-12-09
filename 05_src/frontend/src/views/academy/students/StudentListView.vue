<script setup lang="ts">
import { computed, h, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { NButton, NDataTable, NInput, NSelect, NTag, useDialog, useMessage, type DataTableColumns } from 'naive-ui'
import { Download, FileUp, Pencil, Search, Trash2, UserPlus } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import StudentFormDrawer from './StudentFormDrawer.vue'
import StudentImportModal from './StudentImportModal.vue'
import { deleteStudent, listStudents, type StudentRow } from '@/api/academy'
import { db } from '@/api/mock/db'
import { isReal } from '@/api/client'
const REAL = isReal('students')
import type { StudentStatus } from '@/api/types'
import { GRADES, STUDENT_STATUS } from '@/utils/labels'
import { date, percent, won } from '@/utils/format'

const route = useRoute()
const router = useRouter()
const message = useMessage()
const dialog = useDialog()
const rows = ref<StudentRow[]>([])
const loading = ref(false)
const showForm = ref(route.query.new === '1')
const showImport = ref(false)
/** 수정할 학생 (null이면 신규 등록) */
const editingId = ref<string | null>(null)
function openCreate() {
  editingId.value = null
  showForm.value = true
}
function openEdit(r: StudentRow) {
  editingId.value = r.id
  showForm.value = true
}

// 퇴원 처리된 학생만 삭제할 수 있다. 상담·청구·출결 등 모든 기록과 개인정보를 함께 지운다
function confirmDelete(r: StudentRow) {
  dialog.warning({
    title: '퇴원 학생 삭제',
    style: 'white-space: pre-line',
    content: `${r.name}(${r.studentNo}) 학생을 삭제할까요?

상담 기록·상담 요청, 출결·등하원, 반 배정·수강료, 성적·과제·포인트, 사진, 이 학생에게만 연결된 보호자 정보 등 학생의 기록과 개인정보가 지워지며 되돌릴 수 없습니다.

수납 기록(결제가 있는 청구서·결제·환불)은 회계 근거로 남고 '(삭제된 학생)'으로 표시됩니다. 결제가 없는 청구서는 함께 지워집니다.`,
    positiveText: '삭제',
    negativeText: '취소',
    onPositiveClick: async () => {
      try {
        await deleteStudent(r.id)
        message.success(`${r.name} 학생을 삭제했습니다.`)
        checked.value = checked.value.filter((id) => id !== r.id)
        await load()
      } catch (e) {
        message.error(e instanceof Error ? e.message : '삭제하지 못했습니다.')
      }
    },
  })
}
const checked = ref<string[]>([])

const filter = ref({
  status: 'ENROLLED' as StudentStatus | null,
  grade: null as string | null,
  classGroupId: null as string | null,
  q: typeof route.query.q === 'string' ? route.query.q : '',
})

async function load() {
  loading.value = true
  try {
    rows.value = await listStudents(filter.value)
    if (REAL) allRows.value = await listStudents({ q: filter.value.q })
  } catch (e) {
    message.error((e as Error).message)
  } finally {
    loading.value = false
  }
}
onMounted(load)
watch(() => [filter.value.status, filter.value.grade, filter.value.classGroupId], load)
// 상단 검색으로 들어오면 주소의 q를 검색어로 쓴다
watch(
  () => route.query.q,
  (q) => {
    const v = typeof q === 'string' ? q : ''
    if (v !== filter.value.q) filter.value.q = v
  },
)
// 검색어가 바뀌면 (지우기 포함) 잠시 뒤 다시 조회하고, 주소의 q도 맞춘다 (지우면 전체 학생)
let qTimer = 0
onBeforeUnmount(() => clearTimeout(qTimer))
watch(
  () => filter.value.q,
  (q) => {
    clearTimeout(qTimer)
    qTimer = window.setTimeout(() => {
      const v = (q ?? '').trim()
      if ((route.query.q ?? '') !== v) router.replace({ query: { ...route.query, q: v || undefined } })
      load()
    }, 300)
  },
)

const allRows = ref<StudentRow[]>([])
const counts = computed(() =>
  REAL
    ? {
        ENROLLED: allRows.value.filter((s) => s.status === 'ENROLLED').length,
        PAUSED: allRows.value.filter((s) => s.status === 'PAUSED').length,
        WITHDRAWN: allRows.value.filter((s) => s.status === 'WITHDRAWN').length,
      }
    : {
        ENROLLED: db.students.filter((s) => s.status === 'ENROLLED').length,
        PAUSED: db.students.filter((s) => s.status === 'PAUSED').length,
        WITHDRAWN: db.students.filter((s) => s.status === 'WITHDRAWN').length,
      },
)

const columns: DataTableColumns<StudentRow> = [
  { type: 'selection' },
  { title: '번호', key: 'studentNo', width: 72, sorter: (a, b) => Number(a.studentNo) - Number(b.studentNo) },
  {
    title: '이름',
    key: 'name',
    sorter: (a, b) => a.name.localeCompare(b.name),
    render: (r) =>
      h(RouterLink, { to: `/students/${r.id}`, class: 'name-cell' }, () => [h('span', { class: 'av' }, r.name.slice(0, 1)), h('span', null, r.name)]),
  },
  { title: '학년', key: 'grade', width: 70 },
  { title: '학교', key: 'schoolName', width: 96 },
  {
    title: '수강 반',
    key: 'classNames',
    render: (r) => (r.classNames.length ? h('div', { class: 'tags' }, r.classNames.map((c) => h(NTag, { size: 'small', bordered: false, round: true }, () => c))) : h('span', { class: 'muted' }, '-')),
  },
  {
    title: '월 수강료',
    key: 'monthlyTuition',
    width: 110,
    align: 'right',
    sorter: (a, b) => a.monthlyTuition - b.monthlyTuition,
    render: (r) => (r.monthlyTuition ? h('span', { class: 'num' }, won(r.monthlyTuition)) : h('span', { class: 'muted' }, '미등록')),
  },
  { title: '보호자', key: 'guardianName', width: 140, render: (r) => h('div', null, [h('div', null, r.guardianName), h('div', { class: 'muted small' }, r.guardianPhone || '-')]) },
  { title: '출석률', key: 'attendanceRate', width: 86, sorter: (a, b) => a.attendanceRate - b.attendanceRate, render: (r) => h('span', { class: 'num' }, r.attendanceRate ? percent(r.attendanceRate, 0) : '-') },
  {
    title: '미납',
    key: 'unpaid',
    width: 110,
    sorter: (a, b) => a.unpaid - b.unpaid,
    render: (r) => (r.unpaid ? h('span', { class: 'num unpaid' }, won(r.unpaid)) : h('span', { class: 'muted' }, '-')),
  },
  { title: '상태', key: 'status', width: 86, render: (r) => h(StatusBadge, { tone: STUDENT_STATUS[r.status].tone, label: STUDENT_STATUS[r.status].label }) },
  { title: '등록일', key: 'enrolledOn', width: 104, render: (r) => h('span', { class: 'num muted' }, date(r.enrolledOn)) },
  {
    title: '',
    key: 'actions',
    width: 84,
    fixed: 'right',
    render: (r) =>
      h('div', { class: 'row-actions' }, [
        h(NButton, { quaternary: true, size: 'small', title: '수정', onClick: () => openEdit(r) }, { default: () => h(Pencil, { size: 15 }) }),
        r.status === 'WITHDRAWN'
          ? h(NButton, { quaternary: true, size: 'small', type: 'error', title: '삭제 (퇴원 학생)', onClick: () => confirmDelete(r) }, { default: () => h(Trash2, { size: 15 }) })
          : null,
      ]),
  },
]

function exportExcel() {
  const header = ['번호', '이름', '학년', '학교', '수강 반', '보호자', '보호자 연락처', '상태']
  const lines = rows.value.map((r) => [r.studentNo, r.name, r.grade, r.schoolName, r.classNames.join('/'), r.guardianName, r.guardianPhone, STUDENT_STATUS[r.status].label])
  const csv = '﻿' + [header, ...lines].map((l) => l.map((v) => `"${String(v).replace(/"/g, '""')}"`).join(',')).join('\n')
  const a = document.createElement('a')
  a.href = URL.createObjectURL(new Blob([csv], { type: 'text/csv;charset=utf-8' }))
  a.download = `학생목록_${date(new Date(), 'YYYYMMDD')}.csv`
  a.click()
  message.success(`${rows.value.length}명을 내려받았습니다. (감사 로그에 기록됨)`)
}
</script>

<template>
  <div class="page">
    <PageHeader title="학생 관리" description="재원·휴원·퇴원 학생을 검색하고 등록합니다.">
      <NButton secondary @click="exportExcel"><template #icon><Download :size="16" /></template>엑셀 다운로드</NButton>
      <NButton secondary @click="showImport = true"><template #icon><FileUp :size="16" /></template>엑셀 업로드</NButton>
      <NButton type="primary" @click="openCreate"><template #icon><UserPlus :size="16" /></template>학생 등록</NButton>
    </PageHeader>

    <div class="status-tabs rise">
      <button v-for="s in ['ENROLLED', 'PAUSED', 'WITHDRAWN'] as const" :key="s" :class="{ active: filter.status === s }" @click="filter.status = s">
        <StatusBadge :tone="STUDENT_STATUS[s].tone" :label="STUDENT_STATUS[s].label" />
        <b>{{ counts[s] }}</b>
      </button>
      <button :class="{ active: filter.status === null }" @click="filter.status = null"><span class="all">전체</span><b>{{ REAL ? allRows.length : db.students.length }}</b></button>
    </div>

    <section class="card rise">
      <div class="filters">
        <NInput v-model:value="filter.q" placeholder="이름·학생 번호·학교·연락처 뒤 4자리" clearable style="max-width: 300px">
          <template #prefix><Search :size="16" /></template>
        </NInput>
        <NSelect v-model:value="filter.grade" :options="GRADES" placeholder="학년" clearable style="width: 120px" />
        <NSelect v-if="!REAL" v-model:value="filter.classGroupId" :options="db.classGroups.map((c) => ({ label: c.name, value: c.id }))" placeholder="반" clearable filterable style="width: 200px" />
        <span class="muted count">{{ rows.length }}명</span>
        <template v-if="checked.length">
          <NButton size="small" secondary @click="router.push('/messages/send')">선택 {{ checked.length }}명 메시지</NButton>
        </template>
      </div>
      <NDataTable
        v-model:checked-row-keys="checked"
        :columns="columns"
        :data="rows"
        :loading="loading"
        :row-key="(r: StudentRow) => r.id"
        :pagination="{ pageSize: 15 }"
        :scroll-x="1300"
        size="medium"
      />
    </section>

    <StudentFormDrawer v-model:show="showForm" :student-id="editingId" @created="load" @saved="load" />
    <StudentImportModal v-model:show="showImport" @imported="load" />
  </div>
</template>

<style scoped>
.status-tabs {
  display: flex;
  gap: 10px;
  margin-bottom: 16px;
  flex-wrap: wrap;
}
.status-tabs button {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 16px;
  border-radius: 14px;
  border: 1px solid var(--border);
  background: var(--surface-glass);
  color: inherit;
  font: inherit;
  cursor: pointer;
}
.status-tabs button.active {
  border-color: var(--brand);
  box-shadow: var(--glow);
}
.status-tabs b {
  font-size: 18px;
}
.all {
  font-weight: 600;
  font-size: 13px;
}
.filters {
  display: flex;
  gap: 10px;
  align-items: center;
  margin-bottom: 14px;
  flex-wrap: wrap;
}
.count {
  margin-left: auto;
  font-size: 13px;
}
:deep(.name-cell) {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-weight: 600;
}
:deep(.name-cell:hover) {
  color: var(--brand);
}
:deep(.av) {
  width: 28px;
  height: 28px;
  border-radius: 50%;
  display: grid;
  place-items: center;
  font-size: 12px;
  color: #fff;
  background: var(--brand-grad);
}
:deep(.tags) {
  display: flex;
  gap: 4px;
  flex-wrap: wrap;
}
:deep(.unpaid) {
  color: var(--critical-text);
  font-weight: 700;
}
:deep(a.name-cell) {
  cursor: pointer;
}
:deep(.row-actions) {
  display: flex;
}
:deep(.small) {
  font-size: 12px;
}
</style>

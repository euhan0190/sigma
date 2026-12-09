<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import VueApexCharts from '@/components/apex'
import { NButton, NDataTable, NDatePicker, NEmpty, NInput, NModal, NSelect, NTabPane, NTabs, NTimeline, NTimelineItem, useDialog, useMessage, type DataTableColumns } from 'naive-ui'
import { ArrowUpRight, Check, Mail, MessageSquare, Pencil, Phone, Plus, School, Trash2, Users } from '@lucide/vue'
import StatusBadge from '@/components/StatusBadge.vue'
import StudentTuitionPanel from '@/views/academy/billing/StudentTuitionPanel.vue'
import StudentFormDrawer from './StudentFormDrawer.vue'
import StudentScheduleCard from './StudentScheduleCard.vue'
import StudentParentRequests from './StudentParentRequests.vue'
import StudentStudyReport from '@/views/academy/reports/StudentStudyReport.vue'
import { isReal } from '@/api/client'
import { addStudentConsultNote, changeStudentStatus, deleteConsultNote, deleteStudent, getStudent, getStudentPhoto, getStudentPii, inviteGuardianToPortal, listStatusHistory, sendPortalInvite, type PortalInviteChannel, type PortalInviteResult, type StatusHistory, type StudentDetail } from '@/api/academy'
import CopyField from '@/components/CopyField.vue'
import GuardianAccountDialog from './GuardianAccountDialog.vue'
import type { StudentStatus } from '@/api/types'
import { useChartBase } from '@/composables/useChart'
import { ATTENDANCE, INVOICE_STATUS, STUDENT_STATUS } from '@/utils/labels'
import { date, dayjs, maskPhone, percent, won } from '@/utils/format'

const route = useRoute()
const tab = ref(['bill', 'consult', 'study'].includes(String(route.query.tab)) ? String(route.query.tab) : 'att')
/** 학습 탭: 진도·단원평가·학습 기록 (학습 관리 > 학생별 학습 현황 > 학습 리포트와 같은 화면) */
const STUDY = isReal('learning')
const router = useRouter()
const message = useMessage()
const dialog = useDialog()
const detail = ref<StudentDetail | null>(null)
/** 원문 연락처 (조회 전에는 null). 학생 번호와 보호자 ID별 */
const pii = ref<{ phone: string | null; guardians: Record<string, string> } | null>(null)
const history = ref<StatusHistory[]>([])
/** 학생 사진 (data URL, 없으면 null) */
const photo = ref<string | null>(null)
/** 사진 크게 보기 */
const photoZoom = ref(false)

async function load() {
  try {
    const id = String(route.params.id)
    ;[detail.value, history.value] = await Promise.all([getStudent(id), listStatusHistory(id)])
    getStudentPhoto(id)
      .then((p) => (photo.value = p))
      .catch(() => (photo.value = null))
    // 연락처는 가리지 않고 원문으로 보여 준다 (조회는 감사 로그에 남는다). 원문 조회 권한이 없으면 마스킹된 값을 쓴다
    const r = await getStudentPii(id).catch(() => null)
    pii.value = r ? { phone: r.phone, guardians: Object.fromEntries(r.guardians.map((g) => [g.id, g.phone])) } : null
  } catch (e) {
    message.error(e instanceof Error ? e.message : '학생 정보를 불러오지 못했습니다.')
    router.replace('/students')
  }
}
onMounted(load)

const s = computed(() => detail.value?.student)
const relation = { MOTHER: '어머니', FATHER: '아버지', GRANDPARENT: '조부모', OTHER: '기타' }

// 출결 히트맵: 최근 8주 × 요일
const { base } = useChartBase()
const heat = computed(() => {
  const att = detail.value?.attendance ?? []
  const start = dayjs().subtract(7, 'week').startOf('week').add(1, 'day')
  const days = ['월', '화', '수', '목', '금', '토']
  const scoreOf: Record<string, number> = { PRESENT: 3, LATE: 2, EARLY_LEAVE: 2, EXCUSED: 1, ABSENT: 0 }
  return days.map((d, di) => ({
    name: d,
    data: Array.from({ length: 8 }, (_, w) => {
      const day = start.add(w, 'week').add(di, 'day').format('YYYY-MM-DD')
      const rec = att.find((a) => a.date === day)
      return { x: start.add(w, 'week').format('M/D'), y: rec ? scoreOf[rec.status]! : -1 }
    }),
  })).reverse()
})
const heatOptions = computed(() =>
  base({
    chart: { type: 'heatmap', height: 220 },
    stroke: { width: 3, colors: ['var(--surface)'] },
    plotOptions: {
      heatmap: {
        radius: 5,
        enableShades: false,
        colorScale: {
          ranges: [
            { from: -1, to: -1, color: '#2a3550', name: '수업 없음' },
            { from: 0, to: 0, color: '#d03b3b', name: '결석' },
            { from: 1, to: 1, color: '#7f88a3', name: '사유결석' },
            { from: 2, to: 2, color: '#fab219', name: '지각·조퇴' },
            { from: 3, to: 3, color: '#0ca30c', name: '출석' },
          ],
        },
      },
    },
    legend: { show: true, position: 'bottom' },
    tooltip: { y: { formatter: (v: number) => ['수업 없음', '결석', '사유결석', '지각·조퇴', '출석'][v + 1] ?? '' } },
  }),
)

const scoreOptions = computed(() =>
  base({
    chart: { type: 'line', height: 220 },
    stroke: { width: [2.5, 2], curve: 'straight', dashArray: [0, 0] },
    markers: { size: 5 },
    xaxis: { categories: detail.value?.exams.map((e) => e.name) ?? [] },
    yaxis: { min: 0, max: 100 },
    legend: { position: 'top', horizontalAlign: 'right' },
  }),
)
const scoreSeries = computed(() => [
  { name: '내 점수', data: detail.value?.exams.map((e) => e.score ?? 0) ?? [] },
  { name: '반 평균', data: detail.value?.exams.map((e) => Math.round(e.average)) ?? [] },
])

type AttRow = StudentDetail['attendance'][number]
type InvRow = StudentDetail['invoices'][number]
const attColumns: DataTableColumns<AttRow> = [
  { title: '날짜', key: 'date', render: (r) => date(r.date, 'M/D (dd)') },
  { title: '수업', key: 'className' },
  { title: '상태', key: 'status', render: (r) => ATTENDANCE[r.status].label },
]
const invoiceColumns: DataTableColumns<InvRow> = [
  { title: '청구월', key: 'billingMonth' },
  { title: '내용', key: 'title' },
  { title: '청구액', key: 'total', render: (r) => won(r.total) },
  { title: '납부액', key: 'paid', render: (r) => won(r.paid) },
  { title: '상태', key: 'status', render: (r) => INVOICE_STATUS[r.status].label },
]
const STATUS_ACTION = { ENROLLED: '복원 (재원)', PAUSED: '휴원', WITHDRAWN: '퇴원' } as const
const statusOptions = computed(() =>
  (['ENROLLED', 'PAUSED', 'WITHDRAWN'] as const).filter((v) => v !== s.value?.status).map((v) => ({ label: STATUS_ACTION[v], value: v })),
)

// 학부모 포털 초대
const inviting = ref<string | null>(null)
const invite = ref<{ guardianId: string; guardian: string; result: PortalInviteResult } | null>(null)
// 초대를 만들기만 하고, 팝업에서 문자·메일 중 골라 보낸다
async function openInvite(g: { id: string; name: string }) {
  inviting.value = g.id
  try {
    invite.value = { guardianId: g.id, guardian: g.name, result: await inviteGuardianToPortal(s.value!.id, g.id) }
    inviteEmail.value = s.value!.email ?? ''
    inviteSent.value = { SMS: false, EMAIL: false }
  } catch (e) {
    message.error(e instanceof Error ? e.message : '초대하지 못했습니다.')
  } finally {
    inviting.value = null
  }
}
const inviteEmail = ref('')
const inviteSending = ref<PortalInviteChannel | null>(null)
const inviteSent = ref<Record<PortalInviteChannel, boolean>>({ SMS: false, EMAIL: false })
async function deliverInvite(channel: PortalInviteChannel) {
  const inv = invite.value
  if (!inv) return
  const email = inviteEmail.value.trim()
  if (channel === 'EMAIL' && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) return message.warning('받을 메일 주소를 확인하세요.')
  inviteSending.value = channel
  try {
    const r = await sendPortalInvite(s.value!.id, inv.guardianId, inv.result, channel, channel === 'EMAIL' ? email : undefined)
    if (r.sent) {
      inviteSent.value[channel] = true
      message.success(channel === 'SMS' ? '초대 문자를 보냈습니다.' : `${email}로 초대 메일을 보냈습니다.`)
    } else {
      message.warning(`${channel === 'SMS' ? '문자' : '메일'}를 보내지 못했습니다: ${r.skipReason ?? '알 수 없는 사유'}`)
    }
  } catch (e) {
    message.error(e instanceof Error ? e.message : '보내지 못했습니다.')
  } finally {
    inviteSending.value = null
  }
}

// 보호자 포털 계정 (아이디 확인·비밀번호 변경)
const accountGuardian = ref<{ id: string; name: string } | null>(null)

// 수정·삭제
const showEdit = ref(false)
function confirmDelete() {
  dialog.warning({
    title: '퇴원 학생 삭제',
    style: 'white-space: pre-line',
    content: `${s.value!.name} 학생을 삭제할까요?

상담 기록·상담 요청, 출결·등하원, 반 배정·수강료, 성적·과제·포인트, 사진, 이 학생에게만 연결된 보호자 정보 등 학생의 기록과 개인정보가 지워지며 되돌릴 수 없습니다.

수납 기록(결제가 있는 청구서·결제·환불)은 회계 근거로 남고 '(삭제된 학생)'으로 표시됩니다. 결제가 없는 청구서는 함께 지워집니다.`,
    positiveText: '삭제',
    negativeText: '취소',
    onPositiveClick: async () => {
      try {
        await deleteStudent(s.value!.id)
        message.success('학생을 삭제했습니다.')
        router.push('/students')
      } catch (e) {
        message.error(e instanceof Error ? e.message : '삭제하지 못했습니다.')
      }
    },
  })
}

// 휴원·퇴원 처리 (FR-AC-014)
const statusModal = ref(false)
const statusForm = ref({ to: 'PAUSED' as StudentStatus, at: Date.now(), reason: '' })
const savingStatus = ref(false)
function openStatus() {
  statusForm.value = { to: s.value!.status === 'ENROLLED' ? 'PAUSED' : 'ENROLLED', at: Date.now(), reason: '' }
  statusModal.value = true
}
async function saveStatus() {
  const f = statusForm.value
  if (f.to !== 'ENROLLED' && !f.reason.trim()) return message.warning('휴원·퇴원 사유를 입력하세요.')
  savingStatus.value = true
  try {
    const r = await changeStudentStatus(s.value!.id, f.to, dayjs(f.at).format('YYYY-MM-DD'), f.reason)
    statusModal.value = false
    message.success(
      f.to === 'ENROLLED'
        ? '재원으로 복원했습니다. 반 배정과 수강료는 다시 등록하세요.'
        : `${STUDENT_STATUS[f.to].label} 처리했습니다. 반 배정 ${r.endedEnrollments}건·수강료 ${r.endedTuitions}건을 종료했고, 다음 달부터 일괄 청구에서 빠집니다.`,
    )
    load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '처리하지 못했습니다.')
  } finally {
    savingStatus.value = false
  }
}

// 상담 기록 등록 (FR-AC-021)
const CHANNEL = { VISIT: '방문', PHONE: '전화', MESSAGE: '메시지', ONLINE: '온라인' } as const
const channelOptions = Object.entries(CHANNEL).map(([value, label]) => ({ label, value }))
const noteModal = ref(false)
const noteForm = ref({ channel: 'PHONE' as keyof typeof CHANNEL, at: Date.now(), content: '' })
const savingNote = ref(false)
function openNote() {
  noteForm.value = { channel: 'PHONE', at: Date.now(), content: '' }
  noteModal.value = true
}
async function saveNote() {
  const f = noteForm.value
  if (!f.content.trim()) return message.warning('상담 내용을 입력하세요.')
  if (f.at > Date.now()) return message.warning('상담 일시는 미래일 수 없습니다.')
  savingNote.value = true
  try {
    await addStudentConsultNote(s.value!.id, { channel: f.channel, content: f.content.trim(), consultedAt: new Date(f.at).toISOString() })
    noteModal.value = false
    message.success('상담 기록을 등록했습니다.')
    load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '상담 기록을 등록하지 못했습니다.')
  } finally {
    savingNote.value = false
  }
}
function confirmDeleteNote(n: StudentDetail['consultNotes'][number]) {
  dialog.warning({
    title: '상담 기록 삭제',
    content: `${date(n.at, 'YYYY.MM.DD HH:mm')} ${CHANNEL[n.channel]} 상담 기록을 삭제할까요? 되돌릴 수 없습니다.`,
    positiveText: '삭제',
    negativeText: '취소',
    onPositiveClick: async () => {
      try {
        await deleteConsultNote(n.id)
        message.success('상담 기록을 삭제했습니다.')
        load()
      } catch (e) {
        message.error(e instanceof Error ? e.message : '삭제하지 못했습니다.')
      }
    },
  })
}
</script>

<template>
  <div v-if="detail && s" class="page">
    <section class="profile card rise">
      <div class="cover" />
      <div class="profile-body">
        <div class="big-av" :class="{ photo: !!photo }">
          <img v-if="photo" :src="photo" :alt="`${s.name} 사진`" title="크게 보기" @click="photoZoom = true" />
          <template v-else>{{ s.name.slice(0, 1) }}</template>
        </div>
        <div class="who">
          <div class="row">
            <h1>{{ s.name }}</h1>
            <StatusBadge :tone="STUDENT_STATUS[s.status].tone" :label="STUDENT_STATUS[s.status].label" />
          </div>
          <div class="muted meta">
            <span><School :size="14" /> {{ s.schoolName }} {{ s.grade }}</span>
            <span>학생 번호 {{ s.studentNo }}</span>
            <span>등록 {{ date(s.enrolledOn) }}</span>
            <span v-if="s.phone"><Phone :size="14" /> {{ pii ? (pii.phone ?? '-') : maskPhone(s.phone) }}</span>
            <span v-if="s.email"><Mail :size="14" /> {{ s.email }}</span>
          </div>
        </div>
        <div class="row actions">
          <NButton secondary @click="router.push('/messages/send')"><template #icon><Mail :size="16" /></template>메시지</NButton>
          <NButton secondary @click="showEdit = true"><template #icon><Pencil :size="16" /></template>수정</NButton>
          <NButton type="primary" ghost @click="openStatus">{{ s.status === 'ENROLLED' ? '휴원·퇴원 처리' : '상태 변경 (복원)' }}</NButton>
          <NButton v-if="s.status === 'WITHDRAWN'" quaternary type="error" title="삭제 (퇴원 학생만 가능)" @click="confirmDelete"><template #icon><Trash2 :size="16" /></template></NButton>
        </div>
      </div>
      <div class="kpi-row">
        <div><span class="muted">수강 반</span><b>{{ detail.classes.length }}개</b></div>
        <div><span class="muted">누적 출석률</span><b>{{ percent(detail.attendanceRate) }}</b></div>
        <div><span class="muted">미납 금액</span><b :class="{ bad: detail.invoices.some((i) => i.status === 'UNPAID' || i.status === 'PARTIAL') }">{{ won(detail.invoices.filter((i) => i.status === 'UNPAID' || i.status === 'PARTIAL').reduce((a, i) => a + i.total - i.paid, 0)) }}</b></div>
        <div><span class="muted">최근 시험</span><b>{{ detail.exams[0]?.score ?? '-' }}{{ detail.exams[0]?.score != null ? '점' : '' }}</b></div>
      </div>
    </section>

    <div class="grid layout">
      <div class="main-col">
        <NTabs v-model:value="tab" type="segment" animated class="card rise tabs">
          <NTabPane name="att" tab="출결">
            <h4 class="sub">최근 8주 출결</h4>
            <VueApexCharts type="heatmap" height="220" :options="heatOptions" :series="heat" />
            <NDataTable size="small" :columns="attColumns" :data="detail.attendance.slice(0, 12)" :bordered="false" />
          </NTabPane>
          <NTabPane name="score" tab="시험 성적">
            <NEmpty v-if="!detail.exams.length" description="시험 기록이 없습니다" />
            <VueApexCharts v-else type="line" height="220" :options="scoreOptions" :series="scoreSeries" />
          </NTabPane>
          <NTabPane v-if="STUDY" name="study" tab="학습·진도">
            <StudentStudyReport :fixed-student-id="s.id" />
          </NTabPane>
          <NTabPane name="bill" tab="수강료·수납">
            <h4 class="sub">수강료</h4>
            <StudentTuitionPanel :student-id="s.id" @changed="load" />
            <h4 class="sub">청구 내역</h4>
            <NDataTable size="small" :bordered="false" :columns="invoiceColumns" :data="detail.invoices" />
          </NTabPane>
          <NTabPane name="consult" tab="상담 기록">
            <div class="row note-head">
              <h4 class="sub">상담 기록 {{ detail.consultNotes.length }}건</h4>
              <NButton size="small" type="primary" secondary @click="openNote"><template #icon><Plus :size="15" /></template>상담 기록 추가</NButton>
            </div>
            <NEmpty v-if="!detail.consultNotes.length" description="상담 기록이 없습니다" />
            <NTimeline>
              <NTimelineItem v-for="n in detail.consultNotes" :key="n.id" :time="date(n.at, 'YYYY.MM.DD HH:mm')">
                <template #header>
                  <div class="row note-title">
                    <span>{{ n.counselor ?? '-' }} · {{ CHANNEL[n.channel] }}</span>
                    <NButton size="tiny" quaternary circle type="error" title="삭제" aria-label="상담 기록 삭제" @click="confirmDeleteNote(n)"><template #icon><Trash2 :size="13" /></template></NButton>
                  </div>
                </template>
                <div class="note-body">{{ n.content }}</div>
              </NTimelineItem>
            </NTimeline>
            <StudentParentRequests :student-id="s.id" />
          </NTabPane>
        </NTabs>
      </div>

      <div class="side-col">
        <!-- 수강 중인 반이 없으면 영역을 숨긴다 -->
        <section v-if="detail.classes.length" class="card rise">
          <h3 class="card-title">수강 중인 반</h3>
          <div v-for="c in detail.classes" :key="c.id" class="list-row">
            <div class="grow">
              <strong>{{ c.name }}</strong>
              <div class="muted small">
                {{ c.teacher }} 강사 ·
                <template v-if="c.studentTuition !== null">월 {{ won(c.studentTuition) }}<template v-if="c.studentTuition !== c.tuition"> (기본 {{ won(c.tuition) }})</template></template>
                <a v-else class="link" @click="tab = 'bill'">수강료 미등록</a>
              </div>
            </div>
            <NButton text @click="router.push('/classes')"><ArrowUpRight :size="16" /></NButton>
          </div>
        </section>
        <StudentScheduleCard v-if="isReal('classes')" :student-id="s.id" />
        <section class="card rise">
          <h3 class="card-title">보호자</h3>
          <div v-for="g in s.guardians" :key="g.id" class="list-row">
            <div class="grow">
              <strong>{{ g.name }}</strong> <span class="muted small">{{ relation[g.relation] }}</span>
              <div class="muted small">{{ pii?.guardians[g.id] ?? (g.phone || '-') }}</div>
            </div>
            <StatusBadge v-if="g.isPrimary" tone="info" label="기본 수신" />
            <StatusBadge v-if="g.portalLinked" tone="good" label="포털 가입" />
            <NButton v-if="g.portalLinked" size="tiny" secondary title="학부모 포털 아이디 확인·비밀번호 변경" @click="accountGuardian = { id: g.id, name: g.name }">계정</NButton>
            <NButton v-else size="tiny" secondary :loading="inviting === g.id" title="72시간 유효한 가입 링크를 만들고 문자·메일로 보냅니다" @click="openInvite(g)">포털 초대</NButton>
          </div>
          <div v-if="detail.siblings.length" class="siblings">
            <Users :size="14" /> 형제·자매:
            <a v-for="sb in detail.siblings" :key="sb.id" @click="router.push(`/students/${sb.id}`).then(load)">{{ sb.name }}({{ sb.grade }})</a>
          </div>
        </section>
        <section v-if="s.memo || s.statusReason" class="card rise">
          <h3 class="card-title">메모</h3>
          <p class="text-2">{{ s.memo }}</p>
          <p v-if="s.statusReason" class="muted small">상태 사유: {{ s.statusReason }}<template v-if="s.withdrawnOn"> · 퇴원일 {{ date(s.withdrawnOn) }}</template></p>
        </section>
        <section v-if="history.length" class="card rise">
          <h3 class="card-title">상태 변경 이력</h3>
          <div v-for="(h, i) in history" :key="i" class="list-row">
            <div class="grow">
              <strong>{{ h.fromStatus ? STUDENT_STATUS[h.fromStatus].label : '-' }} → {{ STUDENT_STATUS[h.toStatus].label }}</strong>
              <div class="muted small">{{ date(h.effectiveOn) }} 적용<template v-if="h.reason"> · {{ h.reason }}</template><template v-if="h.changedBy"> · {{ h.changedBy }}</template></div>
            </div>
          </div>
        </section>
      </div>
    </div>

    <NModal :show="!!invite" preset="card" title="학부모 포털 초대" style="max-width: 480px" @update:show="(v: boolean) => !v && (invite = null)">
      <template v-if="invite">
        <p class="text-2">{{ invite.guardian }} 보호자님 초대를 만들었습니다. 아직 보내지 않았습니다. 아래에서 문자나 메일로 보내거나, 링크를 복사해 직접 전달하세요. 링크는 {{ date(invite.result.expiresAt, 'M월 D일 HH:mm') }}까지 쓸 수 있습니다.</p>
        <div class="invite-code">
          <span class="muted small">초대 코드 (로그인 화면 → 학부모 가입에서 입력)</span>
          <b>{{ invite.result.code }}</b>
        </div>
        <span class="muted small">초대 링크</span>
        <CopyField :value="invite.result.link" />
        <div class="send-box">
          <div class="send-row">
            <MessageSquare :size="16" class="muted" />
            <div class="grow">
              <strong>문자</strong>
              <div class="muted small">{{ invite.result.phoneMasked || '휴대폰 번호 없음' }} · 메시지 포인트 차감</div>
            </div>
            <NButton size="small" :type="inviteSent.SMS ? 'default' : 'primary'" secondary :loading="inviteSending === 'SMS'" :disabled="!invite.result.phoneMasked || !!inviteSending" @click="deliverInvite('SMS')">
              <template v-if="inviteSent.SMS" #icon><Check :size="14" /></template>{{ inviteSent.SMS ? '다시 보내기' : '문자 보내기' }}
            </NButton>
          </div>
          <div class="send-row">
            <Mail :size="16" class="muted" />
            <div class="grow">
              <strong>메일</strong>
              <NInput v-model:value="inviteEmail" size="small" placeholder="보호자 메일 주소" :input-props="{ type: 'email', autocomplete: 'off' }" @keyup.enter="deliverInvite('EMAIL')" />
            </div>
            <NButton size="small" :type="inviteSent.EMAIL ? 'default' : 'primary'" secondary :loading="inviteSending === 'EMAIL'" :disabled="!!inviteSending" @click="deliverInvite('EMAIL')">
              <template v-if="inviteSent.EMAIL" #icon><Check :size="14" /></template>{{ inviteSent.EMAIL ? '다시 보내기' : '메일 보내기' }}
            </NButton>
          </div>
        </div>
        <p class="muted small">보호자는 링크에서 휴대폰 뒤 4자리를 확인하고 아이디를 만들면 포털을 쓸 수 있습니다. 다시 초대하면 이전 링크는 무효가 됩니다.</p>
      </template>
    </NModal>

    <StudentFormDrawer v-model:show="showEdit" :student-id="s.id" @saved="load" />

    <GuardianAccountDialog :student-id="s.id" :guardian="accountGuardian" @close="accountGuardian = null" />

    <NModal v-model:show="noteModal" preset="card" title="상담 기록 추가" style="max-width: 480px">
      <div class="modal-form">
        <div class="muted small">{{ s.name }} 학생 · 상담자는 로그인한 사용자로 기록됩니다.</div>
        <NSelect v-model:value="noteForm.channel" :options="channelOptions" />
        <NDatePicker v-model:value="noteForm.at" type="datetime" :is-date-disabled="(t: number) => t > Date.now()" />
        <NInput v-model:value="noteForm.content" type="textarea" placeholder="상담 내용 (예: 중간고사 결과 공유, 클리닉 추가 권유)" :rows="5" maxlength="4000" show-count />
      </div>
      <template #footer>
        <div class="row" style="justify-content: flex-end">
          <NButton @click="noteModal = false">취소</NButton>
          <NButton type="primary" :loading="savingNote" @click="saveNote">등록</NButton>
        </div>
      </template>
    </NModal>

    <NModal v-model:show="statusModal" preset="card" title="학생 상태 변경" style="max-width: 440px">
      <div class="modal-form">
        <div class="muted small">현재 상태: <b>{{ STUDENT_STATUS[s.status].label }}</b></div>
        <NSelect v-model:value="statusForm.to" :options="statusOptions" />
        <NDatePicker v-model:value="statusForm.at" type="date" />
        <NInput v-model:value="statusForm.reason" type="textarea" :placeholder="statusForm.to === 'ENROLLED' ? '메모 (선택)' : '사유 (예: 이사, 타 학원 이동) — 필수'" :rows="3" />
        <p v-if="statusForm.to === 'ENROLLED'" class="muted small">재원으로 돌아오면 재원생 한도를 다시 확인합니다. 반 배정과 수강료는 자동으로 되살아나지 않으니 학생 수정에서 다시 등록하세요.</p>
        <p v-else class="muted small">적용일로 반 배정이 끝나고, 학생 수강료는 그 달까지만 청구되어 다음 달부터 월 일괄 청구에서 빠집니다.</p>
      </div>
      <template #footer>
        <div class="row" style="justify-content: flex-end">
          <NButton @click="statusModal = false">취소</NButton>
          <NButton type="primary" :loading="savingStatus" @click="saveStatus">저장</NButton>
        </div>
      </template>
    </NModal>

    <NModal v-model:show="photoZoom" preset="card" :title="`${s.name} 사진`" style="width: auto; max-width: 92vw" content-style="padding: 0 16px 16px">
      <img v-if="photo" :src="photo" :alt="`${s.name} 사진`" class="photo-zoom" @click="photoZoom = false" />
    </NModal>
  </div>
</template>

<style scoped>
.profile {
  padding: 0;
  overflow: hidden;
  margin-bottom: 18px;
}
.cover {
  height: 96px;
  background: var(--brand-grad);
  opacity: 0.85;
}
/* 사진만 커버에 걸치고 이름·버튼은 커버 아래에 둔다 (커버는 opacity 때문에 일반 요소보다 위에 그려짐) */
.profile-body {
  position: relative;
  display: flex;
  align-items: flex-start;
  gap: 18px;
  padding: 0 24px;
  margin-top: -36px;
  flex-wrap: wrap;
}
.profile-body > .who,
.profile-body > .actions {
  margin-top: 46px;
}
.big-av {
  width: 88px;
  height: 88px;
  border-radius: 24px;
  display: grid;
  place-items: center;
  font-size: 34px;
  font-weight: 800;
  color: #fff;
  background: linear-gradient(135deg, #f472b6, #8b7cff);
  border: 4px solid var(--surface);
  box-shadow: 0 12px 30px -10px rgba(0, 0, 0, 0.5);
}
.big-av.photo {
  width: 88px;
  height: 132px;
  padding: 0;
  overflow: hidden;
  background: var(--surface-2);
}
.big-av.photo img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
  cursor: zoom-in;
}
.photo-zoom {
  display: block;
  width: min(500px, 80vw, 53vh);
  aspect-ratio: 2 / 3;
  object-fit: contain;
  border-radius: 12px;
  cursor: zoom-out;
}
.who {
  flex: 1;
  min-width: 240px;
}
h1 {
  margin: 0;
  font-size: 24px;
}
.meta {
  display: flex;
  gap: 14px;
  flex-wrap: wrap;
  font-size: 13px;
  margin-top: 4px;
}
.meta span {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
.actions {
  padding-bottom: 4px;
  flex-wrap: wrap;
}
.kpi-row {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 1px;
  margin-top: 20px;
  border-top: 1px solid var(--border);
}
.kpi-row div {
  padding: 16px 24px;
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 12.5px;
}
.kpi-row b {
  font-size: 20px;
}
.kpi-row b.bad {
  color: var(--critical-text);
}
.layout {
  grid-template-columns: minmax(0, 2fr) minmax(0, 1fr);
}
.side-col {
  display: grid;
  gap: 18px;
  align-content: start;
}
.tabs {
  padding: 16px 20px;
}
.sub {
  margin: 14px 0 0;
  font-size: 13px;
  color: var(--text-2);
}
.note-head {
  justify-content: space-between;
  align-items: center;
  margin-bottom: 12px;
}
.note-head .sub {
  margin: 0;
}
.note-title {
  align-items: center;
  gap: 6px;
}
.note-body {
  white-space: pre-wrap;
}
.grow {
  flex: 1;
}
.small {
  font-size: 12.5px;
}
.siblings {
  margin-top: 12px;
  font-size: 12.5px;
  display: flex;
  gap: 6px;
  align-items: center;
  flex-wrap: wrap;
}
.invite-code {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 4px;
  margin: 10px 0 14px;
  padding: 12px;
  border-radius: 12px;
  background: var(--surface-2);
}
.send-box {
  display: flex;
  flex-direction: column;
  gap: 10px;
  margin: 14px 0 6px;
  padding: 12px;
  border: 1px solid var(--border);
  border-radius: 12px;
}
.send-row {
  display: flex;
  align-items: center;
  gap: 10px;
}
.send-row .grow {
  min-width: 0;
}
.send-row .n-input {
  margin-top: 4px;
}
.invite-code b {
  font-size: 26px;
  letter-spacing: 0.12em;
}
.link {
  color: var(--critical-text);
  cursor: pointer;
  font-weight: 600;
}
.siblings a {
  color: var(--brand);
  cursor: pointer;
  font-weight: 600;
}
.modal-form {
  display: grid;
  gap: 12px;
}
@media (max-width: 1100px) {
  .layout {
    grid-template-columns: 1fr;
  }
  .kpi-row {
    grid-template-columns: repeat(2, 1fr);
  }
}
</style>

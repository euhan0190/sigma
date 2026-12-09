<script setup lang="ts">
import { computed, h, onMounted, ref } from 'vue'
import { NButton, NDataTable, NDropdown, NForm, NFormItem, NInput, NModal, NRadioButton, NRadioGroup, NSelect, useDialog, useMessage, type DataTableColumns, type DropdownOption } from 'naive-ui'
import { Ellipsis, GraduationCap, Lock, Search, UserCog, UserPlus, Users } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatCard from '@/components/StatCard.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import CopyField from '@/components/CopyField.vue'
import {
  createGuardianUser,
  deleteAcademyUser,
  inviteMember,
  listAcademyUsers,
  listGuardianCandidates,
  resetAcademyUserPassword,
  ROLE_LABEL,
  setAcademyUserStatus,
  unlinkAcademyUserSocial,
  unlockAcademyUser,
  updateAcademyUser,
  USER_KIND_LABEL,
  USER_ROLE_LABEL,
  type AcademyUserRow,
  type GuardianCandidate,
  type UserKind,
} from '@/api/admin'
import type { RoleCode } from '@/api/types'
import { date, fromNow } from '@/utils/format'

/** 사용자·권한 > 사용자: 이 학원의 모든 로그인 계정(직원·학부모·학생) 추가·수정·삭제·비활성화·비밀번호 변경 */
const message = useMessage()
const dialog = useDialog()
const rows = ref<AcademyUserRow[]>([])
const loading = ref(false)
async function load() {
  loading.value = true
  try {
    rows.value = await listAcademyUsers()
  } catch (e) {
    message.error((e as Error).message)
  } finally {
    loading.value = false
  }
}
onMounted(load)
const fail = (e: unknown) => message.error((e as Error).message)

// ---------------------------------------------------------------- 필터
const kind = ref<UserKind | null>(null)
const state = ref<'ACTIVE' | 'DISABLED' | 'LOCKED' | null>(null)
const q = ref('')
const kindOptions = (['STAFF', 'GUARDIAN', 'STUDENT'] as const).map((k) => ({ label: USER_KIND_LABEL[k], value: k }))
const stateOptions = [
  { label: '사용 중', value: 'ACTIVE' },
  { label: '비활성', value: 'DISABLED' },
  { label: '잠김', value: 'LOCKED' },
]
const filtered = computed(() => {
  const term = q.value.trim().toLowerCase()
  return rows.value.filter(
    (r) =>
      (!kind.value || r.kind === kind.value) &&
      (!state.value || (state.value === 'LOCKED' ? r.locked : r.status === state.value)) &&
      (!term || [r.name, r.loginId, r.email, r.related].some((v) => v?.toLowerCase().includes(term))),
  )
})
const counts = computed(() => ({
  all: rows.value.length,
  staff: rows.value.filter((r) => r.kind === 'STAFF').length,
  guardian: rows.value.filter((r) => r.kind === 'GUARDIAN').length,
  student: rows.value.filter((r) => r.kind === 'STUDENT').length,
  locked: rows.value.filter((r) => r.locked).length,
  disabled: rows.value.filter((r) => r.status === 'DISABLED').length,
}))

// ---------------------------------------------------------------- 표
const SOCIAL: Record<string, string> = { NAVER: '네이버', KAKAO: '카카오', GOOGLE: 'Google' }
function stateBadge(r: AcademyUserRow) {
  if (r.accountStatus === 'WITHDRAWN') return h(StatusBadge, { tone: 'neutral', label: '탈퇴' })
  if (r.status === 'DISABLED') return h(StatusBadge, { tone: 'neutral', label: '비활성' })
  if (r.locked) return h(StatusBadge, { tone: 'critical', label: '잠김' })
  if (r.accountStatus === 'DORMANT') return h(StatusBadge, { tone: 'warning', label: '휴면' })
  return h(StatusBadge, { tone: 'good', label: '사용 중' })
}
function loginMethods(r: AcademyUserRow) {
  const parts = [r.hasPassword ? '비밀번호' : null, ...r.socialProviders.map((p) => SOCIAL[p] ?? p)].filter(Boolean)
  return h('div', null, [
    h('div', null, parts.join(' · ') || '-'),
    r.mfaEnabled ? h('div', { class: 'muted small' }, 'OTP 사용') : null,
    r.failedLoginCount > 0 && !r.locked ? h('div', { class: 'warn small' }, `로그인 실패 ${r.failedLoginCount}회`) : null,
  ])
}
const columns: DataTableColumns<AcademyUserRow> = [
  {
    title: '이름',
    key: 'name',
    sorter: (a, b) => a.name.localeCompare(b.name),
    render: (r) =>
      h('div', { class: 'name' }, [
        h('b', null, r.name),
        r.self ? h('span', { class: 'tag' }, '나') : null,
        r.shared ? h('span', { class: 'tag muted' }, '공용 계정') : null,
      ]),
  },
  { title: '구분', key: 'roleCode', width: 90, render: (r) => USER_ROLE_LABEL[r.roleCode] ?? r.roleCode },
  {
    title: '아이디',
    key: 'loginId',
    render: (r) => h('div', null, [h('div', { class: 'num' }, r.loginId ?? '-'), r.email ? h('div', { class: 'muted small' }, r.email) : null]),
  },
  { title: '연락처', key: 'phone', width: 130, render: (r) => h('span', { class: 'num' }, r.phone ?? '-') },
  {
    title: '연결 정보',
    key: 'related',
    render: (r) => (r.related ? h('span', null, r.kind === 'GUARDIAN' ? `자녀 ${r.related}` : r.related) : h('span', { class: 'muted' }, '-')),
  },
  { title: '로그인 수단', key: 'login', render: loginMethods },
  {
    title: '마지막 로그인',
    key: 'lastLoginAt',
    width: 120,
    sorter: (a, b) => (a.lastLoginAt ?? '').localeCompare(b.lastLoginAt ?? ''),
    render: (r) => h('div', null, [h('div', null, r.lastLoginAt ? fromNow(r.lastLoginAt) : '없음'), h('div', { class: 'muted small' }, `가입 ${date(r.joinedOn)}`)]),
  },
  { title: '상태', key: 'status', width: 100, render: stateBadge },
  {
    title: '',
    key: 'actions',
    width: 52,
    render: (r) => {
      const options = menuOptions(r)
      return options.length
        ? h(NDropdown, { trigger: 'click', options, onSelect: (key: string) => onAction(r, key) }, () => h(NButton, { size: 'small', quaternary: true, circle: true }, { icon: () => h(Ellipsis, { size: 16 }) }))
        : null
    },
  },
]

// ---------------------------------------------------------------- 행 동작
/** 간편 로그인 연결 해제 메뉴: 본인 것은 언제나, 다른 사람 것은 수정 권한이 있을 때 (공용 계정은 본인만) */
function socialOptions(r: AcademyUserRow): DropdownOption[] {
  if (!r.socialProviders.length || !(r.self || r.editable)) return []
  return [
    { type: 'divider', key: 'ds' },
    ...r.socialProviders.map((p) => ({ label: `${SOCIAL[p] ?? p} 연결 해제`, key: `social:${p}`, disabled: r.shared && !r.self })),
  ]
}

function menuOptions(r: AcademyUserRow): DropdownOption[] {
  if (!r.editable) {
    const social = socialOptions(r)
    return social.length ? social.slice(1) : []
  }
  const options: DropdownOption[] = [{ label: '정보 수정', key: 'edit' }]
  if (r.locked) options.push({ label: '잠금 해제', key: 'unlock' })
  options.push({ label: '비밀번호 변경', key: 'password', disabled: r.shared || !r.hasPassword })
  options.push(r.status === 'ACTIVE' ? { label: '비활성화', key: 'disable' } : { label: '다시 활성화', key: 'enable' })
  options.push(...socialOptions(r))
  options.push({ type: 'divider', key: 'd' })
  options.push({ label: '삭제', key: 'delete', props: { style: 'color: var(--critical-text)' } })
  return options
}

async function onAction(r: AcademyUserRow, key: string) {
  if (key === 'edit') return openEdit(r)
  if (key === 'password') return openPassword(r)
  if (key === 'delete') return confirmDelete(r)
  if (key === 'disable') return confirmDisable(r)
  if (key.startsWith('social:')) return confirmUnlinkSocial(r, key.slice('social:'.length))
  try {
    if (key === 'unlock') {
      await unlockAcademyUser(r.id)
      message.success(`${r.name}님 계정의 잠금을 풀었습니다.`)
    } else if (key === 'enable') {
      await setAcademyUserStatus(r.id, 'ACTIVE')
      message.success(`${r.name}님 계정을 다시 활성화했습니다.`)
    }
    load()
  } catch (e) {
    fail(e)
  }
}

function confirmUnlinkSocial(r: AcademyUserRow, provider: string) {
  const label = SOCIAL[provider] ?? provider
  dialog.warning({
    title: `${label} 연결 해제`,
    content: `${r.name}님 계정에 연결된 ${label} 간편 로그인을 끊을까요? 이후 ${label}로 로그인하면 아이디·비밀번호로 다시 연결해야 합니다. 같은 ${label} 계정을 다른 아이디에 연결할 수도 있게 됩니다.`,
    positiveText: '연결 해제',
    negativeText: '취소',
    onPositiveClick: async () => {
      try {
        await unlinkAcademyUserSocial(r.id, provider)
        message.success(`${r.name}님 계정의 ${label} 연결을 해제했습니다.`)
        load()
      } catch (e) {
        fail(e)
      }
    },
  })
}

function confirmDisable(r: AcademyUserRow) {
  dialog.warning({
    title: '비활성화',
    content: `${r.name}님(${USER_ROLE_LABEL[r.roleCode] ?? r.roleCode})이 이 학원에 로그인하지 못하게 할까요? 기록은 그대로 남고, 언제든 다시 활성화할 수 있습니다. 다른 학원 이용에는 영향이 없습니다.`,
    positiveText: '비활성화',
    negativeText: '취소',
    onPositiveClick: async () => {
      try {
        await setAcademyUserStatus(r.id, 'DISABLED')
        message.success(`${r.name}님 계정을 비활성화했습니다.`)
        load()
      } catch (e) {
        fail(e)
      }
    },
  })
}

function confirmDelete(r: AcademyUserRow) {
  const detail =
    r.kind === 'STAFF'
      ? '수업·출결·상담 등 업무 기록이 있는 직원은 삭제되지 않으니 비활성화하세요.'
      : r.kind === 'GUARDIAN'
        ? '학부모 포털 계정과 보호자 연결만 지우고, 학생에 등록된 보호자 정보는 그대로 둡니다. 나중에 다시 계정을 만들 수 있습니다.'
        : '학생 계정 연결만 지우고, 학생 정보는 그대로 둡니다.'
  dialog.warning({
    title: '사용자 삭제',
    content: `${r.name}님 계정을 이 학원에서 삭제할까요? 되돌릴 수 없습니다. ${detail} 다른 곳에서 쓰지 않는 계정이면 로그인도 막히고 아이디를 다시 쓸 수 있게 됩니다.`,
    positiveText: '삭제',
    negativeText: '취소',
    onPositiveClick: async () => {
      try {
        await deleteAcademyUser(r)
        message.success(`${r.name}님 계정을 삭제했습니다.`)
        load()
      } catch (e) {
        fail(e)
      }
    },
  })
}

// ---------------------------------------------------------------- 임시 비밀번호 안내 (한 번만 보여준다)
const issued = ref<{ title: string; name: string; loginId: string | null; temporaryPassword: string } | null>(null)

// ---------------------------------------------------------------- 비밀번호 변경
const pwTarget = ref<AcademyUserRow | null>(null)
const pwMode = ref<'temp' | 'typed'>('temp')
const pwValue = ref('')
const pwConfirm = ref('')
const pwSaving = ref(false)
function openPassword(r: AcademyUserRow) {
  pwTarget.value = r
  pwMode.value = 'temp'
  pwValue.value = ''
  pwConfirm.value = ''
}
const PW_RULE = /^(?=.*[A-Za-z])(?=.*\d).{8,64}$/
async function savePassword() {
  const r = pwTarget.value
  if (!r) return
  if (pwMode.value === 'typed') {
    if (!PW_RULE.test(pwValue.value)) return message.warning('비밀번호는 8~64자, 영문과 숫자를 모두 포함해야 합니다.')
    if (pwValue.value !== pwConfirm.value) return message.warning('비밀번호 확인이 일치하지 않습니다.')
  }
  pwSaving.value = true
  try {
    const res = await resetAcademyUserPassword(r.id, pwMode.value === 'typed' ? pwValue.value : undefined)
    pwTarget.value = null
    if (res.temporaryPassword) issued.value = { title: '임시 비밀번호', name: r.name, loginId: res.loginId, temporaryPassword: res.temporaryPassword }
    else message.success(`${r.name}님의 비밀번호를 바꿨습니다. 로그인된 기기는 모두 로그아웃됩니다.`)
    load()
  } catch (e) {
    fail(e)
  } finally {
    pwSaving.value = false
  }
}

// ---------------------------------------------------------------- 정보 수정
const editing = ref<AcademyUserRow | null>(null)
const editForm = ref({ name: '', loginId: '', email: '', phone: '', roleCode: 'TEACHER' as RoleCode })
const editSaving = ref(false)
const staffRoleOptions = (['MANAGER', 'STAFF', 'TEACHER'] as const).map((r) => ({ label: ROLE_LABEL[r], value: r }))
function openEdit(r: AcademyUserRow) {
  editing.value = r
  // 연락처는 가려진 값만 받으므로 비워 두고, 입력했을 때만 바꾼다
  editForm.value = { name: r.name, loginId: r.loginId ?? '', email: r.email ?? '', phone: '', roleCode: (r.kind === 'STAFF' ? r.roleCode : 'TEACHER') as RoleCode }
}
async function saveEdit() {
  const r = editing.value
  if (!r) return
  const f = editForm.value
  if (!f.name.trim()) return message.warning('이름을 입력하세요.')
  if (!/^[a-zA-Z0-9._-]{4,30}$/.test(f.loginId.trim())) return message.warning('아이디는 영문·숫자 4~30자입니다.')
  editSaving.value = true
  try {
    await updateAcademyUser(r.id, {
      name: f.name.trim(),
      loginId: f.loginId.trim(),
      email: f.email.trim(),
      phone: f.phone.trim() ? f.phone.trim() : null,
      roleCode: r.kind === 'STAFF' ? f.roleCode : null,
    })
    message.success(`${f.name.trim()}님 정보를 수정했습니다.`)
    editing.value = null
    load()
  } catch (e) {
    fail(e)
  } finally {
    editSaving.value = false
  }
}

// ---------------------------------------------------------------- 사용자 추가 (직원 · 학부모)
const adding = ref(false)
const addKind = ref<'STAFF' | 'GUARDIAN'>('STAFF')
const addSaving = ref(false)
const staffForm = ref({ name: '', roleCode: 'TEACHER' as RoleCode, loginId: '', phone: '', email: '' })
const guardianForm = ref({ guardianId: null as string | null, loginId: '', password: '', email: '' })
const candidates = ref<GuardianCandidate[]>([])
const candidateOptions = computed(() =>
  candidates.value.map((c) => ({ label: `${c.name} · ${c.phone}${c.children ? ` · 자녀 ${c.children}` : ''}`, value: c.id })),
)
async function openAdd() {
  adding.value = true
  addKind.value = 'STAFF'
  staffForm.value = { name: '', roleCode: 'TEACHER', loginId: '', phone: '', email: '' }
  guardianForm.value = { guardianId: null, loginId: '', password: '', email: '' }
  try {
    candidates.value = await listGuardianCandidates()
  } catch {
    candidates.value = []
  }
}
async function saveAdd() {
  addSaving.value = true
  try {
    if (addKind.value === 'STAFF') {
      const f = staffForm.value
      if (!f.name.trim() || !f.loginId.trim()) return message.warning('이름과 로그인 아이디를 입력하세요.')
      const res = await inviteMember({ name: f.name.trim(), roleCode: f.roleCode, loginId: f.loginId.trim(), phone: f.phone.trim(), email: f.email.trim(), subject: null, address: '', memo: '' })
      adding.value = false
      if (res) issued.value = { title: '직원 계정을 만들었습니다', name: f.name.trim(), loginId: res.loginId, temporaryPassword: res.temporaryPassword }
      else message.success(`${f.name.trim()}님을 등록했습니다.`)
    } else {
      const f = guardianForm.value
      if (!f.guardianId) return message.warning('보호자를 선택하세요.')
      if (!/^[a-zA-Z0-9._-]{4,30}$/.test(f.loginId.trim())) return message.warning('아이디는 영문·숫자 4~30자입니다.')
      if (f.password && !PW_RULE.test(f.password)) return message.warning('비밀번호는 8~64자, 영문과 숫자를 모두 포함해야 합니다.')
      const name = candidates.value.find((c) => c.id === f.guardianId)?.name ?? ''
      const res = await createGuardianUser({ guardianId: f.guardianId, loginId: f.loginId.trim(), password: f.password, email: f.email.trim() })
      adding.value = false
      if (res.temporaryPassword) issued.value = { title: '학부모 계정을 만들었습니다', name, loginId: res.loginId, temporaryPassword: res.temporaryPassword }
      else message.success(`${name}님의 학부모 계정을 만들었습니다. 아이디 ${res.loginId}`)
    }
    load()
  } catch (e) {
    fail(e)
  } finally {
    addSaving.value = false
  }
}
</script>

<template>
  <div class="page">
    <PageHeader title="사용자" description="이 학원에 로그인하는 모든 계정(원장·직원·강사·학부모·학생)을 추가·수정·삭제하고, 비활성화·잠금 해제·비밀번호 변경을 합니다.">
      <NButton type="primary" @click="openAdd"><template #icon><UserPlus :size="16" /></template>사용자 추가</NButton>
    </PageHeader>

    <div class="grid grid-4 kpis">
      <StatCard label="전체 사용자" :value="counts.all" unit="명" :icon="Users" accent="#7c74ff" :hint="counts.disabled ? `비활성 ${counts.disabled}명` : ''" />
      <StatCard label="직원" :value="counts.staff" unit="명" :icon="UserCog" accent="#22d3ee" hint="원장·실장·행정·강사" />
      <StatCard label="학부모 · 학생" :value="counts.guardian + counts.student" unit="명" :icon="GraduationCap" accent="#3987e5" :hint="`학부모 ${counts.guardian} · 학생 ${counts.student}`" />
      <StatCard label="잠긴 계정" :value="counts.locked" unit="개" :icon="Lock" accent="#e66767" hint="로그인 실패로 잠김" />
    </div>

    <section class="card rise">
      <div class="filters">
        <NSelect v-model:value="kind" :options="kindOptions" placeholder="구분" clearable style="width: 120px" />
        <NSelect v-model:value="state" :options="stateOptions" placeholder="상태" clearable style="width: 120px" />
        <NInput v-model:value="q" placeholder="이름·아이디·이메일·자녀" clearable style="max-width: 240px">
          <template #prefix><Search :size="16" /></template>
        </NInput>
        <div class="spacer" />
        <span class="muted small">원장 계정과 내 계정은 내 정보에서 바꿉니다.</span>
      </div>
      <NDataTable :columns="columns" :data="filtered" :loading="loading" :row-key="(r: AcademyUserRow) => r.id" :pagination="{ pageSize: 15 }" :scroll-x="1100" />
    </section>

    <!-- 사용자 추가 -->
    <NModal v-model:show="adding" preset="card" title="사용자 추가" style="width: 480px">
      <NRadioGroup v-model:value="addKind" class="kind-switch">
        <NRadioButton value="STAFF">직원 (원장 제외)</NRadioButton>
        <NRadioButton value="GUARDIAN">학부모</NRadioButton>
      </NRadioGroup>
      <NForm v-if="addKind === 'STAFF'" label-placement="top">
        <NFormItem label="이름" required><NInput v-model:value="staffForm.name" maxlength="50" /></NFormItem>
        <NFormItem label="역할" required><NSelect v-model:value="staffForm.roleCode" :options="staffRoleOptions" /></NFormItem>
        <NFormItem label="로그인 아이디" required><NInput v-model:value="staffForm.loginId" placeholder="영문·숫자 4~30자 (모든 학원 통틀어 하나)" maxlength="30" /></NFormItem>
        <NFormItem label="휴대폰"><NInput v-model:value="staffForm.phone" placeholder="010-0000-0000" /></NFormItem>
        <NFormItem label="이메일"><NInput v-model:value="staffForm.email" /></NFormItem>
        <p class="muted small">임시 비밀번호가 만들어집니다. 과목·주소·비고는 직원 목록에서 입력하세요.</p>
      </NForm>
      <NForm v-else label-placement="top">
        <NFormItem label="보호자" required>
          <NSelect v-model:value="guardianForm.guardianId" :options="candidateOptions" filterable placeholder="학생에 등록된 보호자 중 계정이 없는 분" />
        </NFormItem>
        <p v-if="!candidates.length" class="muted small">계정을 만들 보호자가 없습니다. 학생 등록·수정에서 보호자를 먼저 입력하세요.</p>
        <NFormItem label="로그인 아이디" required><NInput v-model:value="guardianForm.loginId" placeholder="영문·숫자 4~30자 (모든 학원 통틀어 하나)" maxlength="30" /></NFormItem>
        <NFormItem label="비밀번호">
          <NInput v-model:value="guardianForm.password" type="password" show-password-on="click" placeholder="비워 두면 임시 비밀번호를 만듭니다" />
        </NFormItem>
        <NFormItem label="이메일"><NInput v-model:value="guardianForm.email" /></NFormItem>
        <p class="muted small">연락처는 학생에 등록된 보호자 번호를 씁니다. 학부모는 이 아이디로 로그인해 자녀 정보를 봅니다.</p>
      </NForm>
      <template #footer>
        <div class="footer">
          <NButton @click="adding = false">취소</NButton>
          <NButton type="primary" :loading="addSaving" @click="saveAdd">추가</NButton>
        </div>
      </template>
    </NModal>

    <!-- 정보 수정 -->
    <NModal :show="!!editing" preset="card" title="사용자 정보 수정" style="width: 460px" @update:show="(v: boolean) => !v && (editing = null)">
      <NForm v-if="editing" label-placement="top">
        <p v-if="editing.shared" class="notice small">다른 학원에도 속한 공용 계정이라 이름만 바꿀 수 있습니다.</p>
        <NFormItem label="이름" required><NInput v-model:value="editForm.name" maxlength="50" /></NFormItem>
        <NFormItem v-if="editing.kind === 'STAFF'" label="역할"><NSelect v-model:value="editForm.roleCode" :options="staffRoleOptions" /></NFormItem>
        <NFormItem label="로그인 아이디" required><NInput v-model:value="editForm.loginId" :disabled="editing.shared" maxlength="30" /></NFormItem>
        <NFormItem label="이메일"><NInput v-model:value="editForm.email" :disabled="editing.shared" /></NFormItem>
        <NFormItem label="휴대폰"><NInput v-model:value="editForm.phone" :disabled="editing.shared" :placeholder="editing.phone ? `${editing.phone} (바꿀 때만 입력)` : '010-0000-0000'" /></NFormItem>
      </NForm>
      <template #footer>
        <div class="footer">
          <NButton @click="editing = null">취소</NButton>
          <NButton type="primary" :loading="editSaving" @click="saveEdit">저장</NButton>
        </div>
      </template>
    </NModal>

    <!-- 비밀번호 변경 -->
    <NModal :show="!!pwTarget" preset="card" title="비밀번호 변경" style="width: 440px" @update:show="(v: boolean) => !v && (pwTarget = null)">
      <template v-if="pwTarget">
        <p><b>{{ pwTarget.name }}</b>님 ({{ pwTarget.loginId ?? '-' }})의 비밀번호를 바꿉니다. 잠금이 풀리고, 로그인된 모든 기기에서 로그아웃됩니다.</p>
        <NRadioGroup v-model:value="pwMode" class="kind-switch">
          <NRadioButton value="temp">임시 비밀번호 만들기</NRadioButton>
          <NRadioButton value="typed">직접 입력</NRadioButton>
        </NRadioGroup>
        <NForm v-if="pwMode === 'typed'" label-placement="top">
          <NFormItem label="새 비밀번호"><NInput v-model:value="pwValue" type="password" show-password-on="click" placeholder="8~64자, 영문과 숫자 포함" /></NFormItem>
          <NFormItem label="새 비밀번호 확인"><NInput v-model:value="pwConfirm" type="password" show-password-on="click" /></NFormItem>
        </NForm>
      </template>
      <template #footer>
        <div class="footer">
          <NButton @click="pwTarget = null">취소</NButton>
          <NButton type="primary" :loading="pwSaving" @click="savePassword">변경</NButton>
        </div>
      </template>
    </NModal>

    <!-- 임시 비밀번호 (한 번만) -->
    <NModal :show="!!issued" preset="card" :title="issued?.title ?? ''" style="width: 420px" :mask-closable="false" @update:show="(v: boolean) => !v && (issued = null)">
      <template v-if="issued">
        <p>
          <b>{{ issued.name }}</b>님의 로그인 정보입니다. 이 화면을 닫으면 임시 비밀번호를 다시 볼 수 없으니 지금 전달하세요. 로그인 후 비밀번호를 바꾸도록 안내하세요.
        </p>
        <div class="form">
          <label>아이디</label>
          <CopyField :value="issued.loginId ?? '-'" />
          <label>임시 비밀번호</label>
          <CopyField :value="issued.temporaryPassword" />
        </div>
      </template>
      <template #footer>
        <NButton type="primary" block @click="issued = null">확인</NButton>
      </template>
    </NModal>
  </div>
</template>

<style scoped>
.kpis {
  margin-bottom: 18px;
}
.filters {
  display: flex;
  gap: 10px;
  align-items: center;
  margin-bottom: 14px;
  flex-wrap: wrap;
}
.spacer {
  flex: 1;
}
.kind-switch {
  margin-bottom: 16px;
}
.footer {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
.notice {
  margin: 0 0 12px;
  padding: 8px 10px;
  border-radius: 8px;
  background: var(--surface-2);
  color: var(--text-2);
}
.form {
  display: grid;
  gap: 6px;
  margin-top: 12px;
}
.form label {
  font-size: 12px;
  color: var(--text-3);
}
:deep(.name) {
  display: flex;
  align-items: center;
  gap: 6px;
}
:deep(.tag) {
  font-size: 11px;
  padding: 1px 6px;
  border-radius: 6px;
  background: var(--surface-2);
  color: var(--brand);
  font-weight: 600;
}
:deep(.tag.muted) {
  color: var(--text-3);
}
:deep(.small) {
  font-size: 12px;
}
:deep(.warn) {
  color: var(--warning);
}
</style>

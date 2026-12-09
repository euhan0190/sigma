<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { NButton, NDropdown, NForm, NFormItem, NInput, NModal, NSelect, useDialog, useMessage, type DropdownOption } from 'naive-ui'
import { TEACHER_SUBJECTS } from '@/utils/labels'
import { Clock, Ellipsis, Mail, MapPin, Phone, ShieldCheck, StickyNote, UserPlus, Users } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { deleteMember, inviteMember, listMembers, ROLE_LABEL, setMemberStatus, STAFF_LIMIT, updateMember } from '@/api/admin'
import type { RoleCode } from '@/api/types'
import { date, maskPhone } from '@/utils/format'
import { isReal } from '@/api/client'
import { useAppStore } from '@/stores/app'

/** 강사·직원 (FR-AC-080) */
const router = useRouter()
const message = useMessage()
const dialog = useDialog()
const REAL = isReal('staff')
const app = useAppStore()
const planLabel = computed(() => (REAL ? (app.me?.tenant?.planCode ?? '') : 'Standard'))
/** 실제 연결: 등록 직후 한 번만 보여주는 임시 비밀번호 */
const issued = ref<{ name: string; loginId: string; temporaryPassword: string } | null>(null)
type Row = Awaited<ReturnType<typeof listMembers>>[number]
const rows = ref<Row[]>([])
async function load() {
  rows.value = await listMembers()
}
onMounted(load)

const GRADIENT: Record<RoleCode, string> = {
  OWNER: 'linear-gradient(135deg,#f59e0b,#ef4444)',
  MANAGER: 'linear-gradient(135deg,#8b7cff,#ec4899)',
  STAFF: 'linear-gradient(135deg,#22d3ee,#3b82f6)',
  TEACHER: 'linear-gradient(135deg,#8b7cff,#22d3ee)',
}

const roleOptions = (['MANAGER', 'STAFF', 'TEACHER'] as const).map((r) => ({ label: ROLE_LABEL[r], value: r }))
const modal = ref(false)
/** 과목: 공통코드(TEACHER_SUBJECT) 목록에서 고르거나 직접 입력. 강사가 아닌 직원도 입력할 수 있다 */
const subjectOptions = TEACHER_SUBJECTS
const form = ref({ name: '', roleCode: 'TEACHER' as RoleCode, loginId: '', phone: '', email: '', subject: '수학' as string | null, address: '', memo: '' })
async function invite() {
  if (REAL ? !form.value.name || !form.value.loginId : !form.value.name || !form.value.phone) return message.warning(REAL ? '이름과 로그인 아이디를 입력하세요.' : '이름과 연락처를 입력하세요.')
  try {
    const result = await inviteMember({ ...form.value, subject: form.value.subject || null, address: form.value.address.trim(), memo: form.value.memo.trim() })
    modal.value = false
    if (result) issued.value = { name: form.value.name, ...result }
    else message.success(`${form.value.name}님에게 초대 링크를 보냈습니다. (72시간 유효)`)
    form.value = { ...form.value, name: '', loginId: '', phone: '', email: '', address: '', memo: '' }
    load()
  } catch (e) {
    message.error((e as Error).message)
  }
}
/** 카드 더보기 메뉴. 원장 카드는 원장 본인만 정보 수정할 수 있고 삭제·비활성화는 없다 */
function menuOptions(m: Row): DropdownOption[] {
  if (m.roleCode === 'OWNER') return isMe(m) ? [{ label: '정보 수정', key: 'edit' }] : []
  const status: DropdownOption[] =
    m.status === 'INVITED' ? [{ label: '초대 다시 보내기', key: 'resend' }] : m.status === 'ACTIVE' ? [{ label: '비활성화', key: 'disable' }] : [{ label: '다시 활성화', key: 'enable' }]
  return [{ label: '정보 수정', key: 'edit' }, ...status, { type: 'divider', key: 'd' }, { label: '삭제', key: 'delete', props: { style: 'color: var(--critical-text)' } }]
}
const isMe = (m: Row) => (REAL ? app.me?.member?.id === m.id : m.roleCode === 'OWNER')
/** 주소·비고는 원장·실장과 본인만 보고 고친다 (서버도 같은 기준으로 내려준다) */
const canSeeExtra = (m: Row) => !REAL || ['OWNER', 'MANAGER'].includes(app.me?.member?.roleCode ?? '') || isMe(m)

// ---------------------------------------------------------------- 정보 수정
const editing = ref<Row | null>(null)
const editForm = ref({ name: '', roleCode: 'TEACHER' as RoleCode, phone: '', email: '', subject: null as string | null, address: '', memo: '' })
const editSaving = ref(false)
function openEdit(m: Row) {
  editing.value = m
  // 연락처는 가려진 값만 받으므로 비워 두고, 입력했을 때만 바꾼다
  editForm.value = { name: m.name, roleCode: m.roleCode, phone: REAL ? '' : m.phone, email: m.email ?? '', subject: m.subject ?? null, address: m.address ?? '', memo: m.memo ?? '' }
}
async function saveEdit() {
  const m = editing.value
  if (!m) return
  if (!editForm.value.name.trim()) return message.warning('이름을 입력하세요.')
  editSaving.value = true
  try {
    await updateMember(m.id, {
      name: editForm.value.name.trim(),
      // 원장·본인 역할은 바꿀 수 없다 → 보내지 않으면 서버가 기존 역할을 유지한다
      roleCode: m.roleCode === 'OWNER' || isMe(m) ? null : editForm.value.roleCode,
      phone: REAL && !editForm.value.phone.trim() ? null : editForm.value.phone.trim(),
      email: editForm.value.email.trim(),
      subject: editForm.value.subject || null,
      // 볼 수 없는 사람이 저장하면 주소·비고는 그대로 둔다
      address: canSeeExtra(m) ? editForm.value.address.trim() : null,
      memo: canSeeExtra(m) ? editForm.value.memo.trim() : null,
    })
    message.success(`${editForm.value.name.trim()}님 정보를 수정했습니다.`)
    editing.value = null
    load()
  } catch (e) {
    message.error((e as Error).message)
  } finally {
    editSaving.value = false
  }
}

function confirmDelete(m: Row) {
  dialog.warning({
    title: '직원 삭제',
    content: `${m.name}님을 삭제할까요? 되돌릴 수 없습니다. 수업·출결·상담 등 기록이 있는 직원은 삭제되지 않으니 비활성화하세요. 다른 학원에서 쓰지 않는 계정이면 로그인도 막힙니다.`,
    positiveText: '삭제',
    negativeText: '취소',
    onPositiveClick: async () => {
      try {
        await deleteMember(m.id)
        message.success(`${m.name}님을 삭제했습니다.`)
        load()
      } catch (e) {
        message.error((e as Error).message)
      }
    },
  })
}

async function onAction(r: Row, key: string) {
  if (key === 'edit') return openEdit(r)
  if (key === 'delete') return confirmDelete(r)
  if (key === 'disable') {
    await setMemberStatus(r.id, 'DISABLED')
    message.success(`${r.name}님 계정을 비활성화했습니다.`)
  }
  if (key === 'enable') await setMemberStatus(r.id, 'ACTIVE')
  if (key === 'resend') message.success('초대 링크를 다시 보냈습니다.')
  load()
}
</script>

<template>
  <div class="page">
    <PageHeader title="강사·직원" :description="REAL ? `사용 중인 직원 계정 ${rows.filter((r) => r.status !== 'DISABLED').length}명 · ${planLabel} 요금제` : `직원 계정 ${rows.filter((r) => r.status !== 'DISABLED').length}/${STAFF_LIMIT} (Standard)`">
      <NButton secondary @click="router.push('/staff/roles')"><template #icon><ShieldCheck :size="16" /></template>권한 설정</NButton>
      <NButton type="primary" @click="modal = true"><template #icon><UserPlus :size="16" /></template>{{ REAL ? '직원 등록' : '직원 초대' }}</NButton>
    </PageHeader>
    <div class="grid grid-4">
      <article v-for="(m, i) in rows" :key="m.id" class="card rise member" :class="{ off: m.status === 'DISABLED' }" :style="{ animationDelay: `${i * 0.03}s` }">
        <div class="top">
          <div class="av" :style="{ background: GRADIENT[m.roleCode] }">{{ m.name.slice(0, 1) }}</div>
          <NDropdown
            trigger="click"
            :options="menuOptions(m)"
            @select="(k: string) => onAction(m, k)"
          >
            <NButton quaternary circle size="small" :disabled="!menuOptions(m).length" aria-label="더보기"><Ellipsis :size="16" /></NButton>
          </NDropdown>
        </div>
        <h3>{{ m.name }}</h3>
        <div class="row">
          <span class="role">{{ ROLE_LABEL[m.roleCode] }}{{ m.subject ? ` · ${m.subject}` : '' }}</span>
          <StatusBadge v-if="m.status === 'INVITED'" tone="info" label="초대 중" />
          <StatusBadge v-else-if="m.status === 'DISABLED'" tone="neutral" label="비활성" />
        </div>
        <div class="contact muted">
          <span><Phone :size="12" /> {{ REAL ? (m.phone ?? '-') : maskPhone(m.phone) }}</span>
          <span><Mail :size="12" /> {{ m.email ?? '-' }}</span>
          <span v-if="m.address" class="ellipsis" :title="m.address"><MapPin :size="12" /> {{ m.address }}</span>
          <span v-if="REAL && m.loginId">아이디 {{ m.loginId }}</span>
        </div>
        <p v-if="m.memo" class="memo muted small" :title="m.memo"><StickyNote :size="12" /> {{ m.memo }}</p>
        <div v-if="m.roleCode === 'TEACHER'" class="stats">
          <div><Users :size="13" /><b>{{ m.studentCount }}</b><span>학생</span></div>
          <div><b>{{ m.classCount }}</b><span>반</span></div>
          <div><Clock :size="13" /><b>{{ m.weeklyHours.toFixed(1) }}</b><span>주 시수</span></div>
        </div>
        <div v-else class="muted small since">입사 {{ date(m.joinedOn) }}</div>
      </article>
    </div>

    <NModal v-model:show="modal" preset="card" :title="REAL ? '직원 등록' : '직원 초대'" style="max-width: 460px">
      <NForm class="form" label-placement="left" label-width="64" :show-feedback="false">
        <NFormItem label="이름" required><NInput v-model:value="form.name" placeholder="이름" /></NFormItem>
        <NFormItem label="역할" required><NSelect v-model:value="form.roleCode" :options="roleOptions" /></NFormItem>
        <NFormItem label="과목"><NSelect v-model:value="form.subject" :options="subjectOptions" clearable filterable tag placeholder="담당 과목 (선택 · 직접 입력 가능)" /></NFormItem>
        <NFormItem v-if="REAL" label="아이디" required><NInput v-model:value="form.loginId" placeholder="로그인 아이디 (영문·숫자 4~30자)" :input-props="{ autocapitalize: 'off', spellcheck: false }" /></NFormItem>
        <NFormItem label="휴대폰"><NInput v-model:value="form.phone" :placeholder="REAL ? '휴대폰 (선택)' : '휴대폰 (초대 링크 발송)'" /></NFormItem>
        <NFormItem label="이메일"><NInput v-model:value="form.email" placeholder="이메일 (선택)" /></NFormItem>
        <NFormItem label="주소"><NInput v-model:value="form.address" placeholder="주소 (선택)" :maxlength="200" /></NFormItem>
        <NFormItem label="비고"><NInput v-model:value="form.memo" type="textarea" placeholder="비고 (선택 · 원장·실장과 본인만 볼 수 있습니다)" :autosize="{ minRows: 2, maxRows: 5 }" :maxlength="1000" show-count /></NFormItem>
        <p v-if="REAL" class="muted small">등록하면 임시 비밀번호가 한 번만 표시됩니다. 직원에게 전달하세요.</p>
        <p v-else class="muted small">초대 링크는 72시간 동안 유효합니다. 수락하면 기존 계정과 연결하거나 새로 가입합니다.</p>
      </NForm>
      <template #footer>
        <div class="row" style="justify-content: flex-end">
          <NButton @click="modal = false">취소</NButton>
          <NButton type="primary" @click="invite">{{ REAL ? '등록' : '초대 보내기' }}</NButton>
        </div>
      </template>
    </NModal>

    <NModal :show="!!editing" preset="card" title="직원 정보 수정" style="max-width: 460px" @update:show="(v: boolean) => !v && (editing = null)">
      <NForm v-if="editing" class="form" label-placement="left" label-width="64" :show-feedback="false">
        <NFormItem label="이름" required><NInput v-model:value="editForm.name" placeholder="이름" /></NFormItem>
        <NFormItem label="역할">
          <NSelect v-if="editing.roleCode !== 'OWNER'" v-model:value="editForm.roleCode" :options="roleOptions" :disabled="isMe(editing)" />
          <NInput v-else :value="ROLE_LABEL.OWNER" disabled />
        </NFormItem>
        <p v-if="editing.roleCode === 'OWNER' || isMe(editing)" class="muted small">{{ editing.roleCode === 'OWNER' ? '원장' : '본인' }} 역할은 바꿀 수 없습니다.</p>
        <NFormItem label="과목"><NSelect v-model:value="editForm.subject" :options="subjectOptions" clearable filterable tag placeholder="담당 과목 (선택 · 직접 입력 가능)" /></NFormItem>
        <NFormItem label="휴대폰"><NInput v-model:value="editForm.phone" :placeholder="REAL ? `지금 ${editing.phone ?? '없음'} · 바꿀 때만 입력` : '휴대폰'" /></NFormItem>
        <NFormItem label="이메일"><NInput v-model:value="editForm.email" placeholder="이메일 (선택)" /></NFormItem>
        <template v-if="canSeeExtra(editing)">
          <NFormItem label="주소"><NInput v-model:value="editForm.address" placeholder="주소 (선택)" :maxlength="200" /></NFormItem>
          <NFormItem label="비고"><NInput v-model:value="editForm.memo" type="textarea" placeholder="비고 (선택)" :autosize="{ minRows: 2, maxRows: 5 }" :maxlength="1000" show-count /></NFormItem>
        </template>
        <p v-if="REAL && editing.loginId" class="muted small">로그인 아이디 {{ editing.loginId }} 는 바꿀 수 없습니다.</p>
      </NForm>
      <template #footer>
        <div class="row" style="justify-content: flex-end">
          <NButton :disabled="editSaving" @click="editing = null">취소</NButton>
          <NButton type="primary" :loading="editSaving" @click="saveEdit">저장</NButton>
        </div>
      </template>
    </NModal>

    <NModal :show="!!issued" preset="card" title="직원 계정을 만들었습니다" style="max-width: 440px" :mask-closable="false" @update:show="(v: boolean) => !v && (issued = null)">
      <div v-if="issued" class="issued">
        <p>{{ issued.name }}님 계정입니다. 아래 정보를 직원에게 전달하세요. <b>임시 비밀번호는 다시 볼 수 없습니다.</b></p>
        <dl>
          <dt>로그인 아이디</dt>
          <dd>{{ issued.loginId }}</dd>
          <dt>임시 비밀번호</dt>
          <dd class="pw">{{ issued.temporaryPassword }}</dd>
        </dl>
      </div>
      <template #footer>
        <div class="row" style="justify-content: flex-end"><NButton type="primary" @click="issued = null">확인했습니다</NButton></div>
      </template>
    </NModal>
  </div>
</template>

<style scoped>
.issued dl {
  display: grid;
  grid-template-columns: auto 1fr;
  gap: 8px 16px;
  padding: 14px;
  border-radius: 12px;
  background: var(--surface-2);
}
.issued dt {
  color: var(--text-3);
}
.issued dd {
  margin: 0;
  font-weight: 700;
}
.issued .pw {
  font-family: ui-monospace, monospace;
  font-size: 18px;
  letter-spacing: 0.06em;
}
.member {
  transition:
    transform 0.2s,
    box-shadow 0.2s;
}
.member:hover {
  transform: translateY(-2px);
  box-shadow: var(--glow);
}
.member.off {
  opacity: 0.55;
}
.top {
  display: flex;
  justify-content: space-between;
}
.av {
  width: 52px;
  height: 52px;
  border-radius: 16px;
  display: grid;
  place-items: center;
  color: #fff;
  font-size: 20px;
  font-weight: 800;
}
h3 {
  margin: 12px 0 4px;
  font-size: 17px;
}
.role {
  font-size: 13px;
  color: var(--text-2);
  font-weight: 600;
}
.contact {
  display: grid;
  gap: 2px;
  font-size: 12px;
  margin-top: 8px;
}
.contact span {
  display: inline-flex;
  gap: 5px;
  align-items: center;
}
.contact .ellipsis {
  display: block;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.memo {
  margin: 6px 0 0;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  white-space: pre-line;
}
.stats {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 6px;
  margin-top: 14px;
}
.stats div {
  padding: 8px;
  border-radius: 10px;
  background: var(--surface-2);
  display: flex;
  flex-direction: column;
  align-items: center;
  font-size: 11px;
  color: var(--text-3);
}
.stats b {
  font-size: 16px;
  color: var(--text-1);
}
.small {
  font-size: 12px;
}
.since {
  margin-top: 14px;
}
.form {
  display: grid;
  gap: 10px;
}
</style>

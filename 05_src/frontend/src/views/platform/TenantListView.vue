<script setup lang="ts">
import { computed, h, onMounted, ref } from 'vue'
import { NDataTable, NDropdown, NButton, NInput, NModal, NSelect, useDialog, useMessage, type DataTableColumns } from 'naive-ui'
import { Ellipsis, Plus, Search } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { listTenants, setTenantStatus } from '@/api/platform'
import { isReal } from '@/api/client'
import { createAcademy } from '@/api/progress'
import type { Tenant, TenantStatus } from '@/api/types'
import { TENANT_STATUS } from '@/utils/labels'
import { date, fromNow, num, won } from '@/utils/format'

/** 학원(테넌트) 관리 (FR-PA-002~005) */
const message = useMessage()
const dialog = useDialog()
const rows = ref<Tenant[]>([])
const q = ref('')
const plan = ref<string | null>(null)
const status = ref<TenantStatus | null>(null)
const statusOptions = (Object.keys(TENANT_STATUS) as TenantStatus[]).map((s) => ({ label: TENANT_STATUS[s].label, value: s }))
async function load() {
  rows.value = await listTenants()
}
onMounted(load)
const shown = computed(() => rows.value.filter((t) => (!q.value || t.name.includes(q.value) || t.owner.includes(q.value)) && (!plan.value || t.planCode === plan.value) && (!status.value || t.status === status.value)))

function change(t: Tenant, to: TenantStatus) {
  dialog.warning({
    title: '학원 상태 변경',
    content: `${t.name}을(를) '${TENANT_STATUS[to].label}' 상태로 바꿉니다. 사유와 함께 감사 로그에 기록됩니다.`,
    positiveText: '변경',
    negativeText: '취소',
    onPositiveClick: async () => {
      await setTenantStatus(t.id, to)
      message.success('상태를 변경했습니다.')
      load()
    },
  })
}

// 학원 직접 개설 (본인 인증 없이 원장 계정 + 학원 생성 — 오프라인 계약·이전 고객용)
const CAN_CREATE = isReal('platform')
const createOpen = ref(false)
const creating = ref(false)
const emptyForm = () => ({ academyName: '', address: '', businessNo: '', ownerName: '', loginId: '', password: '', email: '', phone: '' })
const form = ref(emptyForm())
async function create() {
  const f = form.value
  if (!f.academyName.trim() || !f.ownerName.trim() || !f.loginId.trim() || !f.password) return message.warning('학원 이름, 원장 이름, 아이디, 비밀번호를 입력하세요.')
  creating.value = true
  try {
    await createAcademy({
      loginId: f.loginId.trim(),
      password: f.password,
      ownerName: f.ownerName.trim(),
      email: f.email.trim() || null,
      phone: f.phone.trim() || null,
      academy: { name: f.academyName.trim(), address: f.address.trim() || null, businessNo: f.businessNo.trim() || null },
    })
    message.success(`'${f.academyName}' 학원을 만들었습니다. 원장 아이디: ${f.loginId}`)
    createOpen.value = false
    form.value = emptyForm()
    load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '학원을 만들지 못했습니다.')
  } finally {
    creating.value = false
  }
}

const columns: DataTableColumns<Tenant> = [
  { title: '학원', key: 'name', render: (t) => h('div', null, [h('div', { style: 'font-weight:600' }, t.name), h('div', { class: 'muted small' }, `${t.owner} · ${t.region}`)]) },
  { title: '요금제', key: 'planCode', width: 100 },
  { title: '학생', key: 'students', width: 80, align: 'right', sorter: (a, b) => a.students - b.students, render: (t) => num(t.students) },
  { title: 'MRR', key: 'mrr', width: 110, align: 'right', sorter: (a, b) => a.mrr - b.mrr, render: (t) => won(t.mrr) },
  { title: '가입일', key: 'joinedOn', width: 110, render: (t) => date(t.joinedOn) },
  { title: '최근 접속', key: 'lastActiveAt', width: 110, render: (t) => h('span', { class: 'muted small' }, t.lastActiveAt ? fromNow(t.lastActiveAt) : '-') },
  { title: '상태', key: 'status', width: 110, render: (t) => h(StatusBadge, { tone: TENANT_STATUS[t.status].tone, label: TENANT_STATUS[t.status].label }) },
  {
    title: '',
    key: 'a',
    width: 56,
    render: (t) =>
      h(
        NDropdown,
        {
          trigger: 'click',
          options: (['ACTIVE', 'SUSPENDED', 'CANCELED'] as TenantStatus[]).filter((s) => s !== t.status).map((s) => ({ label: `${TENANT_STATUS[s].label}(으)로 변경`, key: s })),
          onSelect: (k: TenantStatus) => change(t, k),
        },
        () => h(NButton, { quaternary: true, circle: true, size: 'small' }, () => h(Ellipsis, { size: 16 })),
      ),
  },
]
</script>

<template>
  <div class="page">
    <PageHeader title="학원(테넌트)" :description="`전체 ${rows.length}개 학원`">
      <NButton v-if="CAN_CREATE" type="primary" @click="createOpen = true"><template #icon><Plus :size="15" /></template>학원 개설</NButton>
    </PageHeader>
    <section class="card rise">
      <div class="filters">
        <NInput v-model:value="q" placeholder="학원명·원장" clearable style="max-width: 240px"><template #prefix><Search :size="16" /></template></NInput>
        <NSelect v-model:value="plan" :options="['BASIC', 'STANDARD', 'PREMIUM'].map((p) => ({ label: p, value: p }))" placeholder="요금제" clearable style="width: 140px" />
        <NSelect v-model:value="status" :options="statusOptions" placeholder="상태" clearable style="width: 130px" />
        <span class="muted count">{{ shown.length }}개</span>
      </div>
      <NDataTable :columns="columns" :data="shown" :pagination="{ pageSize: 12 }" :scroll-x="900" />
    </section>

    <NModal :show="createOpen" preset="card" title="학원 개설" style="max-width: 480px" @update:show="(v: boolean) => !creating && (createOpen = v)">
      <p class="muted small">본인 인증 없이 원장 계정과 학원을 만듭니다. 기본 지점·역할·공통코드와 14일 체험 구독이 함께 생깁니다.</p>
      <div class="form">
        <NInput v-model:value="form.academyName" placeholder="학원 이름 *" maxlength="100" />
        <NInput v-model:value="form.address" placeholder="주소" maxlength="200" />
        <NInput v-model:value="form.businessNo" placeholder="사업자등록번호 (000-00-00000)" maxlength="12" />
        <NInput v-model:value="form.ownerName" placeholder="원장 이름 *" maxlength="50" />
        <div class="pair">
          <NInput v-model:value="form.loginId" placeholder="원장 아이디 * (영문·숫자 4~30자)" maxlength="30" />
          <NInput v-model:value="form.password" type="password" show-password-on="click" placeholder="비밀번호 * (영문+숫자 8자 이상)" maxlength="64" />
        </div>
        <div class="pair">
          <NInput v-model:value="form.email" placeholder="이메일" maxlength="120" />
          <NInput v-model:value="form.phone" placeholder="휴대폰 (010-0000-0000)" maxlength="13" />
        </div>
      </div>
      <template #footer>
        <div class="row" style="justify-content: flex-end">
          <NButton :disabled="creating" @click="createOpen = false">취소</NButton>
          <NButton type="primary" :loading="creating" @click="create">개설</NButton>
        </div>
      </template>
    </NModal>
  </div>
</template>

<style scoped>
.filters {
  display: flex;
  gap: 10px;
  margin-bottom: 14px;
  flex-wrap: wrap;
  align-items: center;
}
.count {
  margin-left: auto;
  font-size: 13px;
}
:deep(.small),
.small {
  font-size: 12px;
}
.form {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.pair {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
}
</style>

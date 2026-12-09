<script setup lang="ts">
import { computed, h, onMounted, ref } from 'vue'
import { NButton, NDataTable, NEmpty, NForm, NFormItem, NInput, NInputNumber, NModal, NSelect, NSpin, NSwitch, NTag, useDialog, useMessage, type DataTableColumns } from 'naive-ui'
import { Lock, Plus, RotateCcw, Save, Search, Trash2 } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { createCodeGroup, deleteCodeGroup, listCodeGroups, listCodes, loadCodes, saveCodes, updateCodeGroup, type CodeGroup, type CommonCode } from '@/api/codes'

/**
 * 학원 설정 > 공통코드 (header: 코드 그룹, detail: 코드).
 * 시스템 그룹은 코드 추가·삭제·사용 중지가 막혀 있고 이름·순서·속성만 고칠 수 있다.
 */
type Tone = 'good' | 'warning' | 'serious' | 'critical' | 'neutral' | 'info'
const TONES: { value: Tone; label: string }[] = [
  { value: 'good', label: '정상' },
  { value: 'warning', label: '주의' },
  { value: 'serious', label: '경고' },
  { value: 'critical', label: '위험' },
  { value: 'info', label: '안내' },
  { value: 'neutral', label: '보통' },
]
type Row = CommonCode & { key: number; isNew: boolean }

const message = useMessage()
const dialog = useDialog()

// ---------------------------------------------------------------- header
const groups = ref<CodeGroup[]>([])
const loadingGroups = ref(true)
const groupQuery = ref('')
const selectedCode = ref<string | null>(null)
const selected = computed(() => groups.value.find((g) => g.groupCode === selectedCode.value) ?? null)
const groupForm = ref({ name: '', description: '', sortOrder: 0, enabled: true })

const filteredGroups = computed(() => {
  const q = groupQuery.value.replace(/\s+/g, '').toLowerCase()
  if (!q) return groups.value
  return groups.value.filter((g) => `${g.groupCode}${g.name}${g.description ?? ''}`.replace(/\s+/g, '').toLowerCase().includes(q))
})

async function reloadGroups() {
  loadingGroups.value = true
  try {
    groups.value = await listCodeGroups()
  } finally {
    loadingGroups.value = false
  }
}

onMounted(async () => {
  await reloadGroups()
  if (groups.value[0]) await select(groups.value[0].groupCode)
})

const groupDirty = computed(() => {
  const g = selected.value
  if (!g) return false
  const f = groupForm.value
  return f.name !== g.name || f.description !== (g.description ?? '') || f.sortOrder !== g.sortOrder || f.enabled !== g.enabled
})

/** 저장하지 않은 변경이 있으면 확인 후 그룹을 바꾼다 */
function requestSelect(groupCode: string) {
  if (groupCode === selectedCode.value) return
  if (!dirty.value && !groupDirty.value) return void select(groupCode)
  dialog.warning({
    title: '저장하지 않은 변경',
    content: '저장하지 않은 변경 내용이 있습니다. 버리고 다른 그룹으로 이동할까요?',
    positiveText: '버리고 이동',
    negativeText: '취소',
    onPositiveClick: () => void select(groupCode),
  })
}

async function select(groupCode: string) {
  selectedCode.value = groupCode
  const g = selected.value!
  groupForm.value = { name: g.name, description: g.description ?? '', sortOrder: g.sortOrder, enabled: g.enabled }
  await reloadCodes()
}

async function saveGroup() {
  const g = selected.value
  if (!g) return
  if (!groupForm.value.name.trim()) return message.warning('그룹 이름을 입력하세요.')
  try {
    const saved = await updateCodeGroup(g.groupCode, { ...groupForm.value, description: groupForm.value.description || null })
    groups.value = groups.value.map((x) => (x.groupCode === saved.groupCode ? saved : x)).sort((a, b) => a.sortOrder - b.sortOrder || a.groupCode.localeCompare(b.groupCode))
    groupForm.value = { name: saved.name, description: saved.description ?? '', sortOrder: saved.sortOrder, enabled: saved.enabled }
    message.success('그룹 정보를 저장했습니다.')
    void loadCodes()
  } catch (e) {
    message.error((e as Error).message)
  }
}

function removeGroup() {
  const g = selected.value
  if (!g || g.system) return
  dialog.error({
    title: '그룹 삭제',
    content: `'${g.name}' 그룹과 코드 ${g.codeCount}개를 삭제합니다. 이미 이 코드를 쓰는 데이터의 값은 그대로 남습니다.`,
    positiveText: '삭제',
    negativeText: '취소',
    onPositiveClick: async () => {
      try {
        await deleteCodeGroup(g.groupCode)
        message.success('그룹을 삭제했습니다.')
        await reloadGroups()
        selectedCode.value = null
        rows.value = []
        if (groups.value[0]) await select(groups.value[0].groupCode)
        void loadCodes()
      } catch (e) {
        message.error((e as Error).message)
      }
    },
  })
}

// 그룹 추가
const createOpen = ref(false)
const createForm = ref({ groupCode: '', name: '', description: '' })
function openCreate() {
  createForm.value = { groupCode: '', name: '', description: '' }
  createOpen.value = true
}
async function submitCreate() {
  const f = createForm.value
  if (!/^[A-Z][A-Z0-9_]{1,39}$/.test(f.groupCode)) return message.warning('그룹 코드는 영문 대문자로 시작하고 영문 대문자·숫자·밑줄(_)로 2~40자입니다.')
  if (!f.name.trim()) return message.warning('그룹 이름을 입력하세요.')
  try {
    const created = await createCodeGroup({ groupCode: f.groupCode, name: f.name, description: f.description || null })
    createOpen.value = false
    message.success('그룹을 추가했습니다. 코드를 등록하세요.')
    await reloadGroups()
    await select(created.groupCode)
  } catch (e) {
    message.error((e as Error).message)
  }
}

// ---------------------------------------------------------------- detail
const rows = ref<Row[]>([])
const original = ref('')
const loadingCodes = ref(false)
const saving = ref(false)
let seq = 0

const snapshot = (list: Row[]) => JSON.stringify(list.map(({ key: _k, isNew: _n, ...c }) => c))
const dirty = computed(() => snapshot(rows.value) !== original.value)
const system = computed(() => selected.value?.system ?? false)
/** 속성1이 상태 색상인 그룹 (색상 선택 상자로 보여 준다) */
const toneGroup = computed(() => rows.value.some((r) => TONES.some((t) => t.value === r.attr1)))

async function reloadCodes() {
  if (!selectedCode.value) return
  loadingCodes.value = true
  try {
    const codes = await listCodes(selectedCode.value)
    rows.value = codes.map((c) => ({ ...c, key: ++seq, isNew: false }))
    original.value = snapshot(rows.value)
  } finally {
    loadingCodes.value = false
  }
}

function addRow() {
  const next = Math.max(0, ...rows.value.map((r) => r.sortOrder)) + 1
  rows.value = [...rows.value, { code: '', name: '', sortOrder: next, enabled: true, attr1: null, attr2: null, description: null, key: ++seq, isNew: true }]
}

function removeRow(key: number) {
  rows.value = rows.value.filter((r) => r.key !== key)
}

async function saveRows() {
  if (!selectedCode.value) return
  const blank = rows.value.find((r) => !r.code.trim() || !r.name.trim())
  if (blank) return message.warning('코드와 코드 이름을 모두 입력하세요.')
  const keys = rows.value.map((r) => r.code.trim())
  const dup = keys.find((k, i) => keys.indexOf(k) !== i)
  if (dup) return message.warning(`코드가 중복됩니다: ${dup}`)
  saving.value = true
  try {
    const saved = await saveCodes(
      selectedCode.value,
      rows.value.map(({ key: _k, isNew: _n, ...c }) => c),
    )
    rows.value = saved.map((c) => ({ ...c, key: ++seq, isNew: false }))
    original.value = snapshot(rows.value)
    groups.value = groups.value.map((g) => (g.groupCode === selectedCode.value ? { ...g, codeCount: saved.length } : g))
    message.success('코드를 저장했습니다.')
    void loadCodes()
  } catch (e) {
    message.error((e as Error).message)
  } finally {
    saving.value = false
  }
}

const columns = computed<DataTableColumns<Row>>(() => [
  {
    title: '순서',
    key: 'sortOrder',
    width: 92,
    render: (r) => h(NInputNumber, { value: r.sortOrder, size: 'small', min: 0, max: 9999, showButton: false, 'onUpdate:value': (v: number | null) => (r.sortOrder = v ?? 0) }),
  },
  {
    title: '코드',
    key: 'code',
    width: 170,
    render: (r) =>
      r.isNew
        ? h(NInput, { value: r.code, size: 'small', maxlength: 30, placeholder: '코드', 'onUpdate:value': (v: string) => (r.code = v) })
        : h('code', { class: 'code' }, r.code),
  },
  {
    title: '코드 이름',
    key: 'name',
    minWidth: 150,
    render: (r) => h(NInput, { value: r.name, size: 'small', maxlength: 50, 'onUpdate:value': (v: string) => (r.name = v) }),
  },
  {
    title: toneGroup.value ? '속성1 (색상)' : '속성1',
    key: 'attr1',
    width: toneGroup.value ? 200 : 130,
    render: (r) =>
      toneGroup.value
        ? h('div', { class: 'tone' }, [
            h(NSelect, { value: r.attr1, size: 'small', options: TONES, clearable: true, style: 'width: 92px', 'onUpdate:value': (v: string | null) => (r.attr1 = v) }),
            r.attr1 && TONES.some((t) => t.value === r.attr1) ? h(StatusBadge, { tone: r.attr1 as Tone, label: r.name || '미리보기' }) : null,
          ])
        : h(NInput, { value: r.attr1 ?? '', size: 'small', maxlength: 50, placeholder: '', 'onUpdate:value': (v: string) => (r.attr1 = v || null) }),
  },
  {
    title: '속성2',
    key: 'attr2',
    width: 110,
    render: (r) => h(NInput, { value: r.attr2 ?? '', size: 'small', maxlength: 50, placeholder: '', 'onUpdate:value': (v: string) => (r.attr2 = v || null) }),
  },
  {
    title: '설명',
    key: 'description',
    minWidth: 160,
    render: (r) => h(NInput, { value: r.description ?? '', size: 'small', maxlength: 200, placeholder: '', 'onUpdate:value': (v: string) => (r.description = v || null) }),
  },
  {
    title: '사용',
    key: 'enabled',
    width: 70,
    align: 'center',
    render: (r) => h(NSwitch, { value: r.enabled, size: 'small', disabled: system.value, 'onUpdate:value': (v: boolean) => (r.enabled = v) }),
  },
  {
    title: '',
    key: 'actions',
    width: 52,
    render: (r) =>
      system.value
        ? null
        : h(NButton, { quaternary: true, circle: true, size: 'small', 'aria-label': '코드 삭제', onClick: () => removeRow(r.key) }, { icon: () => h(Trash2, { size: 15 }) }),
  },
])
</script>

<template>
  <div class="page">
    <PageHeader title="공통코드" description="학년·상태·유입 경로처럼 화면 선택 상자와 표시에 쓰는 코드를 관리합니다." />

    <div class="layout">
      <!-- header: 코드 그룹 -->
      <section class="card rise groups">
        <div class="card-head">
          <div>
            <h2 class="card-title">코드 그룹</h2>
            <div class="card-sub">{{ groups.length }}개 그룹</div>
          </div>
          <NButton size="small" type="primary" secondary @click="openCreate"><template #icon><Plus :size="15" /></template>그룹 추가</NButton>
        </div>
        <NInput v-model:value="groupQuery" size="small" placeholder="그룹 코드·이름 검색" clearable class="group-search">
          <template #prefix><Search :size="14" /></template>
        </NInput>
        <NSpin :show="loadingGroups">
          <ul class="group-list" role="listbox" aria-label="코드 그룹">
            <li
              v-for="g in filteredGroups"
              :key="g.groupCode"
              role="option"
              tabindex="0"
              :aria-selected="g.groupCode === selectedCode"
              :class="{ active: g.groupCode === selectedCode, off: !g.enabled }"
              @click="requestSelect(g.groupCode)"
              @keydown.enter="requestSelect(g.groupCode)"
            >
              <div class="grow">
                <div class="row">
                  <strong>{{ g.name }}</strong>
                  <Lock v-if="g.system" :size="12" class="muted" aria-label="시스템 그룹" />
                </div>
                <code class="code muted">{{ g.groupCode }}</code>
              </div>
              <span class="count">{{ g.codeCount }}</span>
            </li>
          </ul>
          <NEmpty v-if="!loadingGroups && !filteredGroups.length" description="일치하는 그룹이 없습니다." size="small" class="empty" />
        </NSpin>
      </section>

      <!-- detail: 코드 -->
      <section class="card rise detail">
        <template v-if="selected">
          <div class="card-head">
            <div>
              <h2 class="card-title row">
                {{ selected.name }} <code class="code muted">{{ selected.groupCode }}</code>
                <NTag v-if="selected.system" size="small" round :bordered="false"><template #icon><Lock :size="12" /></template>시스템</NTag>
              </h2>
              <div class="card-sub">
                {{ selected.system ? '시스템 그룹은 코드 추가·삭제·사용 중지를 할 수 없고 이름·순서·속성만 고칠 수 있습니다.' : '코드를 추가·수정·삭제한 뒤 저장하세요. 쓰지 않는 코드는 삭제보다 사용 중지를 권장합니다.' }}
              </div>
            </div>
            <NButton v-if="!selected.system" size="small" quaternary type="error" @click="removeGroup"><template #icon><Trash2 :size="15" /></template>그룹 삭제</NButton>
          </div>

          <NForm label-placement="top" class="group-form" size="small">
            <NFormItem label="그룹 이름"><NInput v-model:value="groupForm.name" maxlength="50" /></NFormItem>
            <NFormItem label="설명" class="wide"><NInput v-model:value="groupForm.description" maxlength="200" /></NFormItem>
            <NFormItem label="정렬 순서"><NInputNumber v-model:value="groupForm.sortOrder" :min="0" :max="9999" :show-button="false" /></NFormItem>
            <NFormItem label="사용"><NSwitch v-model:value="groupForm.enabled" :disabled="selected.system" /></NFormItem>
            <NFormItem label=" "><NButton :disabled="!groupDirty" @click="saveGroup">그룹 저장</NButton></NFormItem>
          </NForm>

          <div class="between toolbar">
            <span class="muted small">코드 {{ rows.length }}개<span v-if="dirty" class="dirty"> · 저장하지 않은 변경</span></span>
            <div class="row">
              <NButton v-if="!selected.system" size="small" @click="addRow"><template #icon><Plus :size="15" /></template>코드 추가</NButton>
              <NButton size="small" :disabled="!dirty" @click="reloadCodes"><template #icon><RotateCcw :size="15" /></template>되돌리기</NButton>
              <NButton size="small" type="primary" :disabled="!dirty" :loading="saving" @click="saveRows"><template #icon><Save :size="15" /></template>저장</NButton>
            </div>
          </div>
          <NDataTable :columns="columns" :data="rows" :row-key="(r: Row) => r.key" :loading="loadingCodes" :bordered="false" size="small" :scroll-x="900" />
        </template>
        <NEmpty v-else-if="!loadingGroups" description="왼쪽에서 코드 그룹을 고르세요." class="empty" />
      </section>
    </div>

    <NModal v-model:show="createOpen" preset="card" title="코드 그룹 추가" style="max-width: 440px">
      <NForm label-placement="top">
        <NFormItem label="그룹 코드" required>
          <NInput v-model:value="createForm.groupCode" placeholder="예: SCHOOL_TYPE" maxlength="40" @update:value="(v: string) => (createForm.groupCode = v.toUpperCase())" />
        </NFormItem>
        <NFormItem label="그룹 이름" required><NInput v-model:value="createForm.name" placeholder="예: 학교 구분" maxlength="50" /></NFormItem>
        <NFormItem label="설명"><NInput v-model:value="createForm.description" maxlength="200" /></NFormItem>
      </NForm>
      <p class="muted small">그룹 코드는 만든 뒤 바꿀 수 없습니다. 영문 대문자로 시작하고 영문 대문자·숫자·밑줄(_)을 씁니다.</p>
      <template #footer>
        <div class="row end">
          <NButton @click="createOpen = false">취소</NButton>
          <NButton type="primary" @click="submitCreate">추가</NButton>
        </div>
      </template>
    </NModal>
  </div>
</template>

<style scoped>
.layout {
  display: grid;
  grid-template-columns: 300px minmax(0, 1fr);
  gap: 18px;
  align-items: start;
}
.groups {
  position: sticky;
  top: 84px;
}
.group-search {
  margin-bottom: 10px;
}
.group-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: grid;
  gap: 4px;
  max-height: calc(100vh - 300px);
  overflow-y: auto;
}
.group-list li {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 9px 12px;
  border-radius: 12px;
  cursor: pointer;
  border: 1px solid transparent;
}
.group-list li:hover {
  background: var(--surface-2);
}
.group-list li.active {
  background: color-mix(in srgb, var(--brand) 14%, transparent);
  border-color: color-mix(in srgb, var(--brand) 35%, transparent);
}
.group-list li.off strong {
  text-decoration: line-through;
  color: var(--text-3);
}
.group-list strong {
  font-size: 13.5px;
}
.grow {
  flex: 1;
  min-width: 0;
}
.count {
  font-size: 12px;
  font-variant-numeric: tabular-nums;
  color: var(--text-3);
  min-width: 22px;
  text-align: right;
}
.code {
  font-family: ui-monospace, SFMono-Regular, Consolas, monospace;
  font-size: 11.5px;
}
.group-form {
  display: grid;
  grid-template-columns: 180px minmax(0, 1fr) 100px 60px auto;
  gap: 0 12px;
  padding-bottom: 4px;
  border-bottom: 1px solid var(--border);
  margin-bottom: 14px;
}
.toolbar {
  margin-bottom: 10px;
}
.small {
  font-size: 12px;
}
.dirty {
  color: var(--warning);
  font-weight: 700;
}
.end {
  justify-content: flex-end;
}
.empty {
  padding: 32px 0;
}
:deep(.tone) {
  display: flex;
  align-items: center;
  gap: 8px;
}
@media (max-width: 1100px) {
  .layout {
    grid-template-columns: minmax(0, 1fr);
  }
  .groups {
    position: static;
  }
  .group-list {
    max-height: 260px;
  }
  .group-form {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .group-form .wide {
    grid-column: 1 / -1;
  }
}
</style>

<script setup lang="ts">
import { computed, h, onMounted, ref, watch } from 'vue'
import {
  NAlert,
  NButton,
  NDataTable,
  NDatePicker,
  NDrawer,
  NDrawerContent,
  NForm,
  NFormItem,
  NInput,
  NInputNumber,
  NPopconfirm,
  NSelect,
  useMessage,
  type DataTableColumns,
} from 'naive-ui'
import { Plus } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { ASSET_CATEGORIES, PROOF_TYPES, QUALIFIED, createFixedAsset, deleteFixedAsset, listFixedAssets, updateFixedAsset, type AssetCategory, type FixedAsset, type FixedAssetSave, type ProofType } from '@/api/accounting'
import { dayjs, won } from '@/utils/format'

/**
 * 회계 관리 > 고정자산·감가상각.
 * 건당 100만 원을 넘는 비품, 인테리어·간판처럼 여러 해 쓰는 것을 등록하면 정액법(취득 월부터 월할)으로 해마다 감가상각비를 계산해
 * 연간 합계표에 넣는다. 임차한 건물 자체는 감가상각하지 않고 월세를 임차료로 넣는다.
 */
const message = useMessage()
const year = ref(dayjs().year())
const rows = ref<FixedAsset[]>([])
const loading = ref(false)

async function load() {
  loading.value = true
  try {
    rows.value = await listFixedAssets(year.value)
  } catch (e) {
    message.error(e instanceof Error ? e.message : '고정자산을 불러오지 못했습니다.')
  } finally {
    loading.value = false
  }
}
onMounted(load)
watch(year, load)

const yearOptions = computed(() => {
  const now = dayjs().year()
  return [now + 1, now, now - 1, now - 2, now - 3, now - 4].map((y) => ({ label: `${y}년`, value: y }))
})
const totals = computed(() => ({
  cost: rows.value.reduce((s, r) => s + r.cost, 0),
  dep: rows.value.reduce((s, r) => s + r.thisYear.depreciation, 0),
  loss: rows.value.reduce((s, r) => s + r.thisYear.disposalLoss, 0),
  book: rows.value.reduce((s, r) => s + r.thisYear.bookValue, 0),
}))

const columns = computed<DataTableColumns<FixedAsset>>(() => [
  { type: 'expand', renderExpand: (r) => schedule(r) },
  { title: '자산', key: 'name', minWidth: 160, render: (r) => h('div', { class: 'cell2' }, [h('a', { class: 'link', onClick: () => openEdit(r) }, r.name), h('span', { class: 'muted small' }, ASSET_CATEGORIES[r.category])]) },
  { title: '취득일', key: 'acquiredOn', width: 100, render: (r) => dayjs(r.acquiredOn).format('YYYY.MM.DD') },
  { title: '취득가액', key: 'cost', width: 120, align: 'right', render: (r) => h('span', { class: 'num' }, won(r.cost)) },
  { title: '내용연수', key: 'usefulYears', width: 80, align: 'center', render: (r) => `${r.usefulYears}년` },
  { title: `${year.value}년 상각비`, key: 'dep', width: 130, align: 'right', render: (r) => h('b', { class: 'num' }, won(r.thisYear.depreciation + r.thisYear.disposalLoss)) },
  { title: '연말 장부가액', key: 'book', width: 130, align: 'right', render: (r) => h('span', { class: 'num' }, won(r.thisYear.bookValue)) },
  {
    title: '상태',
    key: 'status',
    width: 130,
    render: (r) =>
      r.disposedOn
        ? h(StatusBadge, { tone: 'neutral', label: `${dayjs(r.disposedOn).format('YY.MM')} 폐기` })
        : r.thisYear.bookValue === 0 && dayjs(r.acquiredOn).year() <= year.value
          ? h(StatusBadge, { tone: 'good', label: '상각 완료' })
          : QUALIFIED.includes(r.proofType)
            ? h(StatusBadge, { tone: 'info', label: '상각 중' })
            : h(StatusBadge, { tone: 'serious', label: '적격증빙 없음' }),
  },
])

function schedule(r: FixedAsset) {
  return h('table', { class: 'sched' }, [
    h('thead', null, h('tr', null, ['연도', '감가상각비', '처분손실', '누적 상각액', '연말 장부가액'].map((t) => h('th', null, t)))),
    h(
      'tbody',
      null,
      r.schedule.map((y) =>
        h('tr', { class: y.year === year.value ? 'cur' : '' }, [h('td', null, `${y.year}년`), h('td', null, won(y.depreciation)), h('td', null, y.disposalLoss ? won(y.disposalLoss) : '-'), h('td', null, won(y.accumulated)), h('td', null, won(y.bookValue))]),
      ),
    ),
  ])
}

// ---------------------------------------------------------------------
const drawer = ref(false)
const editing = ref<FixedAsset | null>(null)
const saving = ref(false)
const form = ref({ name: '', category: 'EQUIPMENT' as AssetCategory, acquired: dayjs().valueOf(), cost: 0, usefulYears: 5, proofType: 'TAX_INVOICE' as ProofType, disposed: null as number | null, memo: '' })

const categoryOptions = (Object.keys(ASSET_CATEGORIES) as AssetCategory[]).map((k) => ({ label: ASSET_CATEGORIES[k], value: k }))
const proofOptions = (Object.keys(PROOF_TYPES) as ProofType[]).filter((k) => k !== 'EVENT_NOTICE').map((k) => ({ label: PROOF_TYPES[k], value: k }))

function openNew() {
  editing.value = null
  form.value = { name: '', category: 'EQUIPMENT', acquired: dayjs().valueOf(), cost: 0, usefulYears: 5, proofType: 'TAX_INVOICE', disposed: null, memo: '' }
  drawer.value = true
}
function openEdit(r: FixedAsset) {
  editing.value = r
  form.value = { name: r.name, category: r.category, acquired: dayjs(r.acquiredOn).valueOf(), cost: r.cost, usefulYears: r.usefulYears, proofType: r.proofType, disposed: r.disposedOn ? dayjs(r.disposedOn).valueOf() : null, memo: r.memo ?? '' }
  drawer.value = true
}

const preview = computed(() => {
  const f = form.value
  if (!f.cost || !f.usefulYears) return null
  const annual = Math.floor(f.cost / f.usefulYears)
  const firstMonths = 12 - dayjs(f.acquired).month()
  return { annual, first: Math.floor((f.cost * firstMonths) / (f.usefulYears * 12)), firstMonths }
})

async function save() {
  const f = form.value
  if (!f.name.trim()) return message.warning('자산 이름을 입력하세요.')
  if (!f.cost) return message.warning('취득가액을 입력하세요.')
  const body: FixedAssetSave = { name: f.name, category: f.category, acquiredOn: dayjs(f.acquired).format('YYYY-MM-DD'), cost: f.cost, usefulYears: f.usefulYears, proofType: f.proofType, disposedOn: f.disposed ? dayjs(f.disposed).format('YYYY-MM-DD') : null, memo: f.memo || null }
  saving.value = true
  try {
    editing.value ? await updateFixedAsset(editing.value.id, body) : await createFixedAsset(body)
    message.success('저장했습니다.')
    drawer.value = false
    await load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    saving.value = false
  }
}
async function remove() {
  if (!editing.value) return
  try {
    await deleteFixedAsset(editing.value.id)
    drawer.value = false
    await load()
  } catch (e) {
    message.error(e instanceof Error ? e.message : '삭제하지 못했습니다.')
  }
}
</script>

<template>
  <div class="page">
    <PageHeader title="고정자산·감가상각" description="100만 원을 넘는 비품과 인테리어·간판은 산 해에 한 번에 경비로 넣지 않고 몇 년에 나눠 감가상각합니다.">
      <NSelect v-model:value="year" :options="yearOptions" style="width: 110px" />
      <NButton type="primary" @click="openNew"><template #icon><Plus :size="16" /></template>자산 등록</NButton>
    </PageHeader>

    <section class="stats">
      <div class="card stat"><span class="muted small">등록 자산</span><b>{{ rows.length }}개</b><span class="muted small">취득가액 {{ won(totals.cost) }}</span></div>
      <div class="card stat"><span class="muted small">{{ year }}년 감가상각비</span><b>{{ won(totals.dep) }}</b><span class="muted small">연간 합계표에 자동 반영</span></div>
      <div class="card stat"><span class="muted small">{{ year }}년 처분손실</span><b>{{ won(totals.loss) }}</b><span class="muted small">폐기·철거한 자산의 남은 금액</span></div>
      <div class="card stat"><span class="muted small">연말 장부가액</span><b>{{ won(totals.book) }}</b><span class="muted small">내년 이후 상각할 금액</span></div>
    </section>

    <section class="card rise">
      <NDataTable :columns="columns" :data="rows" :loading="loading" :row-key="(r: FixedAsset) => r.id" size="small" :scroll-x="980" />
    </section>

    <section class="card rise guide">
      <h3>감가상각 기준</h3>
      <ul>
        <li><b>대상</b>: 내 돈으로 산 비품(건당 100만 원 초과)·인테리어 공사·간판·붙박이 설비·냉난방기. 책상·의자처럼 100만 원 이하는 지출 관리에서 산 해에 전액 경비로 넣습니다.</li>
        <li><b>임차 건물</b>: 건물 자체는 내 자산이 아니라 감가상각하지 않고, 월세·관리비를 임차료로 넣습니다. 임대 보증금은 돌려받는 돈이라 경비도 자산도 아닙니다.</li>
        <li><b>계산</b>: 정액법(취득가액 ÷ 내용연수), 첫해는 산 달부터 12월까지 월할. 비품·인테리어는 보통 5년으로 잡습니다. 한번 정한 방식은 계속 써야 합니다.</li>
        <li><b>폐기·철거</b>: 계약이 끝나 인테리어를 철거하거나 비품을 버리면 폐기일을 입력하세요. 남은 장부가액을 그해 비용(처분손실)으로 넣습니다. 원상복구 비용은 지출 관리에 수선비로 넣습니다.</li>
        <li><b>증빙</b>: 금액이 커서 세금계산서와 공사 계약서를 반드시 받아 두세요. 현금으로 주고 증빙 없이 공사하면 경비 인정이 어렵습니다.</li>
      </ul>
    </section>

    <NDrawer v-model:show="drawer" :width="480">
      <NDrawerContent :title="editing ? '고정자산 수정' : '고정자산 등록'" closable>
        <NForm label-placement="top" :show-feedback="false" class="form">
          <NFormItem label="자산 이름"><NInput v-model:value="form.name" placeholder="예: 천장형 냉난방기, 교실 인테리어" maxlength="100" /></NFormItem>
          <NFormItem label="종류"><NSelect v-model:value="form.category" :options="categoryOptions" /></NFormItem>
          <div class="row2">
            <NFormItem label="취득일"><NDatePicker v-model:value="form.acquired" type="date" format="yyyy.MM.dd" :clearable="false" style="width: 100%" /></NFormItem>
            <NFormItem label="취득가액(원)">
              <NInputNumber v-model:value="form.cost" :min="0" :show-button="false" style="width: 100%" :format="(v: number | null) => (v == null ? '' : v.toLocaleString())" :parse="(s: string) => Number(s.replace(/[^0-9]/g, ''))" />
            </NFormItem>
          </div>
          <div class="row2">
            <NFormItem label="내용연수(년)"><NInputNumber v-model:value="form.usefulYears" :min="1" :max="40" style="width: 100%" /></NFormItem>
            <NFormItem label="증빙"><NSelect v-model:value="form.proofType" :options="proofOptions" /></NFormItem>
          </div>
          <NFormItem label="폐기·철거일 (해당할 때만)"><NDatePicker v-model:value="form.disposed" type="date" format="yyyy.MM.dd" clearable style="width: 100%" /></NFormItem>
          <NFormItem label="메모"><NInput v-model:value="form.memo" type="textarea" :autosize="{ minRows: 2 }" maxlength="500" /></NFormItem>
          <NAlert v-if="preview" type="info" title="계산 예시 (정액법)">
            1년치 {{ won(preview.annual) }} · 첫해({{ preview.firstMonths }}개월분) {{ won(preview.first) }}. 이후 해마다 {{ won(preview.annual) }}씩, 마지막 해에 남은 금액을 넣습니다.
          </NAlert>
          <NAlert v-if="!QUALIFIED.includes(form.proofType)" type="warning">세금계산서·카드 전표 같은 적격증빙이 없으면 경비 인정이 어렵거나 2% 가산세가 붙을 수 있습니다.</NAlert>
        </NForm>
        <template #footer>
          <div class="footer">
            <NPopconfirm v-if="editing" @positive-click="remove"><template #trigger><NButton quaternary type="error">삭제</NButton></template>이 자산을 삭제할까요?</NPopconfirm>
            <div class="grow" />
            <NButton type="primary" :loading="saving" @click="save">저장</NButton>
          </div>
        </template>
      </NDrawerContent>
    </NDrawer>
  </div>
</template>

<style scoped>
.stats {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 12px;
}
.stat {
  padding: 14px 16px;
  display: grid;
  gap: 4px;
}
.stat b {
  font-size: 18px;
}
.guide {
  margin-top: 12px;
  padding: 16px 20px;
  font-size: 13px;
}
.guide h3 {
  margin: 0 0 8px;
  font-size: 15px;
}
.guide ul {
  margin: 0;
  padding-left: 18px;
  display: grid;
  gap: 6px;
}
:deep(.cell2) {
  display: grid;
  gap: 2px;
}
:deep(.sched) {
  border-collapse: collapse;
  font-size: 12.5px;
}
:deep(.sched th),
:deep(.sched td) {
  padding: 4px 14px;
  text-align: right;
  border-bottom: 1px solid var(--border);
}
:deep(.sched th:first-child),
:deep(.sched td:first-child) {
  text-align: left;
}
:deep(.sched tr.cur) {
  font-weight: 700;
}
.form {
  display: grid;
  gap: 14px;
}
.row2 {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
}
.footer {
  display: flex;
  width: 100%;
}
.grow {
  flex: 1;
}
@media (max-width: 900px) {
  .stats {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>

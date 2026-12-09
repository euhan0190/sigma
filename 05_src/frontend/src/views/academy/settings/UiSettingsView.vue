<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { onBeforeRouteLeave } from 'vue-router'
import { NAlert, NButton, NInput, NPopconfirm, NRadioButton, NRadioGroup, NSelect, NSwitch, NTag, useDialog, useMessage } from 'naive-ui'
import { ArrowDown, ArrowUp, Check, Monitor, RotateCcw, Save } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import { academyMenu, type MenuNode } from '@/router/menus'
import { useUiStore } from '@/stores/ui'
import { useAppStore } from '@/stores/app'
import {
  ACCENTS,
  DEFAULT_MODE_LABEL,
  DEFAULT_UI,
  DENSITY_LABEL,
  FONT_SIZE_LABEL,
  LAYOUT_LABEL,
  LOCKED_MENUS,
  RADIUS_LABEL,
  normalize,
  resetUiSettings,
  saveUiSettings,
  type Accent,
  type MenuLayout,
  type UiSettings,
} from '@/api/uiSettings'

/**
 * 학원 설정 > UI 관리. 고치는 동안 바로 미리보기로 적용하고, 저장하면 학원 직원 모두에게 적용한다.
 * 저장하지 않고 나가면 원래대로 돌아간다.
 */
const ui = useUiStore()
const app = useAppStore()
const message = useMessage()
const dialog = useDialog()
const canWrite = computed(() => app.can('SETTINGS_WRITE'))
const draft = ref<UiSettings>(normalize(ui.saved))
const saving = ref(false)

onMounted(async () => {
  await ui.load()
  draft.value = normalize(ui.saved)
  ui.draft = draft.value
})
onUnmounted(() => (ui.draft = null))
const dirty = computed(() => JSON.stringify(normalize(draft.value)) !== JSON.stringify(normalize(ui.saved)))
onBeforeRouteLeave(() => {
  if (!dirty.value) return true
  return new Promise<boolean>((resolve) =>
    dialog.warning({ title: '저장하지 않은 변경', content: 'UI 관리에서 바꾼 내용을 저장하지 않았습니다. 버리고 나갈까요?', positiveText: '버리고 나가기', negativeText: '계속 고치기', onPositiveClick: () => resolve(true), onNegativeClick: () => resolve(false), onClose: () => resolve(false) }),
  )
})

async function save() {
  saving.value = true
  try {
    const savedValue = await saveUiSettings(normalize(draft.value))
    ui.setSaved(savedValue)
    draft.value = normalize(savedValue)
    ui.draft = draft.value
    message.success('UI 설정을 저장했습니다. 학원 직원 모두에게 적용됩니다 (다른 직원은 새로고침하면 바뀝니다).')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '저장하지 못했습니다.')
  } finally {
    saving.value = false
  }
}
function revert() {
  draft.value = normalize(ui.saved)
  ui.draft = draft.value
}
async function resetAll() {
  try {
    await resetUiSettings()
    ui.setSaved(DEFAULT_UI, false)
    draft.value = normalize(DEFAULT_UI)
    ui.draft = draft.value
    message.success('기본 UI로 되돌렸습니다.')
  } catch (e) {
    message.error(e instanceof Error ? e.message : '되돌리지 못했습니다.')
  }
}

// ------------------------------------------------------------ 메뉴 구성
const orderedGroups = computed<MenuNode[]>(() => {
  const order = draft.value.menuOrder
  const rank = (id: string) => {
    const i = order.indexOf(id)
    return i < 0 ? order.length + academyMenu.findIndex((n) => n.id === id) : i
  }
  return [...academyMenu].sort((a, b) => rank(a.id) - rank(b.id))
})
function move(id: string, dir: -1 | 1) {
  const ids = orderedGroups.value.map((n) => n.id)
  const i = ids.indexOf(id)
  const j = i + dir
  if (j < 0 || j >= ids.length) return
  ;[ids[i], ids[j]] = [ids[j]!, ids[i]!]
  draft.value.menuOrder = ids
}
const shown = (id: string) => !draft.value.hiddenMenus.includes(id)
function setShown(id: string, on: boolean) {
  const set = new Set(draft.value.hiddenMenus)
  if (on) set.delete(id)
  else set.add(id)
  draft.value.hiddenMenus = [...set]
}
function setLabel(id: string, v: string) {
  const labels = { ...draft.value.menuLabels }
  if (v.trim()) labels[id] = v.slice(0, 20)
  else delete labels[id]
  draft.value.menuLabels = labels
}
const hiddenCount = computed(() => draft.value.hiddenMenus.length)
const startOptions = computed(() => [
  { label: '대시보드', value: '/dashboard' },
  ...orderedGroups.value
    .filter((n) => shown(n.id))
    .flatMap((n) => (n.to ? [{ label: draft.value.menuLabels[n.id] || n.label, value: n.to }] : (n.children ?? []).filter((c) => shown(c.id)).map((c) => ({ label: `${draft.value.menuLabels[n.id] || n.label} › ${draft.value.menuLabels[c.id] || c.label}`, value: c.to! })))),
])

const LAYOUTS: MenuLayout[] = ['SIDE', 'TOP', 'MIXED']
const ACCENT_KEYS = Object.keys(ACCENTS) as Accent[]
const swatch = (a: Accent) => `linear-gradient(135deg, ${ACCENTS[a].light} 0%, ${ACCENTS[a].dark} 55%, ${ACCENTS[a].dark2} 100%)`
</script>

<template>
  <div class="page">
    <PageHeader title="UI 관리" description="메뉴 배치·메뉴 구성·색상 테마·글자 크기 등 학원 화면 모양을 정합니다. 고치는 동안 이 화면에서 바로 미리 보고, 저장하면 학원 직원 모두에게 적용됩니다.">
      <NPopconfirm v-if="canWrite" @positive-click="resetAll">
        <template #trigger><NButton secondary><template #icon><RotateCcw :size="15" /></template>기본값으로</NButton></template>
        메뉴·색상·화면 설정을 모두 처음 상태로 되돌릴까요?
      </NPopconfirm>
      <NButton secondary :disabled="!dirty" @click="revert">되돌리기</NButton>
      <NButton v-if="canWrite" type="primary" :disabled="!dirty" :loading="saving" @click="save"><template #icon><Save :size="15" /></template>저장</NButton>
    </PageHeader>
    <NAlert v-if="!canWrite" type="info" class="rise note">학원 설정 권한이 있는 직원만 저장할 수 있습니다. 바꿔 보는 것은 이 화면에서만 미리보기로 적용됩니다.</NAlert>
    <NAlert v-else-if="dirty" type="warning" class="rise note">미리보기 중입니다. [저장]을 눌러야 학원 직원 모두에게 적용됩니다.</NAlert>

    <!-- 메뉴 배치 -->
    <section class="card rise">
      <h3 class="card-title">메뉴 배치</h3>
      <div class="layouts">
        <button v-for="l in LAYOUTS" :key="l" type="button" class="layout" :class="{ on: draft.layout === l }" @click="draft.layout = l">
          <div class="mock" :class="`mock-${l.toLowerCase()}`">
            <div class="m-top"><i v-if="l !== 'SIDE'" /><i v-if="l !== 'SIDE'" /><i v-if="l !== 'SIDE'" /></div>
            <div class="m-body">
              <div v-if="l !== 'TOP'" class="m-side"><i /><i /><i /><i v-if="l === 'SIDE'" /><i v-if="l === 'SIDE'" /></div>
              <div class="m-main"><b /><b /></div>
            </div>
          </div>
          <div class="l-text">
            <strong><Check v-if="draft.layout === l" :size="14" /> {{ LAYOUT_LABEL[l].label }}</strong>
            <span class="muted">{{ LAYOUT_LABEL[l].desc }}</span>
          </div>
        </button>
      </div>
      <p class="muted small"><Monitor :size="13" /> 휴대폰처럼 화면이 좁으면 어느 배치든 왼쪽 위 메뉴 단추(서랍 메뉴)로 보입니다.</p>
    </section>

    <!-- 색상 테마 -->
    <section class="card rise">
      <h3 class="card-title">색상 테마</h3>
      <div class="swatches">
        <button v-for="a in ACCENT_KEYS" :key="a" type="button" class="sw" :class="{ on: draft.accent === a }" :aria-pressed="draft.accent === a" @click="draft.accent = a">
          <span class="dot" :style="{ background: swatch(a) }"><Check v-if="draft.accent === a" :size="16" color="#fff" /></span>
          <span>{{ ACCENTS[a].label }}</span>
        </button>
      </div>
      <div class="row-item">
        <div><strong>기본 화면 모드</strong><div class="muted small">'직원마다 선택'이 아니면, 주/야를 직접 바꾼 적 없는 직원에게 이 모드로 보입니다.</div></div>
        <NRadioGroup v-model:value="draft.defaultMode" size="small">
          <NRadioButton v-for="(label, k) in DEFAULT_MODE_LABEL" :key="k" :value="k">{{ label }}</NRadioButton>
        </NRadioGroup>
      </div>
    </section>

    <!-- 화면 스타일 -->
    <section class="card rise">
      <h3 class="card-title">화면 스타일</h3>
      <div class="row-item">
        <div><strong>글자 크기</strong><div class="muted small">본문 화면 전체 크기를 조절합니다.</div></div>
        <NRadioGroup v-model:value="draft.fontSize" size="small">
          <NRadioButton v-for="(label, k) in FONT_SIZE_LABEL" :key="k" :value="k">{{ label }}</NRadioButton>
        </NRadioGroup>
      </div>
      <div class="row-item">
        <div><strong>화면 밀도</strong><div class="muted small">'촘촘하게'는 표·카드 여백을 줄여 한 화면에 더 많이 보여 줍니다.</div></div>
        <NRadioGroup v-model:value="draft.density" size="small">
          <NRadioButton v-for="(label, k) in DENSITY_LABEL" :key="k" :value="k">{{ label }}</NRadioButton>
        </NRadioGroup>
      </div>
      <div class="row-item">
        <div><strong>모서리</strong><div class="muted small">카드·버튼·입력칸 모서리 모양</div></div>
        <NRadioGroup v-model:value="draft.radius" size="small">
          <NRadioButton v-for="(label, k) in RADIUS_LABEL" :key="k" :value="k">{{ label }}</NRadioButton>
        </NRadioGroup>
      </div>
      <div class="row-item">
        <div><strong>화면 전환 효과</strong><div class="muted small">끄면 화면이 움직이는 효과 없이 바로 바뀝니다 (느린 PC에 권장).</div></div>
        <NSwitch v-model:value="draft.animations"><template #checked>켜짐</template><template #unchecked>꺼짐</template></NSwitch>
      </div>
      <div class="row-item">
        <div><strong>시작 화면</strong><div class="muted small">로그인하면 처음 보이는 화면</div></div>
        <NSelect v-model:value="draft.startPage" :options="startOptions" filterable style="width: 280px" />
      </div>
    </section>

    <!-- 메뉴 구성 -->
    <section class="card rise">
      <div class="between">
        <h3 class="card-title">메뉴 구성</h3>
        <span class="muted small">숨긴 메뉴 {{ hiddenCount }}개</span>
      </div>
      <p class="muted small">상위 메뉴 순서를 바꾸고, 쓰지 않는 메뉴를 숨기고, 이름을 학원에 맞게 바꿉니다. 메뉴를 숨겨도 권한은 그대로이며 주소·바로가기로는 열 수 있습니다.</p>
      <ul class="menus">
        <li v-for="(n, i) in orderedGroups" :key="n.id" :class="{ off: !shown(n.id) }">
          <div class="m-row">
            <div class="order">
              <NButton quaternary circle size="tiny" aria-label="위로" :disabled="i === 0" @click="move(n.id, -1)"><ArrowUp :size="13" /></NButton>
              <NButton quaternary circle size="tiny" aria-label="아래로" :disabled="i === orderedGroups.length - 1" @click="move(n.id, 1)"><ArrowDown :size="13" /></NButton>
            </div>
            <component :is="n.icon" v-if="n.icon" :size="17" class="m-icon" />
            <NInput :value="draft.menuLabels[n.id] ?? ''" :placeholder="n.label" size="small" maxlength="20" class="m-name" @update:value="(v: string) => setLabel(n.id, v)" />
            <NTag v-if="LOCKED_MENUS.includes(n.id)" size="small" :bordered="false">항상 표시</NTag>
            <NSwitch v-else :value="shown(n.id)" size="small" @update:value="(v: boolean) => setShown(n.id, v)" />
          </div>
          <ul v-if="n.children?.length && shown(n.id)" class="subs">
            <li v-for="c in n.children" :key="c.id" :class="{ off: !shown(c.id) }">
              <NInput :value="draft.menuLabels[c.id] ?? ''" :placeholder="c.label" size="small" maxlength="20" class="m-name" @update:value="(v: string) => setLabel(c.id, v)" />
              <NTag v-if="LOCKED_MENUS.includes(c.id)" size="small" :bordered="false">항상 표시</NTag>
              <NSwitch v-else :value="shown(c.id)" size="small" @update:value="(v: boolean) => setShown(c.id, v)" />
            </li>
          </ul>
        </li>
      </ul>
    </section>
  </div>
</template>

<style scoped>
.page > section {
  margin-bottom: 16px;
}
.note {
  margin-bottom: 16px;
}
.small {
  font-size: 12.5px;
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
.layouts {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 10px;
}
.layout {
  display: grid;
  gap: 10px;
  padding: 12px;
  border: 1px solid var(--border);
  border-radius: 14px;
  background: var(--surface-2);
  color: inherit;
  font: inherit;
  text-align: left;
  cursor: pointer;
}
.layout.on {
  border-color: var(--brand);
  box-shadow: var(--glow);
}
.l-text {
  display: grid;
  gap: 4px;
  font-size: 13px;
}
.l-text strong {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 14px;
  color: var(--text-1);
}
/* 배치 미리보기 그림 */
.mock {
  height: 92px;
  border-radius: 8px;
  border: 1px solid var(--border);
  background: var(--surface);
  overflow: hidden;
  display: grid;
  grid-template-rows: 16px 1fr;
}
.m-top {
  display: flex;
  gap: 5px;
  align-items: center;
  padding: 0 8px;
  border-bottom: 1px solid var(--border);
}
.m-top i {
  width: 22px;
  height: 5px;
  border-radius: 3px;
  background: var(--brand);
  opacity: 0.7;
}
.m-body {
  display: flex;
  min-height: 0;
}
.m-side {
  width: 30%;
  border-right: 1px solid var(--border);
  padding: 6px;
  display: grid;
  align-content: start;
  gap: 4px;
}
.mock-mixed .m-side {
  width: 24%;
}
.m-side i {
  height: 5px;
  border-radius: 3px;
  background: var(--brand);
  opacity: 0.45;
}
.m-main {
  flex: 1;
  padding: 8px;
  display: grid;
  align-content: start;
  gap: 6px;
}
.m-main b {
  height: 16px;
  border-radius: 4px;
  background: var(--surface-2);
}
.swatches {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(118px, 1fr));
  gap: 10px;
  margin-bottom: 12px;
}
.sw {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 10px;
  border: 1px solid var(--border);
  border-radius: 12px;
  background: var(--surface-2);
  color: inherit;
  font: inherit;
  font-size: 13px;
  cursor: pointer;
}
.sw.on {
  border-color: var(--brand);
  box-shadow: var(--glow);
}
.dot {
  width: 26px;
  height: 26px;
  border-radius: 50%;
  display: grid;
  place-items: center;
  flex-shrink: 0;
}
.row-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 12px 0;
  border-top: 1px solid var(--border);
  flex-wrap: wrap;
}
.row-item .small {
  display: block;
  margin-top: 2px;
}
.menus,
.subs {
  list-style: none;
  margin: 0;
  padding: 0;
}
.menus > li {
  border: 1px solid var(--border);
  border-radius: 12px;
  padding: 8px 10px;
  margin-top: 8px;
}
.menus li.off .m-name {
  opacity: 0.5;
}
.m-row,
.subs li {
  display: flex;
  align-items: center;
  gap: 8px;
}
.order {
  display: flex;
  flex-direction: column;
}
.m-icon {
  color: var(--text-2);
  flex-shrink: 0;
}
.m-name {
  flex: 1;
  max-width: 320px;
}
.subs {
  margin: 6px 0 2px 62px;
  display: grid;
  gap: 6px;
}
@media (max-width: 860px) {
  .layouts {
    grid-template-columns: 1fr;
  }
  .subs {
    margin-left: 20px;
  }
}
</style>

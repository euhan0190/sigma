<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { NCheckbox, NTooltip, useMessage } from 'naive-ui'
import { LayoutDashboard, Lock } from '@lucide/vue'
import PageHeader from '@/components/PageHeader.vue'
import { DATA_SCOPE, getRoleMatrix, PERMISSIONS, ROLE_LABEL, setPermission } from '@/api/admin'
import { db } from '@/api/mock/db'
import { isReal } from '@/api/client'
import { useAppStore } from '@/stores/app'
import { useUiStore } from '@/stores/ui'
import { academyMenu } from '@/router/menus'
import { applyMenu } from '@/api/uiSettings'
import type { RoleCode } from '@/api/types'

/** 권한 설정 (FR-AC-081, 03_contracts/01_permission-codes.md) */
const message = useMessage()
const ROLES: RoleCode[] = ['OWNER', 'MANAGER', 'STAFF', 'TEACHER']
const matrix = ref<Record<RoleCode, string[]> | null>(null)
onMounted(async () => (matrix.value = await getRoleMatrix()))

const app = useAppStore()
const plan = db.plans.find((p) => p.code === 'STANDARD')!
/** 요금제에 없는 기능의 권한은 흐리게 표시 (실제 연결: 로그인한 학원의 요금제 기능) */
const featureOn = (f?: string) => !f || (isReal('staff') ? (app.me?.tenant?.features ?? []).includes(f) : plan.features.find((x) => x.code === f)?.enabled !== false)

/**
 * 좌측 메뉴와 같은 순서·이름·아이콘으로 묶는다. UI 관리에서 바꾼 메뉴 순서·이름을 따르고,
 * 숨긴 메뉴도 권한은 정할 수 있어야 하므로 빼지 않는다. 대시보드는 로고로 들어가므로 맨 앞.
 */
const ui = useUiStore()
onMounted(() => ui.load())
const groups = computed(() => {
  const menu = applyMenu(academyMenu, { ...ui.current, hiddenMenus: [] })
  const order = (id?: string) => (id ? menu.findIndex((n) => n.id === id) : -1)
  return [...PERMISSIONS]
    .sort((a, b) => order(a.menuId) - order(b.menuId))
    .map((g) => {
      const node = menu.find((n) => n.id === g.menuId)
      return { ...g, label: node?.label ?? g.group, icon: node?.icon ?? LayoutDashboard }
    })
})

async function toggle(role: RoleCode, code: string, granted: boolean) {
  try {
    await setPermission(role, code, granted)
    const list = matrix.value![role]
    matrix.value![role] = granted ? [...list, code] : list.filter((c) => c !== code)
    message.success(`${ROLE_LABEL[role]} 권한을 변경했습니다. 해당 직원에게 바로 적용됩니다. (감사 로그 기록)`)
  } catch (e) {
    message.error((e as Error).message)
  }
}
</script>

<template>
  <div class="page">
    <PageHeader title="권한 설정" description="역할별로 메뉴·기능 권한을 정합니다. 변경은 1분 안에 모든 직원에게 적용됩니다." />
    <section v-if="matrix" class="card rise">
      <div class="table-wrap">
        <table>
          <thead>
            <tr>
              <th class="perm">권한</th>
              <th v-for="r in ROLES" :key="r">
                <div class="role-head">
                  <strong>{{ ROLE_LABEL[r] }}</strong>
                  <span class="muted">{{ DATA_SCOPE[r] }}</span>
                </div>
              </th>
            </tr>
          </thead>
          <tbody>
            <template v-for="g in groups" :key="g.group">
              <tr class="group">
                <td :colspan="ROLES.length + 1">
                  <span class="group-label"><component :is="g.icon" :size="15" />{{ g.label }}</span>
                </td>
              </tr>
              <tr v-for="p in g.items" :key="g.group + p.code" :class="{ locked: !featureOn(p.feature) }">
                <td class="perm">
                  <span>{{ p.label }}</span>
                  <code>{{ p.code }}</code>
                  <span v-if="p.screens" class="screens">{{ p.screens }}</span>
                  <NTooltip v-if="!featureOn(p.feature)">
                    <template #trigger><Lock :size="13" class="lock" /></template>
                    Premium 요금제 기능입니다.
                  </NTooltip>
                </td>
                <td v-for="r in ROLES" :key="r" class="cell">
                  <NCheckbox
                    :checked="matrix[r].includes(p.code)"
                    :disabled="r === 'OWNER' || !featureOn(p.feature)"
                    :aria-label="`${ROLE_LABEL[r]} ${p.label}`"
                    @update:checked="(v: boolean) => toggle(r, p.code, v)"
                  />
                </td>
              </tr>
            </template>
          </tbody>
        </table>
      </div>
    </section>
  </div>
</template>

<style scoped>
.table-wrap {
  overflow-x: auto;
}
table {
  width: 100%;
  border-collapse: collapse;
  min-width: 640px;
}
th,
td {
  padding: 10px 12px;
  border-bottom: 1px solid var(--border);
  text-align: center;
}
th {
  position: sticky;
  top: 0;
  background: var(--surface);
}
.role-head {
  display: flex;
  flex-direction: column;
  font-size: 12px;
}
.role-head strong {
  font-size: 14px;
}
.perm {
  text-align: left;
}
td.perm {
  display: flex;
  align-items: center;
  gap: 8px;
}
code {
  font-size: 11px;
  color: var(--text-3);
  background: var(--surface-2);
  padding: 1px 6px;
  border-radius: 6px;
}
.group td {
  text-align: left;
  font-weight: 800;
  font-size: 12.5px;
  color: var(--brand);
  background: color-mix(in srgb, var(--brand) 6%, transparent);
}
.group-label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.screens {
  font-size: 11.5px;
  color: var(--text-3);
}
.locked {
  opacity: 0.55;
}
.lock {
  color: var(--warning);
}
</style>

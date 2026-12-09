<script setup lang="ts">
import { ref } from 'vue'
import { NButton, NTooltip } from 'naive-ui'
import { ChartLine, Table2 } from '@lucide/vue'

/**
 * 차트 카드. 모든 차트에 '표로 보기'를 제공한다(색만으로 구분하지 않도록, 라이트 테마 대비 보완).
 * table: 첫 행은 머리글.
 */
defineProps<{ title: string; subtitle?: string; table?: (string | number)[][] }>()
const showTable = ref(false)
</script>

<template>
  <section class="card rise">
    <div class="card-head">
      <div>
        <h3 class="card-title">{{ title }}</h3>
        <div v-if="subtitle" class="card-sub">{{ subtitle }}</div>
      </div>
      <div class="row">
        <slot name="actions" />
        <NTooltip v-if="table">
          <template #trigger>
            <NButton quaternary circle size="small" :aria-label="showTable ? '차트로 보기' : '표로 보기'" @click="showTable = !showTable">
              <component :is="showTable ? ChartLine : Table2" :size="16" />
            </NButton>
          </template>
          {{ showTable ? '차트로 보기' : '표로 보기' }}
        </NTooltip>
      </div>
    </div>
    <div v-if="showTable && table" class="table-wrap">
      <table>
        <thead>
          <tr>
            <th v-for="(h, i) in table[0]" :key="i">{{ h }}</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="(row, r) in table.slice(1)" :key="r">
            <td v-for="(cell, c) in row" :key="c" :class="{ num: typeof cell === 'number' }">{{ typeof cell === 'number' ? cell.toLocaleString('ko-KR') : cell }}</td>
          </tr>
        </tbody>
      </table>
    </div>
    <slot v-else />
  </section>
</template>

<style scoped>
.table-wrap {
  max-height: 320px;
  overflow: auto;
}
table {
  width: 100%;
  border-collapse: collapse;
  font-size: 13px;
}
th,
td {
  text-align: left;
  padding: 8px 10px;
  border-bottom: 1px solid var(--border);
}
th {
  color: var(--text-3);
  font-weight: 600;
  position: sticky;
  top: 0;
  background: var(--surface);
}
td.num {
  text-align: right;
  font-variant-numeric: tabular-nums;
}
</style>

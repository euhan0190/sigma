<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import StatusBadge from '@/components/StatusBadge.vue'
import { getPortalAttendance, listChildren } from '@/api/portal'
import { usePortalChild } from './usePortalChild'
import { ATTENDANCE } from '@/utils/labels'
import { dayjs } from '@/utils/format'

/** 출결 이력 (FR-PT-003) */
const { childId, children } = usePortalChild()
const rows = ref<Awaited<ReturnType<typeof getPortalAttendance>>>([])
onMounted(async () => {
  if (!children.value.length) children.value = await listChildren()
  childId.value ??= children.value[0]?.id ?? null
  if (childId.value) rows.value = await getPortalAttendance(childId.value)
})
const month = dayjs()
const days = computed(() => {
  const start = month.startOf('month')
  const offset = (start.day() + 6) % 7
  return [
    ...Array.from({ length: offset }, () => null),
    ...Array.from({ length: month.daysInMonth() }, (_, i) => {
      const d = start.add(i, 'day').format('YYYY-MM-DD')
      return { d: i + 1, rec: rows.value.find((r) => r.date === d) }
    }),
  ]
})
const COLOR: Record<string, string> = { PRESENT: 'var(--good)', LATE: 'var(--warning)', EARLY_LEAVE: 'var(--serious)', ABSENT: 'var(--critical)', EXCUSED: '#7f88a3' }
</script>

<template>
  <div class="att">
    <h2 class="title">{{ month.format('M월') }} 출결</h2>
    <div class="cal rise">
      <span v-for="w in ['월', '화', '수', '목', '금', '토', '일']" :key="w" class="w">{{ w }}</span>
      <div v-for="(c, i) in days" :key="i" class="c" :class="{ empty: !c, today: c?.d === month.date() }">
        <template v-if="c">
          <span>{{ c.d }}</span>
          <i v-if="c.rec" :style="{ background: COLOR[c.rec.status] }" :title="ATTENDANCE[c.rec.status].label" />
        </template>
      </div>
    </div>
    <div class="legend">
      <span v-for="k in ['PRESENT', 'LATE', 'EARLY_LEAVE', 'ABSENT', 'EXCUSED'] as const" :key="k"><i :style="{ background: COLOR[k] }" />{{ ATTENDANCE[k].label }}</span>
    </div>
    <div class="list">
      <div v-for="r in rows.slice(0, 15)" :key="r.date + r.className" class="row-item">
        <div>
          <strong>{{ dayjs(r.date).format('M/D (dd)') }}</strong>
          <div class="muted small">{{ r.className }} · {{ r.time }}</div>
        </div>
        <StatusBadge :tone="ATTENDANCE[r.status].tone" :label="ATTENDANCE[r.status].label" />
      </div>
    </div>
  </div>
</template>

<style scoped>
.title {
  font-size: 18px;
  margin: 4px 0 14px;
}
.cal {
  display: grid;
  grid-template-columns: repeat(7, 1fr);
  gap: 4px;
  padding: 12px;
  border-radius: 18px;
  background: var(--surface);
  border: 1px solid var(--border);
}
.w {
  text-align: center;
  font-size: 11px;
  color: var(--text-3);
  padding-bottom: 4px;
}
.c {
  aspect-ratio: 1;
  border-radius: 10px;
  background: var(--surface-2);
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 3px;
  font-size: 12px;
}
.c.empty {
  background: transparent;
}
.c.today {
  outline: 2px solid var(--brand);
}
.c i {
  width: 7px;
  height: 7px;
  border-radius: 50%;
}
.legend {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  font-size: 11.5px;
  color: var(--text-2);
  margin: 10px 2px 14px;
}
.legend span {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
.legend i {
  width: 8px;
  height: 8px;
  border-radius: 50%;
}
.list {
  border-radius: 18px;
  background: var(--surface);
  border: 1px solid var(--border);
  padding: 4px 14px;
}
.row-item {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 10px 0;
  border-bottom: 1px solid var(--border);
}
.row-item:last-child {
  border-bottom: none;
}
.small {
  font-size: 12px;
}
/* PC: 달력과 최근 출결 목록을 나란히 */
@media (min-width: 900px) {
  .att {
    display: grid;
    grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
    grid-template-areas: 'title title' 'cal list' 'legend list';
    gap: 0 20px;
    align-items: start;
  }
  .att .title {
    grid-area: title;
  }
  .att .cal {
    grid-area: cal;
  }
  .att .legend {
    grid-area: legend;
  }
  .att .list {
    grid-area: list;
    margin-top: 0;
  }
}
</style>

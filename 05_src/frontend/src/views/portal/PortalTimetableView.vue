<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { getPortalTimetable, listChildren } from '@/api/portal'
import { usePortalChild } from './usePortalChild'
import { DAY_LABELS, dayjs } from '@/utils/format'

/** 자녀 시간표 (FR-PT-002) */
const { childId, children } = usePortalChild()
const slots = ref<Awaited<ReturnType<typeof getPortalTimetable>>>([])
onMounted(async () => {
  if (!children.value.length) children.value = await listChildren()
  childId.value ??= children.value[0]?.id ?? null
  if (childId.value) slots.value = await getPortalTimetable(childId.value)
})
const todayIso = dayjs().day() === 0 ? 7 : dayjs().day()
const byDay = computed(() => [1, 2, 3, 4, 5, 6].map((d) => ({ d, items: slots.value.filter((s) => s.dayOfWeek === d).sort((a, b) => a.startTime.localeCompare(b.startTime)) })))
</script>

<template>
  <div class="tt">
    <h2 class="title">주간 시간표</h2>
    <div v-for="row in byDay" :key="row.d" class="day rise" :class="{ today: row.d === todayIso }">
      <div class="label">{{ DAY_LABELS[row.d] }}</div>
      <div class="items">
        <div v-if="!row.items.length" class="muted small">수업 없음</div>
        <div v-for="s in row.items" :key="`${s.className}-${s.startTime}`" class="item">
          <strong>{{ s.className }}</strong>
          <span class="muted small">{{ s.startTime }}–{{ s.endTime }} · {{ s.room }} · {{ s.teacher }}</span>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.title {
  font-size: 18px;
  margin: 4px 0 14px;
}
.day {
  display: grid;
  grid-template-columns: 44px 1fr;
  gap: 10px;
  padding: 12px;
  border-radius: 16px;
  background: var(--surface);
  border: 1px solid var(--border);
  margin-bottom: 8px;
}
.day.today {
  border-color: var(--brand);
  box-shadow: var(--glow);
}
.label {
  width: 36px;
  height: 36px;
  border-radius: 12px;
  display: grid;
  place-items: center;
  font-weight: 800;
  background: var(--surface-2);
}
.day.today .label {
  background: var(--brand-grad);
  color: #fff;
}
.items {
  display: grid;
  gap: 6px;
}
.item {
  display: flex;
  flex-direction: column;
}
.small {
  font-size: 12px;
}
/* PC: 요일을 가로로 나란히 (주간 보기) */
@media (min-width: 900px) {
  .tt {
    display: grid;
    grid-template-columns: repeat(6, minmax(0, 1fr));
    gap: 12px;
    align-items: start;
  }
  .tt .title {
    grid-column: 1 / -1;
  }
  .tt .day {
    grid-template-columns: 1fr;
    margin: 0;
    min-height: 140px;
  }
}
</style>

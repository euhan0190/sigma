<script setup lang="ts">
import { computed } from 'vue'
import { CircleAlert, CircleCheck, CircleX, Clock, Hourglass, TriangleAlert } from '@lucide/vue'

/**
 * 상태 표시. 상태 색은 정해진 4가지(정상·주의·경고·위험)만 쓰고, 항상 아이콘 + 글자를 함께 보여 색만으로 구분하지 않는다.
 */
type Tone = 'good' | 'warning' | 'serious' | 'critical' | 'neutral' | 'info'
const props = defineProps<{ tone: Tone; label: string }>()

const icon = computed(
  () =>
    ({
      good: CircleCheck,
      warning: TriangleAlert,
      serious: CircleAlert,
      critical: CircleX,
      neutral: Clock,
      info: Hourglass,
    })[props.tone],
)
</script>

<template>
  <span class="badge" :class="tone">
    <component :is="icon" :size="13" :stroke-width="2.4" />
    {{ label }}
  </span>
</template>

<style scoped>
.badge {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 9px 3px 7px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 600;
  white-space: nowrap;
  color: var(--text-1);
  background: var(--surface-2);
  border: 1px solid var(--border);
}
.good svg {
  color: var(--good);
}
.warning svg {
  color: var(--warning);
}
.serious svg {
  color: var(--serious);
}
.critical svg {
  color: var(--critical);
}
.neutral svg {
  color: var(--text-3);
}
.info svg {
  color: var(--brand);
}
.good {
  background: color-mix(in srgb, var(--good) 12%, transparent);
}
.warning {
  background: color-mix(in srgb, var(--warning) 14%, transparent);
}
.serious {
  background: color-mix(in srgb, var(--serious) 14%, transparent);
}
.critical {
  background: color-mix(in srgb, var(--critical) 13%, transparent);
}
</style>

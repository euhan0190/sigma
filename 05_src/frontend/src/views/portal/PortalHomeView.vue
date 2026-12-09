<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { NButton, NEmpty } from 'naive-ui'
import { BellRing, CalendarCheck, Clock, NotebookPen, Pin, Wallet } from '@lucide/vue'
import { getPortalHome, listChildren } from '@/api/portal'
import { usePortalChild } from './usePortalChild'
import { dayjs, percent, won } from '@/utils/format'

/** 학부모 포털 홈 (FR-PT-001, FR-PT-007) */
const router = useRouter()
const { childId, children } = usePortalChild()
const home = ref<Awaited<ReturnType<typeof getPortalHome>> | null>(null)

async function load() {
  if (!children.value.length) children.value = await listChildren()
  if (!childId.value) childId.value = children.value[0]?.id ?? null
  if (childId.value) home.value = await getPortalHome(childId.value)
}
onMounted(load)
watch(childId, load)
</script>

<template>
  <div class="home">
    <div v-if="children.length > 1" class="kids">
      <button v-for="c in children" :key="c.id" :class="{ on: c.id === childId }" @click="childId = c.id">{{ c.name }} <small>{{ c.grade }}</small></button>
    </div>
    <template v-if="home">
      <section v-if="home.unpaid.length" class="pay-banner rise">
        <div>
          <div class="small">납부할 수강료가 있어요</div>
          <b>{{ won(home.unpaid.reduce((s, u) => s + u.amount, 0)) }}</b>
          <div class="small">기한 {{ dayjs(home.unpaid[0]!.dueDate).format('M월 D일') }}</div>
        </div>
        <NButton round color="#ffffff" text-color="#4338ca" @click="router.push('/portal/invoices')"><Wallet :size="15" style="margin-right: 4px" />결제하기</NButton>
      </section>

      <div class="tiles">
        <div class="tile rise">
          <CalendarCheck :size="18" />
          <span>누적 출석률</span>
          <b>{{ percent(home.attendanceRate, 0) }}</b>
        </div>
        <div class="tile rise">
          <NotebookPen :size="18" />
          <span>남은 과제</span>
          <b>{{ home.assignments.length }}개</b>
        </div>
      </div>

      <section class="p-card rise">
        <h3>오늘 수업</h3>
        <NEmpty v-if="!home.todayLessons.length" description="오늘은 수업이 없어요" size="small" />
        <div v-for="l in home.todayLessons" :key="l.id" class="lesson" :class="l.state">
          <div class="time">{{ l.startTime }}</div>
          <div>
            <strong>{{ l.className }}</strong>
            <div class="muted small"><Clock :size="11" /> {{ l.startTime }}–{{ l.endTime }} · {{ l.room }} · {{ l.teacher }} 선생님</div>
          </div>
          <span class="state">{{ l.state === 'DONE' ? '완료' : l.state === 'ONGOING' ? '수업 중' : '예정' }}</span>
        </div>
        <div v-if="!home.todayLessons.length && home.nextLesson" class="muted small next">다음 수업: {{ dayjs(home.nextLesson.date).format('M/D (dd)') }} {{ home.nextLesson.startTime }} {{ home.nextLesson.className }}</div>
      </section>

      <section v-if="home.assignments.length" class="p-card rise">
        <h3>과제</h3>
        <div v-for="a in home.assignments" :key="a.id" class="list">
          <strong>{{ a.title }}</strong>
          <span class="muted small">{{ a.className }} · {{ dayjs(a.dueAt).format('M/D HH:mm') }} 마감</span>
        </div>
      </section>

      <section class="p-card rise">
        <h3><BellRing :size="15" /> 학원 소식</h3>
        <div v-for="n in home.notices" :key="n.id" class="list" @click="router.push('/portal/notices')">
          <strong><Pin v-if="n.pinned" :size="12" /> {{ n.title }}</strong>
          <span class="muted small">{{ dayjs(n.publishedAt).format('M월 D일') }}</span>
        </div>
      </section>
    </template>
  </div>
</template>

<style scoped>
.home {
  display: grid;
  gap: 14px;
}
.kids {
  display: flex;
  gap: 8px;
}
.kids button {
  flex: 1;
  padding: 10px;
  border-radius: 14px;
  border: 1px solid var(--border);
  background: var(--surface);
  color: inherit;
  font: inherit;
  font-weight: 700;
}
.kids button.on {
  border-color: var(--brand);
  color: var(--brand);
}
.pay-banner {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 18px;
  border-radius: 20px;
  color: #fff;
  background: linear-gradient(135deg, #6d5dfc, #3b82f6);
  box-shadow: 0 14px 30px -14px rgba(76, 70, 220, 0.8);
}
.pay-banner b {
  font-size: 24px;
  display: block;
  margin: 2px 0;
}
.small {
  font-size: 12px;
}
.tiles {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
}
.tile {
  padding: 14px;
  border-radius: 18px;
  background: var(--surface);
  border: 1px solid var(--border);
  display: grid;
  gap: 4px;
  color: var(--text-2);
  font-size: 12.5px;
}
.tile svg {
  color: var(--brand);
}
.tile b {
  font-size: 22px;
  color: var(--text-1);
}
.p-card {
  padding: 16px;
  border-radius: 20px;
  background: var(--surface);
  border: 1px solid var(--border);
}
.p-card h3 {
  margin: 0 0 10px;
  font-size: 15px;
  display: flex;
  align-items: center;
  gap: 6px;
}
.lesson {
  display: grid;
  grid-template-columns: 48px 1fr auto;
  gap: 10px;
  align-items: center;
  padding: 10px 0;
  border-bottom: 1px solid var(--border);
}
.lesson:last-child {
  border-bottom: none;
}
.lesson.DONE {
  opacity: 0.6;
}
.time {
  font-weight: 800;
  font-variant-numeric: tabular-nums;
}
.state {
  font-size: 11.5px;
  font-weight: 700;
  padding: 3px 8px;
  border-radius: 999px;
  background: var(--surface-2);
}
.lesson.ONGOING .state {
  background: var(--good);
  color: #fff;
}
.list {
  display: flex;
  flex-direction: column;
  padding: 8px 0;
  border-bottom: 1px solid var(--border);
  cursor: pointer;
}
.list:last-child {
  border-bottom: none;
}
.next {
  margin-top: 8px;
}
/* PC: 2단 (자녀 선택·납부 안내·요약은 한 줄 전체) */
@media (min-width: 900px) {
  .home {
    grid-template-columns: 1fr 1fr;
    align-items: start;
    gap: 18px;
  }
  .kids,
  .pay-banner,
  .tiles {
    grid-column: 1 / -1;
  }
}
</style>

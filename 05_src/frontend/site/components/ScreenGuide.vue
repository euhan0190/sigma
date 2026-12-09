<script setup lang="ts">
import DeviceShot from './DeviceShot.vue'

export interface Guide {
  id: string
  eyebrow: string
  title: string
  desc: string
  roles: string[]
  path?: string
  shot: string
  kind?: 'browser' | 'phone' | 'tablet'
  url?: string
  callouts: { x: number; y: number; title: string; desc: string }[]
  steps: string[]
  tip?: string
}

/** 상세 소개 한 묶음: 화면 캡처(번호 표시) + 화면 구성 설명 + 사용 순서 */
defineProps<{ guide: Guide; reverse?: boolean }>()
</script>

<template>
  <section :id="guide.id" class="guide" :class="{ reverse, narrow: guide.kind === 'phone' }">
    <div class="shot" v-reveal>
      <DeviceShot :name="guide.shot" :kind="guide.kind" :url="guide.url" :alt="`${guide.title} 화면`" :callouts="guide.callouts" />
    </div>
    <div class="body">
      <span class="eyebrow" v-reveal>{{ guide.eyebrow }}</span>
      <h3 v-reveal="60">{{ guide.title }}</h3>
      <p class="desc" v-reveal="100">{{ guide.desc }}</p>
      <div class="meta" v-reveal="120">
        <span v-if="guide.path" class="chip path">{{ guide.path }}</span>
        <span v-for="r in guide.roles" :key="r" class="chip role">{{ r }}</span>
      </div>

      <h4 v-reveal>화면 구성</h4>
      <ol class="callouts" v-reveal>
        <li v-for="(c, i) in guide.callouts" :key="i">
          <span class="num">{{ i + 1 }}</span>
          <div>
            <strong>{{ c.title }}</strong>
            <p>{{ c.desc }}</p>
          </div>
        </li>
      </ol>

      <h4 v-reveal>사용 방법</h4>
      <ol class="steps" v-reveal>
        <li v-for="(s, i) in guide.steps" :key="i"><span v-html="s" /></li>
      </ol>
      <p v-if="guide.tip" class="tip" v-reveal>💡 {{ guide.tip }}</p>
    </div>
  </section>
</template>

<style scoped>
.guide {
  display: grid;
  grid-template-columns: 1.25fr 1fr;
  gap: 56px;
  align-items: start;
  padding: 72px 0;
  border-top: 1px solid var(--border);
}
.guide:first-of-type {
  border-top: 0;
}
.guide.narrow {
  grid-template-columns: 0.8fr 1.2fr;
}
.guide.reverse .shot {
  order: 2;
}
.shot {
  position: sticky;
  top: calc(var(--nav-h) + 70px);
}
.body h3 {
  margin-top: 14px;
  font-size: clamp(26px, 3vw, 34px);
  font-weight: 800;
}
.desc {
  margin: 12px 0 0;
  color: var(--text-2);
  font-size: 17px;
}
.meta {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 16px;
}
.path {
  background: color-mix(in srgb, var(--brand) 12%, transparent);
  color: var(--brand);
}
.body h4 {
  margin: 30px 0 12px;
  font-size: 15px;
  color: var(--muted);
  letter-spacing: 0.02em;
}
.callouts,
.steps {
  margin: 0;
  padding: 0;
  list-style: none;
}
.callouts li {
  display: flex;
  gap: 12px;
  padding: 10px 0;
  border-bottom: 1px dashed var(--border);
}
.callouts .num {
  flex: none;
  display: grid;
  place-items: center;
  width: 26px;
  height: 26px;
  border-radius: 50%;
  background: var(--grad);
  color: #fff;
  font-size: 13px;
  font-weight: 800;
}
.callouts strong {
  font-size: 15px;
}
.callouts p {
  margin: 2px 0 0;
  color: var(--text-2);
  font-size: 14px;
}
.steps {
  counter-reset: s;
}
.steps li {
  position: relative;
  padding: 8px 0 8px 36px;
  counter-increment: s;
  font-size: 15px;
  color: var(--text-2);
}
.steps li::before {
  content: counter(s);
  position: absolute;
  left: 0;
  top: 8px;
  width: 24px;
  height: 24px;
  border-radius: 8px;
  display: grid;
  place-items: center;
  background: var(--surface-2);
  color: var(--brand);
  font-weight: 800;
  font-size: 13px;
}
.steps :deep(b) {
  color: var(--text);
}
.tip {
  margin-top: 18px;
  padding: 14px 16px;
  border-radius: 14px;
  background: color-mix(in srgb, var(--amber) 14%, transparent);
  font-size: 14px;
  color: var(--text);
}
@media (max-width: 960px) {
  .guide,
  .guide.narrow {
    grid-template-columns: 1fr;
    gap: 32px;
    padding: 56px 0;
  }
  .guide.reverse .shot {
    order: 0;
  }
  .shot {
    position: static;
  }
}
</style>

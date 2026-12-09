<script setup lang="ts">
import { ArrowRight } from '@lucide/vue'
import ScreenGuide, { type Guide } from './ScreenGuide.vue'
import DeviceShot from './DeviceShot.vue'
import { LINKS } from '../lib/site'

/** 원장용·학부모 앱·출결 상세 소개 페이지 공통 틀 */
defineProps<{
  eyebrow: string
  title: string
  lead: string
  heroShot: string
  heroKind?: 'browser' | 'phone' | 'tablet'
  /** 휴대폰 화면일 때 뒤에 겹쳐 보여 줄 두 번째 화면(선택) */
  heroShot2?: string
  guides: Guide[]
  docsHref: string
}>()
</script>

<template>
  <section class="f-hero">
    <div class="mesh" aria-hidden="true"><i></i><i></i><i></i></div>
    <div class="container f-hero-inner" :class="`kind-${heroKind ?? 'browser'}`">
      <div>
        <span class="eyebrow" v-reveal>{{ eyebrow }}</span>
        <h1 v-reveal="60" v-html="title" />
        <p class="lead" v-reveal="120">{{ lead }}</p>
        <div class="cta" v-reveal="180">
          <a :href="LINKS.signup" class="btn btn-primary btn-lg">무료 체험 시작 <ArrowRight :size="18" /></a>
          <a :href="docsHref" class="btn btn-ghost btn-lg">사용자 문서</a>
        </div>
      </div>
      <div class="f-hero-shot" :class="{ duo: heroShot2 }" v-reveal="150">
        <div v-if="heroShot2" class="back-shot" aria-hidden="true">
          <DeviceShot :name="heroShot2" :kind="heroKind" alt="" eager />
        </div>
        <div class="front-shot">
          <DeviceShot :name="heroShot" :kind="heroKind" :alt="`${eyebrow} 대표 화면`" eager />
        </div>
      </div>
    </div>
  </section>

  <nav class="subnav" aria-label="화면 목록">
    <div class="container subnav-inner">
      <a v-for="g in guides" :key="g.id" :href="`#${g.id}`">{{ g.eyebrow }}</a>
    </div>
  </nav>

  <div class="container">
    <ScreenGuide v-for="(g, i) in guides" :key="g.id" :guide="g" :reverse="i % 2 === 1" />
  </div>

  <section class="section tight">
    <div class="container end card" v-reveal>
      <div>
        <h2>더 자세한 사용 방법이 필요하신가요?</h2>
        <p>메뉴별 단계 안내와 자주 묻는 질문은 사용자 문서에 정리돼 있습니다.</p>
      </div>
      <div class="end-cta">
        <a :href="docsHref" class="btn btn-ghost">사용자 문서 보기</a>
        <a :href="LINKS.support" class="btn btn-primary">문의하기</a>
      </div>
    </div>
  </section>
</template>

<style scoped>
.f-hero {
  position: relative;
  padding: calc(var(--nav-h) + 64px) 0 70px;
  overflow: hidden;
}
.f-hero-inner {
  position: relative;
  z-index: 1;
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1.15fr);
  gap: 64px;
  align-items: center;
  padding: 56px 60px;
  border-radius: 32px;
  background: var(--glass);
  border: 1px solid var(--glass-border);
  backdrop-filter: blur(18px);
  -webkit-backdrop-filter: blur(18px);
  box-shadow: var(--shadow);
}
.f-hero-inner.kind-phone,
.f-hero-inner.kind-tablet {
  grid-template-columns: minmax(0, 1.3fr) minmax(0, 0.8fr);
}
.f-hero-inner.kind-tablet .f-hero-shot {
  width: 100%;
  max-width: 380px;
  justify-self: center;
}
.f-hero-inner.kind-phone .f-hero-shot {
  width: 100%;
  max-width: 290px;
  justify-self: center;
}
.f-hero-shot {
  min-width: 0;
}
/* 휴대폰 두 대: 앞 화면 + 뒤로 기울어진 화면 */
.f-hero-inner.kind-phone .f-hero-shot.duo {
  position: relative;
  max-width: 420px;
  padding: 10px 0 10px 110px;
}
.duo .back-shot {
  position: absolute;
  left: 0;
  top: 46px;
  width: 62%;
  transform: rotate(-8deg);
  opacity: 0.92;
  filter: saturate(0.95);
}
.duo .front-shot {
  position: relative;
  z-index: 1;
}
.f-hero h1 {
  margin-top: 18px;
  font-size: clamp(34px, 4.6vw, 54px);
  font-weight: 900;
}
.lead {
  margin-top: 18px;
  color: var(--text-2);
  font-size: 18px;
  max-width: 560px;
}
.cta {
  display: flex;
  gap: 12px;
  flex-wrap: wrap;
  margin-top: 28px;
}
.subnav {
  position: sticky;
  top: var(--nav-h);
  z-index: 20;
  background: var(--glass);
  backdrop-filter: blur(16px);
  border-block: 1px solid var(--glass-border);
}
.subnav-inner {
  display: flex;
  gap: 6px;
  overflow-x: auto;
  padding: 10px 0;
  scrollbar-width: none;
}
.subnav-inner::-webkit-scrollbar {
  display: none;
}
.subnav a {
  flex: none;
  padding: 7px 14px;
  border-radius: 999px;
  font-size: 14px;
  font-weight: 700;
  color: var(--text-2);
  background: var(--surface);
  border: 1px solid var(--border);
  transition: all 0.2s;
}
.subnav a:hover {
  color: var(--brand);
  border-color: var(--brand);
}
.end {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 24px;
  flex-wrap: wrap;
  padding: 36px 40px;
}
.end h2 {
  font-size: 24px;
}
.end p {
  margin: 8px 0 0;
  color: var(--text-2);
}
.end-cta {
  display: flex;
  gap: 10px;
}
@media (max-width: 1100px) {
  .f-hero-inner {
    padding: 44px 40px;
    gap: 40px;
  }
}
@media (max-width: 900px) {
  .f-hero-inner,
  .f-hero-inner.kind-phone,
  .f-hero-inner.kind-tablet {
    grid-template-columns: 1fr;
    gap: 32px;
  }
  .f-hero-inner.kind-phone .f-hero-shot {
    max-width: 260px;
  }
  .f-hero-inner.kind-phone .f-hero-shot.duo {
    max-width: 340px;
    padding-left: 80px;
  }
}
@media (max-width: 560px) {
  .f-hero {
    padding-top: calc(var(--nav-h) + 28px);
  }
  .f-hero-inner {
    padding: 28px 22px;
    border-radius: 24px;
  }
  .lead {
    font-size: 16px;
  }
  .cta .btn {
    flex: 1;
  }
  .end {
    padding: 26px 22px;
  }
}
</style>

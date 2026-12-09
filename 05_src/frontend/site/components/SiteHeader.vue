<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from 'vue'
import { Menu, X } from '@lucide/vue'
import { LINKS } from '../lib/site'

const props = defineProps<{ page: string }>()
const scrolled = ref(false)
const open = ref(false)

const nav = [
  { key: 'home', label: '서비스 소개', href: LINKS.home },
  { key: 'director', label: '원장용', href: LINKS.director },
  { key: 'parent', label: '학부모 앱', href: LINKS.parent },
  { key: 'attendance', label: '출결', href: LINKS.attendance },
  { key: 'pricing', label: '요금·구독', href: LINKS.pricing },
  { key: 'docs', label: '문서', href: LINKS.docs },
  { key: 'support', label: '고객지원', href: LINKS.support },
]

function onScroll() {
  scrolled.value = window.scrollY > 8
}
onMounted(() => {
  onScroll()
  window.addEventListener('scroll', onScroll, { passive: true })
})
onBeforeUnmount(() => window.removeEventListener('scroll', onScroll))
const active = (k: string) => props.page === k
</script>

<template>
  <header class="nav" :class="{ scrolled, open }">
    <div class="container nav-inner">
      <a :href="LINKS.home" class="brand" aria-label="Sigma 홈">
        <span class="logo">Σ</span>
        <span class="name">Sigma<small>학원관리</small></span>
      </a>
      <nav class="links" aria-label="주 메뉴">
        <a v-for="n in nav" :key="n.key" :href="n.href" :class="{ on: active(n.key) }">{{ n.label }}</a>
      </nav>
      <div class="cta">
        <a :href="LINKS.login" class="btn btn-sm btn-ghost">로그인</a>
        <a :href="LINKS.signup" class="btn btn-sm btn-primary">무료 체험 시작</a>
      </div>
      <button class="burger" type="button" :aria-expanded="open" aria-label="메뉴 열기" @click="open = !open">
        <X v-if="open" :size="22" />
        <Menu v-else :size="22" />
      </button>
    </div>
    <div v-if="open" class="mobile">
      <a v-for="n in nav" :key="n.key" :href="n.href" :class="{ on: active(n.key) }" @click="open = false">{{ n.label }}</a>
      <div class="mobile-cta">
        <a :href="LINKS.login" class="btn btn-ghost">로그인</a>
        <a :href="LINKS.signup" class="btn btn-primary">무료 체험 시작</a>
      </div>
    </div>
  </header>
</template>

<style scoped>
.nav {
  position: fixed;
  inset: 0 0 auto;
  z-index: 50;
  height: var(--nav-h);
  transition:
    background 0.3s,
    box-shadow 0.3s,
    border-color 0.3s;
  border-bottom: 1px solid transparent;
}
.nav.scrolled,
.nav.open {
  background: var(--glass);
  backdrop-filter: saturate(180%) blur(18px);
  -webkit-backdrop-filter: saturate(180%) blur(18px);
  border-color: var(--glass-border);
  box-shadow: 0 10px 30px -24px rgba(20, 20, 80, 0.5);
}
.nav-inner {
  height: 100%;
  display: flex;
  align-items: center;
  gap: 28px;
}
.brand {
  display: flex;
  align-items: center;
  gap: 10px;
  font-weight: 800;
}
.logo {
  display: grid;
  place-items: center;
  width: 36px;
  height: 36px;
  border-radius: 11px;
  color: #fff;
  font-size: 20px;
  background: var(--grad);
  box-shadow: 0 8px 20px -8px rgba(100, 87, 249, 0.8);
}
.name {
  display: flex;
  flex-direction: column;
  line-height: 1.05;
  font-size: 18px;
}
.name small {
  font-size: 11px;
  font-weight: 600;
  color: var(--muted);
}
.links {
  display: flex;
  gap: 4px;
  flex: 1;
}
.links a {
  padding: 8px 12px;
  border-radius: 10px;
  color: var(--text-2);
  font-size: 15px;
  font-weight: 600;
  transition:
    color 0.2s,
    background 0.2s;
}
.links a:hover {
  color: var(--text);
  background: color-mix(in srgb, var(--text) 6%, transparent);
}
.links a.on {
  color: var(--brand);
}
.cta {
  display: flex;
  gap: 8px;
}
.burger {
  display: none;
  margin-left: auto;
  width: 42px;
  height: 42px;
  border: 1px solid var(--border);
  border-radius: 12px;
  background: var(--surface);
  cursor: pointer;
  place-items: center;
}
.mobile {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 10px 20px 20px;
  background: var(--glass);
  backdrop-filter: blur(18px);
  border-bottom: 1px solid var(--glass-border);
}
.mobile a:not(.btn) {
  padding: 12px 6px;
  font-weight: 700;
  border-bottom: 1px solid var(--border);
}
.mobile a.on {
  color: var(--brand);
}
.mobile-cta {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
  margin-top: 14px;
}
@media (max-width: 1080px) {
  .links,
  .cta {
    display: none;
  }
  .burger {
    display: grid;
  }
}
</style>

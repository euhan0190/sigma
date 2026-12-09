/**
 * 메인 홈페이지 진입점. 각 html 의 <div id="site" data-page="…"> 값으로 페이지를 고른다.
 */
import { createApp, defineAsyncComponent, h } from 'vue'
import './styles/site.css'
import { reveal } from './lib/reveal'
import SiteLayout from './components/SiteLayout.vue'

const pages = {
  home: () => import('./pages/HomePage.vue'),
  director: () => import('./pages/DirectorPage.vue'),
  parent: () => import('./pages/ParentPage.vue'),
  attendance: () => import('./pages/AttendancePage.vue'),
  pricing: () => import('./pages/PricingPage.vue'),
  support: () => import('./pages/SupportPage.vue'),
  docs: () => import('./pages/DocsPage.vue'),
} as const

const el = document.getElementById('site')!
const key = (el.dataset.page ?? 'home') as keyof typeof pages
const Page = defineAsyncComponent(pages[key] ?? pages.home)

createApp({ render: () => h(SiteLayout, { page: key }, { default: () => h(Page) }) })
  .directive('reveal', reveal)
  .mount(el)

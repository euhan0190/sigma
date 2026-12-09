import { defineStore } from 'pinia'
import { computed, ref, watch } from 'vue'
import { academyMenu } from '@/router/menus'
import { ACCENTS, FONT_PX, RADIUS_PX, applyMenu, getUiSettings, normalize, rgba, shade, type UiSettings } from '@/api/uiSettings'
import { useAppStore } from './app'

/** 직원이 이 기기에서 주/야를 직접 고른 적이 있는지 (없으면 학원 기본 모드를 따른다) */
function userChoseTheme() {
  try {
    return localStorage.getItem('sigma.theme.backoffice') != null || localStorage.getItem('sigma.theme') != null
  } catch {
    return false
  }
}

/**
 * 학원 UI 설정 (학원 설정 > UI 관리). 학원 백오피스 화면(AcademyLayout)에서만 적용한다.
 *  - saved: 서버에 저장된 값, draft: UI 관리 화면에서 고치는 중인 값 (저장 전 미리보기)
 *  - 색·모서리·밀도·애니메이션·글자 크기는 <html data-ui="academy"> 아래 CSS 변수로, Naive UI 색은 App.vue 테마로 적용
 */
export const useUiStore = defineStore('ui', () => {
  const app = useAppStore()
  const saved = ref<UiSettings>(normalize(null))
  const configured = ref(false)
  const draft = ref<UiSettings | null>(null)
  const active = ref(false)
  const current = computed(() => draft.value ?? saved.value)
  const menu = computed(() => applyMenu(academyMenu, current.value))
  const chose = userChoseTheme()

  async function load() {
    try {
      const r = await getUiSettings()
      saved.value = r.settings
      configured.value = r.configured
    } catch {
      // 설정을 못 불러오면 기본 UI로 보여 준다
    }
  }
  function setSaved(s: UiSettings, isConfigured = true) {
    saved.value = normalize(s)
    configured.value = isConfigured
    draft.value = null
  }

  // 학원 기본 주/야: 직원이 직접 고른 적이 없을 때만 (저장하지 않아 학원이 기본을 바꾸면 따라간다)
  watch(
    () => [active.value, current.value.defaultMode] as const,
    ([on, mode]) => {
      if (on && !chose && mode !== 'USER') app.applyDefaultTheme('backoffice', mode === 'DARK' ? 'dark' : 'light')
    },
    { immediate: true },
  )

  // CSS 적용
  let style: HTMLStyleElement | null = null
  watch(
    () => [active.value, current.value] as const,
    ([on, s]) => {
      const root = document.documentElement
      if (!on) {
        delete root.dataset.ui
        style?.remove()
        style = null
        return
      }
      root.dataset.ui = 'academy'
      root.dataset.density = s.density.toLowerCase()
      root.dataset.motion = s.animations ? 'on' : 'off'
      if (!style) {
        style = document.createElement('style')
        style.id = 'sigma-ui'
        document.head.appendChild(style)
      }
      style.textContent = css(s)
    },
    { immediate: true, deep: true },
  )

  return { saved, configured, draft, active, current, menu, load, setSaved }
})

function css(s: UiSettings): string {
  const a = ACCENTS[s.accent]
  const [, card] = RADIUS_PX[s.radius]
  const tokens = (brand: string, brand2: string, glowAlpha: number) => `
    --brand: ${brand};
    --brand-2: ${brand2};
    --brand-grad: linear-gradient(135deg, ${shade(brand, 0.12)} 0%, ${brand} 50%, ${brand2} 100%);
    --glow: 0 0 0 1px ${rgba(brand, 0.22)}, 0 10px 34px -12px ${rgba(brand, glowAlpha)};`
  return `
:root[data-ui='academy'], :root[data-ui='academy'][data-theme='dark'] {${tokens(a.dark, a.dark2, 0.45)}
  --ui-font: ${FONT_PX[s.fontSize]}px;
}
:root[data-ui='academy'][data-theme='light'] {${tokens(a.light, a.light2, 0.35)}}
:root[data-ui='academy'] .card { border-radius: ${card}px; }
`
}

import { defineStore } from 'pinia'
import { computed, ref, watch } from 'vue'
import type { Mode } from '@/theme/palette'
import type { Me } from '@/api/auth'

function stored<T extends string>(key: string, fallback: T): T {
  try {
    return (localStorage.getItem(key) as T | null) ?? fallback
  } catch {
    return fallback
  }
}

function save(key: string, value: string | null) {
  try {
    if (value === null) localStorage.removeItem(key)
    else localStorage.setItem(key, value)
  } catch {
    /* 저장소를 쓸 수 없는 환경(사생활 보호 모드 등)에서는 무시 */
  }
}

export type Area = 'academy' | 'portal' | 'platform'

/**
 * 주/야(라이트·다크) 설정 영역. 화면마다 쓰는 환경이 달라 따로 저장한다 (이 기기의 브라우저에 저장).
 *  - backoffice: 학원 백오피스·운영 콘솔·로그인 (PC)
 *  - portal: 학부모 포털 (보호자 휴대폰)
 *  - checkin: 출결 등록 앱 (학원 입구 태블릿)
 */
export type ThemeArea = 'backoffice' | 'portal' | 'checkin'
export const THEME_AREA_LABEL: Record<ThemeArea, string> = { backoffice: '학원 백오피스', portal: '학부모 포털 (모바일)', checkin: '출결 등록 (모바일)' }

/** 화면 주소로 테마 영역을 정한다 */
export function themeAreaOf(path: string): ThemeArea {
  if (path.startsWith('/portal')) return 'portal'
  if (path.startsWith('/checkin')) return 'checkin'
  return 'backoffice'
}

export const useAppStore = defineStore('app', () => {
  // 기본은 밝은 화면(라이트). 예전 공통 설정(sigma.theme)이 저장돼 있으면 백오피스·출결 앱의 처음 값으로 쓴다
  const legacy = stored<Mode>('sigma.theme', 'light')
  const themes = ref<Record<ThemeArea, Mode>>({
    backoffice: stored<Mode>('sigma.theme.backoffice', legacy),
    portal: stored<Mode>('sigma.theme.portal', 'light'),
    checkin: stored<Mode>('sigma.theme.checkin', legacy),
  })
  /** 지금 보고 있는 화면의 테마 영역 (라우터가 바꾼다) */
  const themeArea = ref<ThemeArea>(themeAreaOf(location.hash.replace(/^#/, '') || '/'))
  const theme = computed<Mode>({
    get: () => themes.value[themeArea.value],
    set: (value) => (themes.value[themeArea.value] = value),
  })
  const collapsed = ref(stored<string>('sigma.sidebar', 'open') === 'collapsed')
  const session = ref<{ name: string; role: string; area: Area } | null>(
    (() => {
      try {
        const raw = sessionStorage.getItem('sigma.session')
        return raw ? JSON.parse(raw) : null
      } catch {
        return null
      }
    })(),
  )

  watch(
    theme,
    (value) => {
      document.documentElement.dataset.theme = value
      document.querySelector('meta[name="theme-color"]')?.setAttribute('content', value === 'dark' ? '#0b1020' : '#f3f5fb')
    },
    { immediate: true },
  )
  // 학원 기본 모드(UI 관리)는 저장하지 않고 적용만 한다 — 직원이 직접 바꾸면 그때 저장
  let silent = false
  watch(
    themes,
    (value) => {
      if (silent) {
        silent = false
        return
      }
      ;(Object.keys(value) as ThemeArea[]).forEach((a) => save(`sigma.theme.${a}`, value[a]))
    },
    { deep: true },
  )

  function setThemeArea(area: ThemeArea) {
    themeArea.value = area
  }
  /** 학원이 정한 기본 주/야 (이 기기에 저장하지 않음) */
  function applyDefaultTheme(area: ThemeArea, value: Mode) {
    if (themes.value[area] === value) return
    silent = true
    themes.value[area] = value
  }
  /** 영역별로 주/야를 정한다 (설정 화면에서 다른 영역 값을 바꿀 때) */
  function setTheme(area: ThemeArea, value: Mode) {
    themes.value[area] = value
  }
  watch(collapsed, (value) => save('sigma.sidebar', value ? 'collapsed' : 'open'))

  /** 실제 인증 사용 시 서버에서 받은 내 정보 (/auth/me) */
  const me = ref<Me | null>(null)

  function applyMe(value: Me) {
    me.value = value
    const role = value.member?.roleCode ?? ''
    const area: Area = value.operatorRole ? 'platform' : role === 'GUARDIAN' || role === 'STUDENT' ? 'portal' : 'academy'
    login(value.member?.displayName ?? value.name, value.operatorRole ?? role, area)
  }

  function can(permission: string) {
    return !me.value || me.value.permissions.includes(permission)
  }

  /** 지금 화면 영역의 주/야만 바꾼다 */
  function toggleTheme() {
    theme.value = theme.value === 'dark' ? 'light' : 'dark'
  }

  function login(name: string, role: string, area: Area) {
    session.value = { name, role, area }
    try {
      sessionStorage.setItem('sigma.session', JSON.stringify(session.value))
    } catch {
      /* 무시 */
    }
  }

  function logout() {
    session.value = null
    me.value = null
    try {
      sessionStorage.removeItem('sigma.session')
    } catch {
      /* 무시 */
    }
  }

  return { theme, themes, themeArea, setThemeArea, setTheme, applyDefaultTheme, collapsed, session, me, isDark: computed(() => theme.value === 'dark'), toggleTheme, login, logout, applyMe, can }
})

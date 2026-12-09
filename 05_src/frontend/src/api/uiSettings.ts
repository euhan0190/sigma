/**
 * 학원 설정 > UI 관리 — 메뉴 배치·표시·순서·이름, 색상 테마, 글자 크기·밀도·모서리·애니메이션, 시작 화면.
 * 학원 단위로 저장해 직원 모두에게 같게 적용한다. 백엔드: com.sigma.settings.UiSettingsController (/academy/settings/ui)
 */
import { del, get, isReal, put, respond } from './client'
import type { MenuNode } from '@/router/menus'

export type MenuLayout = 'SIDE' | 'TOP' | 'MIXED'
export type Accent = 'INDIGO' | 'BLUE' | 'TEAL' | 'GREEN' | 'ORANGE' | 'ROSE' | 'PURPLE' | 'SLATE'
export type DefaultMode = 'USER' | 'LIGHT' | 'DARK'
export type FontSize = 'S' | 'M' | 'L'
export type Density = 'COMFORTABLE' | 'COMPACT'
export type Radius = 'ROUND' | 'SOFT' | 'SQUARE'

export interface UiSettings {
  layout: MenuLayout
  accent: Accent
  /** USER: 직원마다 고른 주/야 모드 (처음엔 다크) / LIGHT·DARK: 직원이 따로 고르지 않았을 때의 기본 */
  defaultMode: DefaultMode
  fontSize: FontSize
  density: Density
  radius: Radius
  animations: boolean
  /** 숨길 메뉴 ID (상위를 숨기면 하위도 숨김). 화면 권한과는 무관 — 메뉴에서만 감춘다 */
  hiddenMenus: string[]
  /** 상위 메뉴 순서 (빠진 메뉴는 원래 순서대로 뒤에) */
  menuOrder: string[]
  /** 메뉴 ID → 바꾼 이름 */
  menuLabels: Record<string, string>
  /** 로그인 후 첫 화면 */
  startPage: string
}

export const DEFAULT_UI: UiSettings = {
  layout: 'SIDE',
  accent: 'INDIGO',
  defaultMode: 'USER',
  fontSize: 'M',
  density: 'COMFORTABLE',
  radius: 'ROUND',
  animations: true,
  hiddenMenus: [],
  menuOrder: [],
  menuLabels: {},
  startPage: '/dashboard',
}

/** 숨길 수 없는 메뉴 (설정으로 돌아올 길이 없어지므로) */
export const LOCKED_MENUS = ['M-AC-11', 'M-AC-11-5']

export const LAYOUT_LABEL: Record<MenuLayout, { label: string; desc: string }> = {
  SIDE: { label: '좌측 메뉴', desc: '왼쪽에 전체 메뉴를 펼쳐 둡니다. 메뉴가 많을 때 찾기 쉽습니다.' },
  TOP: { label: '상단 메뉴', desc: '위쪽 가로 메뉴에서 하위 메뉴를 펼칩니다. 본문을 넓게 씁니다.' },
  MIXED: { label: '상단 + 좌측', desc: '위쪽에서 큰 메뉴를 고르고, 왼쪽에 그 하위 메뉴만 보여 줍니다.' },
}

/** 색상 테마: 라이트·다크 각각의 대표색(brand)과 보조색(brand2) */
export const ACCENTS: Record<Accent, { label: string; light: string; dark: string; light2: string; dark2: string }> = {
  INDIGO: { label: '인디고 (기본)', light: '#5b52e6', dark: '#7c74ff', light2: '#0891b2', dark2: '#22d3ee' },
  BLUE: { label: '블루', light: '#2563eb', dark: '#3b82f6', light2: '#0ea5e9', dark2: '#38bdf8' },
  TEAL: { label: '틸', light: '#0f766e', dark: '#14b8a6', light2: '#0284c7', dark2: '#38bdf8' },
  GREEN: { label: '그린', light: '#15803d', dark: '#22c55e', light2: '#0d9488', dark2: '#2dd4bf' },
  ORANGE: { label: '오렌지', light: '#c2410c', dark: '#f97316', light2: '#d97706', dark2: '#fbbf24' },
  ROSE: { label: '로즈', light: '#be123c', dark: '#f43f5e', light2: '#9333ea', dark2: '#c084fc' },
  PURPLE: { label: '퍼플', light: '#7e22ce', dark: '#a855f7', light2: '#db2777', dark2: '#f472b6' },
  SLATE: { label: '슬레이트', light: '#334155', dark: '#64748b', light2: '#0f766e', dark2: '#5eead4' },
}

export const FONT_SIZE_LABEL: Record<FontSize, string> = { S: '작게', M: '보통', L: '크게' }
/** 글자 크기: 기본 본문 px (표·입력·버튼은 Naive UI 글자 크기를 같은 비율로) */
export const FONT_PX: Record<FontSize, number> = { S: 13, M: 14, L: 15.5 }
export const DENSITY_LABEL: Record<Density, string> = { COMFORTABLE: '여유 있게', COMPACT: '촘촘하게' }
export const RADIUS_LABEL: Record<Radius, string> = { ROUND: '둥글게', SOFT: '살짝 둥글게', SQUARE: '각지게' }
/** 모서리: [버튼·입력, 카드] px */
export const RADIUS_PX: Record<Radius, [number, number]> = { ROUND: [10, 18], SOFT: [6, 12], SQUARE: [3, 6] }
export const DEFAULT_MODE_LABEL: Record<DefaultMode, string> = { USER: '직원마다 선택', LIGHT: '라이트', DARK: '다크' }

/** 저장된 값에 빠진 항목은 기본값으로 채운다 (나중에 항목을 더해도 예전 설정이 깨지지 않게) */
export function normalize(s: Partial<UiSettings> | null | undefined): UiSettings {
  return { ...DEFAULT_UI, ...(s ?? {}), menuLabels: { ...(s?.menuLabels ?? {}) }, hiddenMenus: [...(s?.hiddenMenus ?? [])], menuOrder: [...(s?.menuOrder ?? [])] }
}

const REAL = isReal('settings')
const MOCK_KEY = 'sigma.ui.mock'

export async function getUiSettings(): Promise<{ configured: boolean; settings: UiSettings }> {
  if (REAL) {
    const r = await get<{ configured: boolean; settings: UiSettings | null }>('/academy/settings/ui')
    return { configured: r.configured, settings: normalize(r.settings) }
  }
  let saved: UiSettings | null = null
  try {
    const raw = localStorage.getItem(MOCK_KEY)
    saved = raw ? JSON.parse(raw) : null
  } catch {
    saved = null
  }
  return respond({ configured: !!saved, settings: normalize(saved) }, 60)
}

export async function saveUiSettings(s: UiSettings): Promise<UiSettings> {
  if (REAL) return normalize((await put<{ configured: boolean; settings: UiSettings }>('/academy/settings/ui', s)).settings)
  try {
    localStorage.setItem(MOCK_KEY, JSON.stringify(s))
  } catch {
    /* 미리보기 모드에서는 저장하지 못해도 화면에는 적용된다 */
  }
  return respond(normalize(s), 120)
}

export async function resetUiSettings(): Promise<void> {
  if (REAL) return del<void>('/academy/settings/ui')
  try {
    localStorage.removeItem(MOCK_KEY)
  } catch {
    /* 무시 */
  }
  return respond(undefined, 60)
}

/** 메뉴에 UI 설정 적용: 상위 순서 → 숨김 → 이름 */
export function applyMenu(menu: MenuNode[], s: UiSettings): MenuNode[] {
  const hidden = new Set(s.hiddenMenus.filter((id) => !LOCKED_MENUS.includes(id)))
  const rank = (id: string) => {
    const i = s.menuOrder.indexOf(id)
    return i < 0 ? s.menuOrder.length + menu.findIndex((n) => n.id === id) : i
  }
  const label = (n: MenuNode) => s.menuLabels[n.id]?.trim() || n.label
  return [...menu]
    .sort((a, b) => rank(a.id) - rank(b.id))
    .filter((n) => !hidden.has(n.id))
    .map((n) => ({ ...n, label: label(n), children: n.children?.filter((c) => !hidden.has(c.id)).map((c) => ({ ...c, label: label(c) })) }))
    .filter((n) => n.to || n.children?.length)
}

/** '#rrggbb'를 흰색(amount>0)이나 검정(amount<0) 쪽으로 섞는다 */
export function shade(hex: string, amount: number): string {
  const n = parseInt(hex.slice(1), 16)
  const target = amount > 0 ? 255 : 0
  const a = Math.abs(amount)
  const ch = (v: number) => Math.round(v + (target - v) * a)
  const r = ch((n >> 16) & 255)
  const g = ch((n >> 8) & 255)
  const b = ch(n & 255)
  return `#${((1 << 24) | (r << 16) | (g << 8) | b).toString(16).slice(1)}`
}

export function rgba(hex: string, alpha: number): string {
  const n = parseInt(hex.slice(1), 16)
  return `rgba(${(n >> 16) & 255}, ${(n >> 8) & 255}, ${n & 255}, ${alpha})`
}

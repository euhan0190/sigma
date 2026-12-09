/**
 * 대시보드 바로가기 (학원 설정 > 대시보드 바로가기).
 * 백엔드: DashboardShortcutController — 학원별로 바로가기 코드·순서·표시 이름만 저장한다.
 * 바로가기 종류(코드 → 이동 화면·아이콘)는 이 파일의 카탈로그가 정한다. 코드는 메뉴 ID(01_menu-structure.md)를 그대로 쓴다.
 */
import type { Component } from 'vue'
import { DoorOpen, UserPlus } from '@lucide/vue'
import { del, get, isReal, put, respond } from './client'
import { academyMenu } from '@/router/menus'

const REAL = isReal('dashboard')

export interface ShortcutDef {
  code: string
  label: string
  to: string | { path: string; query?: Record<string, string> }
  icon: Component
  group: string
  description?: string
}

/** 메뉴로 갈 수 없는 '작업' 바로가기 */
const ACTIONS: ShortcutDef[] = [
  { code: 'STUDENT_NEW', label: '학생 등록', to: { path: '/students', query: { new: '1' } }, icon: UserPlus, group: '자주 하는 작업', description: '학생 등록 창을 바로 엽니다' },
  { code: 'CHECKIN_APP', label: '출결 등록 앱', to: '/checkin', icon: DoorOpen, group: '자주 하는 작업', description: '키패드 등하원 화면 (태블릿용)' },
]

/** 메뉴 이름이 길어 바로가기에서는 짧게 부르는 것 */
const SHORT_LABEL: Record<string, string> = { 'M-AC-08-1': '메시지 발송', 'M-AC-11-1': '학원 설정' }

function menuShortcuts(): ShortcutDef[] {
  const list: ShortcutDef[] = []
  for (const node of academyMenu) {
    if (node.to && node.to !== '/dashboard') list.push({ code: node.id, label: SHORT_LABEL[node.id] ?? node.label, to: node.to, icon: node.icon!, group: '메뉴' })
    for (const child of node.children ?? []) {
      if (child.to) list.push({ code: child.id, label: SHORT_LABEL[child.id] ?? child.label, to: child.to, icon: child.icon ?? node.icon!, group: node.label })
    }
  }
  return list
}

export const SHORTCUT_CATALOG: ShortcutDef[] = [...ACTIONS, ...menuShortcuts()]
export const MAX_SHORTCUTS = 12

/** 학원이 설정하지 않았을 때 보여 주는 기본 바로가기 */
export const DEFAULT_SHORTCUTS = ['STUDENT_NEW', 'M-AC-05-1', 'M-AC-07-1', 'M-AC-08-1']

export interface SavedShortcut {
  code: string
  /** null = 카탈로그 기본 이름 */
  label: string | null
}

export interface ShortcutSetting {
  /** false면 한 번도 설정하지 않은 학원 (기본 바로가기 사용) */
  configured: boolean
  shortcuts: SavedShortcut[]
}

export interface ResolvedShortcut extends ShortcutDef {
  /** 학원이 바꾼 표시 이름 (없으면 null) */
  customLabel: string | null
}

/** 없어진 메뉴 코드 → 대신 열 메뉴 (월 일괄 청구·개별 청구는 교육비 청구의 탭으로 합쳤다) */
const ALIAS: Record<string, string> = { 'M-AC-07-2': 'M-AC-07-1', 'M-AC-07-6': 'M-AC-07-1' }
const defOf = (code: string) => {
  const def = SHORTCUT_CATALOG.find((d) => d.code === code)
  if (def || !ALIAS[code]) return def
  const to = code === 'M-AC-07-2' ? '/billing/batch' : '/billing/individual'
  const base = SHORTCUT_CATALOG.find((d) => d.code === ALIAS[code])
  return base ? { ...base, code, label: code === 'M-AC-07-2' ? '월 일괄 청구' : '개별 청구', to } : undefined
}

/** 저장된 설정을 화면에 그릴 바로가기로 바꾼다. 카탈로그에 없는 코드(없어진 메뉴)는 뺀다. */
export function resolveShortcuts(setting: ShortcutSetting): ResolvedShortcut[] {
  const saved = setting.configured ? setting.shortcuts : DEFAULT_SHORTCUTS.map((code) => ({ code, label: null }))
  return saved.flatMap((s) => {
    const def = defOf(s.code)
    return def ? [{ ...def, label: s.label || def.label, customLabel: s.label }] : []
  })
}

// 예시 데이터: 새로고침하면 기본값으로 돌아간다
let mockSetting: ShortcutSetting = { configured: false, shortcuts: [] }

export function getDashboardShortcuts(): Promise<ShortcutSetting> {
  if (REAL) return get<ShortcutSetting>('/academy/dashboard/shortcuts')
  return respond(mockSetting, 60)
}

export function saveDashboardShortcuts(shortcuts: SavedShortcut[]): Promise<ShortcutSetting> {
  const body = shortcuts.map((s) => ({ code: s.code, label: s.label?.trim() || null }))
  if (REAL) return put<ShortcutSetting>('/academy/settings/dashboard-shortcuts', { shortcuts: body })
  if (body.length > MAX_SHORTCUTS) return Promise.reject(new Error(`바로가기는 ${MAX_SHORTCUTS}개까지 등록할 수 있습니다.`))
  mockSetting = { configured: true, shortcuts: body }
  return respond(mockSetting, 150)
}

/** 기본 바로가기로 되돌린다 */
export function resetDashboardShortcuts(): Promise<void> {
  if (REAL) return del('/academy/settings/dashboard-shortcuts')
  mockSetting = { configured: false, shortcuts: [] }
  return respond(undefined, 100)
}

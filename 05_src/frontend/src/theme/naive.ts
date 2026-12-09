import type { GlobalThemeOverrides } from 'naive-ui'
import type { Mode } from './palette'
import { ACCENTS, FONT_PX, RADIUS_PX, rgba, shade, type UiSettings } from '@/api/uiSettings'

const shared: GlobalThemeOverrides = {
  common: {
    fontFamily:
      "'Pretendard Variable', Pretendard, system-ui, -apple-system, 'Segoe UI', 'Malgun Gothic', sans-serif",
    borderRadius: '10px',
    borderRadiusSmall: '8px',
  },
  DataTable: { thPaddingMedium: '12px 14px', tdPaddingMedium: '12px 14px' },
  Card: { borderRadius: '18px' },
  Drawer: { bodyPadding: '20px 24px' },
}

export function naiveOverrides(mode: Mode): GlobalThemeOverrides {
  if (mode === 'dark') {
    return {
      ...shared,
      common: {
        ...shared.common,
        primaryColor: '#7c74ff',
        primaryColorHover: '#958fff',
        primaryColorPressed: '#6259e8',
        primaryColorSuppl: '#7c74ff',
        infoColor: '#3987e5',
        successColor: '#16b364',
        warningColor: '#fab219',
        errorColor: '#e5484d',
        bodyColor: '#0b1020',
        cardColor: '#121a2e',
        modalColor: '#141c31',
        popoverColor: '#18223a',
        tableColor: 'transparent',
        tableHeaderColor: 'rgba(255,255,255,0.03)',
        inputColor: 'rgba(255,255,255,0.04)',
        borderColor: 'rgba(255,255,255,0.10)',
        dividerColor: 'rgba(255,255,255,0.08)',
        textColor1: '#eef1f8',
        textColor2: '#c9cfdf',
        textColor3: '#7f88a3',
      },
      DataTable: { ...shared.DataTable, tdColor: 'transparent', thColor: 'rgba(255,255,255,0.03)', tdColorHover: 'rgba(124,116,255,0.06)', borderColor: 'rgba(255,255,255,0.06)' },
      Button: {
        textColorPrimary: '#ffffff',
        textColorHoverPrimary: '#ffffff',
        textColorPressedPrimary: '#ffffff',
        textColorFocusPrimary: '#ffffff',
        textColorDisabledPrimary: '#ffffff',
      },
      Menu: {
        itemColorActive: 'rgba(124,116,255,0.16)',
        itemColorActiveHover: 'rgba(124,116,255,0.22)',
        itemTextColorActive: '#c7c3ff',
        itemIconColorActive: '#a9a3ff',
        itemTextColorChildActive: '#c7c3ff',
        itemIconColorChildActive: '#a9a3ff',
        itemColorActiveCollapsed: 'rgba(124,116,255,0.16)',
        itemTextColorActiveHover: '#d6d3ff',
        itemIconColorActiveHover: '#c7c3ff',
      },
    }
  }
  return {
    ...shared,
    common: {
      ...shared.common,
      primaryColor: '#5b52e6',
      primaryColorHover: '#7068f0',
      primaryColorPressed: '#4a41d1',
      primaryColorSuppl: '#5b52e6',
      infoColor: '#2a78d6',
      successColor: '#0f9d58',
      warningColor: '#e09200',
      errorColor: '#d03b3b',
      bodyColor: '#f3f5fb',
      tableColor: 'transparent',
    },
    DataTable: { ...shared.DataTable, tdColor: 'transparent', thColor: '#f6f7fb', tdColorHover: 'rgba(91,82,230,0.04)' },
    Menu: {
      itemColorActive: 'rgba(91,82,230,0.10)',
      itemColorActiveHover: 'rgba(91,82,230,0.14)',
      itemTextColorActive: '#4a41d1',
      itemIconColorActive: '#5b52e6',
      itemTextColorChildActive: '#4a41d1',
      itemIconColorChildActive: '#5b52e6',
    },
  }
}

/** 학원 설정 > UI 관리: 색상 테마·모서리·밀도를 Naive UI 테마에 덧입힌다 (학원 백오피스에서만) */
export function withUi(base: GlobalThemeOverrides, mode: Mode, ui: UiSettings | null): GlobalThemeOverrides {
  if (!ui) return base
  const a = ACCENTS[ui.accent]
  const brand = mode === 'dark' ? a.dark : a.light
  const [r, card] = RADIUS_PX[ui.radius]
  const compact = ui.density === 'COMPACT'
  const f = FONT_PX[ui.fontSize]
  const px = (n: number) => `${Math.round(n * (f / 14) * 10) / 10}px`
  return {
    ...base,
    common: {
      ...base.common,
      primaryColor: brand,
      primaryColorHover: shade(brand, 0.15),
      primaryColorPressed: shade(brand, -0.12),
      primaryColorSuppl: brand,
      borderRadius: `${r}px`,
      borderRadiusSmall: `${Math.max(2, r - 2)}px`,
      fontSize: px(14),
      fontSizeMini: px(12),
      fontSizeTiny: px(12),
      fontSizeSmall: px(14),
      fontSizeMedium: px(14),
      fontSizeLarge: px(15),
      fontSizeHuge: px(16),
      ...(compact ? { heightMedium: '30px', heightLarge: '36px' } : {}),
    },
    Card: { ...base.Card, borderRadius: `${card}px`, ...(compact ? { paddingMedium: '14px 16px' } : {}) },
    DataTable: {
      ...base.DataTable,
      tdColorHover: rgba(brand, mode === 'dark' ? 0.06 : 0.04),
      ...(compact ? { thPaddingMedium: '8px 12px', tdPaddingMedium: '7px 12px' } : {}),
    },
    Menu: {
      ...base.Menu,
      itemColorActive: rgba(brand, mode === 'dark' ? 0.16 : 0.1),
      itemColorActiveHover: rgba(brand, mode === 'dark' ? 0.22 : 0.14),
      itemColorActiveCollapsed: rgba(brand, mode === 'dark' ? 0.16 : 0.1),
      itemTextColorActive: mode === 'dark' ? shade(brand, 0.45) : shade(brand, -0.1),
      itemIconColorActive: mode === 'dark' ? shade(brand, 0.3) : brand,
      itemTextColorChildActive: mode === 'dark' ? shade(brand, 0.45) : shade(brand, -0.1),
      itemIconColorChildActive: mode === 'dark' ? shade(brand, 0.3) : brand,
      itemTextColorActiveHover: mode === 'dark' ? shade(brand, 0.55) : shade(brand, -0.15),
      itemIconColorActiveHover: mode === 'dark' ? shade(brand, 0.45) : brand,
      itemTextColorActiveHorizontal: mode === 'dark' ? shade(brand, 0.45) : brand,
      itemIconColorActiveHorizontal: mode === 'dark' ? shade(brand, 0.45) : brand,
      itemTextColorChildActiveHorizontal: mode === 'dark' ? shade(brand, 0.45) : brand,
      itemTextColorActiveHoverHorizontal: mode === 'dark' ? shade(brand, 0.55) : brand,
      itemTextColorChildActiveHoverHorizontal: mode === 'dark' ? shade(brand, 0.55) : brand,
    },
  }
}

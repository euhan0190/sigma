/**
 * 차트 색. 데이터 시각화 기준 팔레트(범주형 8색)를 순서 고정으로 쓴다.
 * 2026-10-13 검증: 다크(#121a2e) 전 항목 통과, 라이트(#ffffff)는 3개 색이 대비 3:1 미만
 * → 모든 차트에 '표로 보기'를 둔다.
 *
 * 규칙
 *  - 시리즈 색은 엔티티에 고정한다(순위·필터에 따라 바뀌지 않음).
 *  - 상태(정상/주의/위험)는 status 색만 쓰고 아이콘·라벨을 함께 표시한다.
 */
export type Mode = 'dark' | 'light'

export const categorical: Record<Mode, string[]> = {
  dark: ['#3987e5', '#d95926', '#199e70', '#c98500', '#d55181', '#008300', '#9085e9', '#e66767'],
  light: ['#2a78d6', '#eb6834', '#1baf7a', '#eda100', '#e87ba4', '#008300', '#6250d6', '#e34948'],
}

/** 단일 색상 크기 표현(히트맵 등)용 파랑 램프. 0 → 연함, 6 → 진함 */
export const sequentialBlue = ['#cde2fb', '#9ec5f4', '#6da7ec', '#3987e5', '#256abf', '#184f95', '#0d366b']

export const status = {
  good: '#0ca30c',
  warning: '#fab219',
  serious: '#ec835a',
  critical: '#d03b3b',
  neutral: '#7f88a3',
}

export const chrome: Record<Mode, { text: string; muted: string; grid: string; surface: string }> = {
  dark: { text: '#b6bdd0', muted: '#7f88a3', grid: '#222c45', surface: '#121a2e' },
  light: { text: '#475069', muted: '#7c849b', grid: '#e7eaf2', surface: '#ffffff' },
}

import { computed } from 'vue'
import type { ApexOptions } from 'apexcharts'
import { useAppStore } from '@/stores/app'
import { categorical, chrome } from '@/theme/palette'

/**
 * 모든 차트의 공통 옵션. 얇은 선(2px), 연한 격자, 투명 배경, 테마별 글자색.
 * 시리즈 색은 범주형 팔레트에서 순서대로 고정 배정한다.
 */
export function useChartBase() {
  const app = useAppStore()
  const mode = computed(() => app.theme)
  const colors = computed(() => categorical[mode.value])
  const ink = computed(() => chrome[mode.value])

  function base(overrides: ApexOptions = {}): ApexOptions {
    const c = ink.value
    const merged: ApexOptions = {
      chart: {
        background: 'transparent',
        foreColor: c.muted,
        fontFamily: "'Pretendard Variable', Pretendard, system-ui, sans-serif",
        toolbar: { show: false },
        zoom: { enabled: false },
        animations: { enabled: true, speed: 700 },
        parentHeightOffset: 0,
        ...overrides.chart,
      },
      theme: { mode: mode.value },
      colors: overrides.colors ?? colors.value,
      grid: { borderColor: c.grid, strokeDashArray: 0, padding: { left: 6, right: 8 }, ...overrides.grid },
      dataLabels: { enabled: false, ...overrides.dataLabels },
      stroke: { width: 2, curve: 'smooth', ...overrides.stroke },
      legend: { position: 'top', horizontalAlign: 'left', fontSize: '12px', markers: { size: 5 }, itemMargin: { horizontal: 10 }, ...overrides.legend },
      tooltip: { theme: mode.value, style: { fontSize: '12px' }, ...overrides.tooltip },
      xaxis: { axisBorder: { color: c.grid }, axisTicks: { show: false }, ...overrides.xaxis },
      yaxis: overrides.yaxis ?? { labels: { style: { colors: c.muted } } },
    }
    return { ...overrides, ...merged }
  }

  return { base, colors, ink, mode }
}

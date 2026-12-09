/**
 * 차트 컴포넌트. 전체 빌드 대신 이 앱이 쓰는 차트 종류와 기능만 등록해 번들을 줄인다.
 * 새 차트 종류를 쓰면 여기에 import를 추가한다.
 */
import 'apexcharts/line'
import 'apexcharts/area'
import 'apexcharts/bar'
import 'apexcharts/donut'
import 'apexcharts/heatmap'
import 'apexcharts/features/legend'
import 'apexcharts/features/annotations'
import VueApexCharts from 'vue3-apexcharts/core'

export default VueApexCharts

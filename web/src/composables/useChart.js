import * as echarts from 'echarts/core'
import { BarChart, LineChart, HeatmapChart } from 'echarts/charts'
import {
  GridComponent,
  TooltipComponent,
  MarkLineComponent,
  VisualMapComponent
} from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'
import { onBeforeUnmount, onMounted, shallowRef } from 'vue'

echarts.use([
  BarChart,
  LineChart,
  HeatmapChart,
  GridComponent,
  TooltipComponent,
  MarkLineComponent,
  VisualMapComponent,
  CanvasRenderer
])

export function useChart(containerRef) {
  const chart = shallowRef(null)
  let resizeObserver = null

  function setOption(option) {
    if (chart.value && option) {
      chart.value.setOption(option, true)
    }
  }

  onMounted(() => {
    if (!containerRef.value) {
      return
    }
    chart.value = echarts.init(containerRef.value)
    if (typeof ResizeObserver !== 'undefined') {
      resizeObserver = new ResizeObserver(() => {
        if (chart.value) {
          chart.value.resize()
        }
      })
      resizeObserver.observe(containerRef.value)
    }
  })

  onBeforeUnmount(() => {
    if (resizeObserver) {
      resizeObserver.disconnect()
      resizeObserver = null
    }
    if (chart.value) {
      chart.value.dispose()
      chart.value = null
    }
  })

  return { chart, setOption }
}

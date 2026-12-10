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

export function useChart(containerRef, options) {
  const opts = options || {}
  const chart = shallowRef(null)
  let resizeObserver = null
  let pendingOption = null

  function ensureChart() {
    if (chart.value || !containerRef.value) {
      return chart.value
    }
    const instance = echarts.init(containerRef.value)
    if (typeof opts.onClick === 'function') {
      instance.on('click', opts.onClick)
    }
    chart.value = instance
    if (typeof ResizeObserver !== 'undefined') {
      resizeObserver = new ResizeObserver(() => {
        if (chart.value) {
          chart.value.resize()
        }
      })
      resizeObserver.observe(containerRef.value)
    }
    return instance
  }

  function setOption(option) {
    pendingOption = option || null
    const instance = ensureChart()
    if (instance && option) {
      instance.setOption(option, true)
    }
  }

  function resize() {
    if (chart.value) {
      chart.value.resize()
    }
  }

  onMounted(() => {
    const instance = ensureChart()
    if (instance && pendingOption) {
      instance.setOption(pendingOption, true)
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

  return { chart, setOption, resize }
}

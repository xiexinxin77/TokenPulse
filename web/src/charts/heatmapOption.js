import { formatCompactTokens, formatInteger, formatUsd } from '../utils/format'

export const DAY_LABELS_TOP_DOWN = ['周一', '周二', '周三', '周四', '周五', '周六', '周日']
const Y_AXIS_LABELS = ['周日', '周六', '周五', '周四', '周三', '周二', '周一']

function formatCellValue(value, metric) {
  if (metric === 'cost') {
    return formatUsd(value)
  }
  if (metric === 'requests') {
    return `${formatInteger(value)} 次`
  }
  return formatCompactTokens(value)
}

export function findHeatmapPeak(heatmapData) {
  const cells = heatmapData && Array.isArray(heatmapData.cells) ? heatmapData.cells : []
  let peak = null
  for (let i = 0; i < cells.length; i++) {
    const c = cells[i]
    const v = Number(c.value || 0)
    if (v > 0 && (!peak || v > peak.value)) {
      peak = {
        dayOfWeek: c.dayOfWeek,
        dayLabel: DAY_LABELS_TOP_DOWN[c.dayOfWeek - 1] || '',
        hour: c.hour,
        value: v
      }
    }
  }
  return peak
}

export function buildHeatmapOption(heatmapData, palette, metric) {
  const colors = palette || {}
  const h0 = colors.h0 || '#eff3f8'
  const h1 = colors.h1 || '#d2e3fc'
  const h2 = colors.h2 || '#8ab4f8'
  const h3 = colors.h3 || '#4285f4'
  const h4 = colors.h4 || '#1a73e8'
  const h5 = colors.h5 || '#1557b0'
  const surface = colors.surface || '#ffffff'
  const border = colors.border || '#e5e9f0'
  const text = colors.text || '#111827'
  const text3 = colors.text3 || '#6b7280'

  const m = metric || (heatmapData && heatmapData.metric) || 'tokens'
  const agg = (heatmapData && heatmapData.agg) === 'avg' ? '均值' : '累计'
  const cells = heatmapData && Array.isArray(heatmapData.cells) ? heatmapData.cells : []
  const maxVal = Number((heatmapData && heatmapData.max) || 0)

  const hours = []
  for (let h = 0; h < 24; h++) {
    hours.push(`${String(h).padStart(2, '0')}:00`)
  }

  const data = []
  for (let i = 0; i < cells.length; i++) {
    const c = cells[i]
    const dow = Number(c.dayOfWeek)
    const hr = Number(c.hour)
    if (dow >= 1 && dow <= 7 && hr >= 0 && hr <= 23) {
      // Y-axis index 6 is Monday (top), index 0 is Sunday (bottom)
      data.push([hr, 7 - dow, Number(c.value || 0)])
    }
  }

  const pieces = maxVal > 0
    ? [
        { value: 0, color: h0 },
        { gt: 0, lte: maxVal * 0.2, color: h1 },
        { gt: maxVal * 0.2, lte: maxVal * 0.4, color: h2 },
        { gt: maxVal * 0.4, lte: maxVal * 0.65, color: h3 },
        { gt: maxVal * 0.65, lte: maxVal * 0.85, color: h4 },
        { gt: maxVal * 0.85, color: h5 }
      ]
    : [{ value: 0, color: h0 }]

  return {
    animation: false,
    grid: { top: 8, right: 8, bottom: 26, left: 40 },
    tooltip: {
      position: 'top',
      backgroundColor: surface,
      borderColor: border,
      borderWidth: 1,
      textStyle: { color: text, fontSize: 12 },
      formatter(params) {
        const val = params && Array.isArray(params.value) ? params.value : null
        if (!val) {
          return ''
        }
        const hr = val[0]
        const yIdx = val[1]
        const amount = val[2]
        const dayName = Y_AXIS_LABELS[yIdx] || ''
        const nextHr = (hr + 1) % 24
        const slot = `${String(hr).padStart(2, '0')}:00–${String(nextHr).padStart(2, '0')}:00`
        return `<div style="font-weight:600;margin-bottom:3px">${dayName} ${slot}（北京时间）</div>`
          + `<div>${agg}：<b>${formatCellValue(amount, m)}</b></div>`
      }
    },
    xAxis: {
      type: 'category',
      data: hours,
      axisLine: { show: false },
      axisTick: { show: false },
      splitArea: { show: false },
      axisLabel: {
        color: text3,
        fontSize: 11,
        interval(index) {
          return index % 3 === 0
        }
      }
    },
    yAxis: {
      type: 'category',
      data: Y_AXIS_LABELS,
      axisLine: { show: false },
      axisTick: { show: false },
      splitArea: { show: false },
      axisLabel: {
        color: text3,
        fontSize: 11
      }
    },
    visualMap: {
      type: 'piecewise',
      show: false,
      pieces
    },
    series: [
      {
        name: '活跃热力',
        type: 'heatmap',
        data,
        itemStyle: {
          borderColor: surface,
          borderWidth: 3,
          borderRadius: 4
        },
        emphasis: {
          itemStyle: {
            borderColor: h4,
            borderWidth: 1.5
          }
        }
      }
    ]
  }
}

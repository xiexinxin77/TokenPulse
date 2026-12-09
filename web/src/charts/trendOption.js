export function buildTrendOption(points, palette, budgetLimitM) {
  const rows = Array.isArray(points) ? points : []
  const colors = palette || {}
  const inColor = colors.in || '#1a73e8'
  const outColor = colors.out || '#34a853'
  const alertColor = colors.alert || '#ea4335'
  const alertSoft = colors.alertSoft || '#f28b82'
  const gridLine = colors.gridLine || '#edf1f7'
  const text3 = colors.text3 || '#6b7280'
  const surface = colors.surface || '#ffffff'
  const border = colors.border || '#e5e9f0'
  const text = colors.text || '#111827'
  const limit = typeof budgetLimitM === 'number' && budgetLimitM > 0 ? budgetLimitM : 6.0

  const labels = rows.map((r) => r.label)
  const inputData = rows.map((r) => {
    const over = (r.input + r.output) > limit
    return {
      value: r.input,
      itemStyle: { color: over ? alertSoft : inColor, borderRadius: [0, 0, 1, 1] }
    }
  })
  const outputData = rows.map((r) => {
    const over = (r.input + r.output) > limit
    return {
      value: r.output,
      itemStyle: { color: over ? alertColor : outColor, borderRadius: [3, 3, 0, 0] }
    }
  })

  const barMaxWidth = rows.length <= 10 ? 22 : rows.length <= 20 ? 16 : 14

  return {
    animationDuration: 260,
    grid: { top: 20, right: 14, bottom: 26, left: 46 },
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'shadow' },
      backgroundColor: surface,
      borderColor: border,
      borderWidth: 1,
      textStyle: { color: text, fontSize: 12 },
      formatter(params) {
        if (!Array.isArray(params) || params.length === 0) {
          return ''
        }
        const day = params[0].axisValue
        let inVal = 0
        let outVal = 0
        for (let i = 0; i < params.length; i++) {
          if (params[i].seriesName === '输入 Token') {
            inVal = Number(params[i].value || 0)
          } else if (params[i].seriesName === '输出 Token') {
            outVal = Number(params[i].value || 0)
          }
        }
        const total = inVal + outVal
        const overTag = total > limit
          ? ` <span style="color:${alertColor};font-weight:600">（超预算）</span>`
          : ''
        return `<div style="font-weight:600;margin-bottom:4px">${day}${overTag}</div>`
          + `<div>输入 Token：<b>${inVal.toFixed(2)}M</b></div>`
          + `<div>输出 Token：<b>${outVal.toFixed(2)}M</b></div>`
          + `<div>合计：<b>${total.toFixed(2)}M</b></div>`
      }
    },
    xAxis: {
      type: 'category',
      data: labels,
      axisLine: { lineStyle: { color: gridLine } },
      axisTick: { show: false },
      axisLabel: {
        color: text3,
        fontSize: 11,
        interval: rows.length > 14 ? 3 : 0
      }
    },
    yAxis: {
      type: 'value',
      min: 0,
      max(value) {
        const peak = Math.max(value.max || 0, limit)
        return Number((peak * 1.13).toFixed(1))
      },
      splitNumber: 5,
      axisLabel: {
        color: text3,
        fontSize: 11,
        formatter(v) {
          return v === 0 ? '0' : `${Number(v).toFixed(1)}M`
        }
      },
      splitLine: { lineStyle: { color: gridLine } }
    },
    series: [
      {
        name: '输入 Token',
        type: 'bar',
        stack: 'tokens',
        barMaxWidth,
        data: inputData
      },
      {
        name: '输出 Token',
        type: 'bar',
        stack: 'tokens',
        barMaxWidth,
        data: outputData,
        markLine: {
          symbol: 'none',
          silent: true,
          lineStyle: { color: alertColor, type: 'dashed', width: 1.4 },
          label: {
            position: 'insideEndTop',
            formatter: `上限 ${limit.toFixed(1)}M`,
            color: alertColor,
            fontSize: 11,
            fontWeight: 600
          },
          data: [{ yAxis: limit }]
        }
      }
    ]
  }
}

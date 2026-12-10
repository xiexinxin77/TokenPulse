import { CHART_FONT, tooltipBase, tooltipHeading, tooltipRow } from './chartTheme'
import { formatBeijingIso, formatBucketLabel, formatCompactTokens, formatInteger, formatUsd } from '../utils/format'

const BEIJING_OFFSET_MS = 8 * 60 * 60 * 1000
const HOUR_MS = 60 * 60 * 1000
const DAY_MS = 24 * 60 * 60 * 1000
const MAX_BUCKETS = 366

function alignBucketMs(ms, bucket) {
  if (bucket === 'day') {
    const shifted = ms + BEIJING_OFFSET_MS
    const dayStartShifted = Math.floor(shifted / DAY_MS) * DAY_MS
    return dayStartShifted - BEIJING_OFFSET_MS
  }
  return Math.floor(ms / HOUR_MS) * HOUR_MS
}

function emptyPoint(tsMs) {
  return {
    ts: formatBeijingIso(new Date(tsMs)),
    tsMs,
    requests: 0,
    totalTokens: 0,
    inputUncached: 0,
    cacheRead: 0,
    cacheWrite: 0,
    output: 0,
    costUsd: 0,
    cacheHitRate: 0,
    series: {}
  }
}

export function fillTimeBuckets(points, fromIso, toIso, bucket) {
  const rows = Array.isArray(points) ? points : []
  const byBucket = new Map()
  for (let i = 0; i < rows.length; i++) {
    const row = rows[i]
    const ms = Date.parse(row.ts)
    if (Number.isNaN(ms)) {
      continue
    }
    const aligned = alignBucketMs(ms, bucket)
    byBucket.set(aligned, {
      ts: row.ts,
      tsMs: aligned,
      requests: Number(row.requests || 0),
      totalTokens: Number(row.totalTokens || 0),
      inputUncached: Number(row.inputUncached || 0),
      cacheRead: Number(row.cacheRead || 0),
      cacheWrite: Number(row.cacheWrite || 0),
      output: Number(row.output || 0),
      costUsd: Number(row.costUsd || 0),
      cacheHitRate: Number(row.cacheHitRate || 0),
      series: row.series || {}
    })
  }

  const fromMs = Date.parse(fromIso)
  const toMs = Date.parse(toIso)
  if (Number.isNaN(fromMs) || Number.isNaN(toMs) || fromMs >= toMs) {
    return Array.from(byBucket.values()).sort((a, b) => a.tsMs - b.tsMs)
  }

  const step = bucket === 'day' ? DAY_MS : HOUR_MS
  const start = alignBucketMs(fromMs, bucket)
  const endInclusive = alignBucketMs(Math.max(fromMs, toMs - 1), bucket)
  const count = Math.floor((endInclusive - start) / step) + 1
  if (count <= 0 || count > MAX_BUCKETS) {
    return Array.from(byBucket.values()).sort((a, b) => a.tsMs - b.tsMs)
  }

  const filled = []
  for (let i = 0; i < count; i++) {
    const t = start + i * step
    const existing = byBucket.get(t)
    filled.push(existing || emptyPoint(t))
  }
  return filled
}

function metricValueOf(point, metric) {
  if (!point) {
    return 0
  }
  if (metric === 'cost') {
    return Number(point.costUsd || 0)
  }
  if (metric === 'inputUncached') {
    return Number(point.inputUncached || 0)
  }
  if (metric === 'output') {
    return Number(point.output || 0)
  }
  if (metric === 'cacheRead') {
    return Number(point.cacheRead || 0)
  }
  if (metric === 'cacheWrite') {
    return Number(point.cacheWrite || 0)
  }
  return Number(point.totalTokens || 0)
}

function formatMetricValue(value, metric) {
  if (metric === 'cost') {
    return formatUsd(value)
  }
  return formatCompactTokens(value)
}

function escapeHtml(text) {
  return String(text || '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
}

function collectTopStackKeys(rows, maxGroups) {
  const totals = new Map()
  for (let i = 0; i < rows.length; i++) {
    const s = rows[i].series || {}
    const keys = Object.keys(s)
    for (let j = 0; j < keys.length; j++) {
      const k = keys[j]
      const prev = totals.get(k) || 0
      totals.set(k, prev + Number(s[k] || 0))
    }
  }
  const sorted = Array.from(totals.entries()).sort((a, b) => b[1] - a[1])
  const top = sorted.slice(0, maxGroups).map((e) => e[0])
  const hasOthers = sorted.length > maxGroups
  return { top, hasOthers }
}

export function buildTrendOption(config) {
  const cfg = config || {}
  const bucket = cfg.bucket === 'hour' ? 'hour' : 'day'
  const metric = cfg.metric || 'tokens'
  const stackBy = cfg.stackBy || 'tokenType'
  const colors = cfg.palette || {}

  const inColor = colors.in || '#1a73e8'
  const outColor = colors.out || '#34a853'
  const crColor = colors.cr || '#0d9488'
  const cwColor = colors.cw || '#d97706'
  const costColor = colors.cost || '#d93025'
  const alertColor = colors.alert || '#ea4335'
  const alertSoft = colors.alertSoft || '#f28b82'
  const neutralBar = colors.neutralBar || '#bdc1c6'
  const gridLine = colors.gridLine || '#edf1f7'
  const text3 = colors.text3 || '#6b7280'
  const surface = colors.surface || '#ffffff'
  const border = colors.border || '#e5e9f0'
  const text = colors.text || '#111827'
  const hover = colors.hover || 'rgba(128, 138, 152, 0.08)'
  const catColors = Array.isArray(colors.cat) && colors.cat.filter(Boolean).length >= 5
    ? colors.cat
    : ['#4355d6', '#0097a7', '#d63384', '#8d6e63', '#7a8b1f']

  const rows = fillTimeBuckets(cfg.points, cfg.from, cfg.to, bucket)
  const prevRows = cfg.compare && Array.isArray(cfg.previousPoints)
    ? fillTimeBuckets(cfg.previousPoints, cfg.previousFrom, cfg.previousTo, bucket)
    : []

  const labels = rows.map((r) => formatBucketLabel(r.ts, bucket))
  const segGap = rows.length <= 96 ? 1 : 0
  const barMaxWidth = rows.length <= 16 ? 18 : rows.length <= 31 ? 14 : rows.length <= 96 ? 8 : 5

  const budgetTokens = metric === 'tokens'
    && bucket === 'day'
    && typeof cfg.dailyBudgetTokens === 'number'
    && cfg.dailyBudgetTokens > 0
    ? cfg.dailyBudgetTokens
    : null

  const series = []
  const groupColors = catColors.slice(0, 5)

  if (metric === 'tokens' && stackBy === 'tokenType') {
    const tokenLayers = [
      { key: 'inputUncached', name: '未缓存输入', color: inColor, alertFill: alertSoft },
      { key: 'cacheRead', name: '缓存读取', color: crColor, alertFill: alertSoft },
      { key: 'cacheWrite', name: '缓存写入', color: cwColor, alertFill: alertSoft },
      { key: 'output', name: '输出 Token', color: outColor, alertFill: alertColor }
    ]
    for (let li = 0; li < tokenLayers.length; li++) {
      const layer = tokenLayers[li]
      const isTop = li === tokenLayers.length - 1
      const data = rows.map((r) => {
        const over = budgetTokens !== null && r.totalTokens > budgetTokens
        const val = Number(r[layer.key] || 0)
        return {
          value: val,
          itemStyle: {
            color: over ? layer.alertFill : layer.color,
            borderColor: surface,
            borderWidth: segGap,
            borderRadius: isTop ? [3, 3, 0, 0] : [0, 0, 0, 0]
          }
        }
      })
      const barSeries = {
        name: layer.name,
        type: 'bar',
        stack: 'total',
        barMaxWidth,
        data
      }
      if (isTop && budgetTokens !== null) {
        barSeries.markLine = {
          symbol: 'none',
          silent: true,
          lineStyle: { color: alertColor, type: 'dashed', width: 1.4 },
          label: {
            position: 'insideEndTop',
            formatter: `上限 ${formatCompactTokens(budgetTokens)}`,
            color: alertColor,
            fontSize: 11,
            fontWeight: 600
          },
          data: [{ yAxis: budgetTokens }]
        }
      }
      series.push(barSeries)
    }
  } else if ((stackBy === 'module' || stackBy === 'model') && (metric === 'tokens' || metric === 'cost')) {
    const { top, hasOthers } = collectTopStackKeys(rows, 5)
    const keys = hasOthers ? top.concat(['其他']) : top
    for (let ki = 0; ki < keys.length; ki++) {
      const k = keys[ki]
      const isOthers = hasOthers && ki === keys.length - 1
      const isTop = ki === keys.length - 1
      const color = isOthers ? neutralBar : groupColors[ki % groupColors.length]
      const data = rows.map((r) => {
        const map = r.series || {}
        let val = 0
        if (isOthers) {
          const allKeys = Object.keys(map)
          for (let j = 0; j < allKeys.length; j++) {
            if (top.indexOf(allKeys[j]) === -1) {
              val += Number(map[allKeys[j]] || 0)
            }
          }
        } else {
          val = Number(map[k] || 0)
        }
        return {
          value: val,
          itemStyle: {
            color,
            borderColor: surface,
            borderWidth: segGap,
            borderRadius: isTop ? [3, 3, 0, 0] : [0, 0, 0, 0]
          }
        }
      })
      const barSeries = {
        name: k,
        type: 'bar',
        stack: 'total',
        barMaxWidth,
        data
      }
      if (isTop && budgetTokens !== null) {
        barSeries.markLine = {
          symbol: 'none',
          silent: true,
          lineStyle: { color: alertColor, type: 'dashed', width: 1.4 },
          label: {
            position: 'insideEndTop',
            formatter: `上限 ${formatCompactTokens(budgetTokens)}`,
            color: alertColor,
            fontSize: 11,
            fontWeight: 600
          },
          data: [{ yAxis: budgetTokens }]
        }
      }
      series.push(barSeries)
    }
  } else {
    const singleMap = {
      tokens: { name: '总 Token', color: inColor },
      inputUncached: { name: '未缓存输入', color: inColor },
      output: { name: '输出 Token', color: outColor },
      cacheRead: { name: '缓存读取', color: crColor },
      cacheWrite: { name: '缓存写入', color: cwColor },
      cost: { name: '估算费用', color: costColor }
    }
    const meta = singleMap[metric] || singleMap.tokens
    series.push({
      name: meta.name,
      type: 'bar',
      barMaxWidth,
      itemStyle: { color: meta.color, borderRadius: [3, 3, 0, 0] },
      data: rows.map((r) => metricValueOf(r, metric))
    })
  }

  if (cfg.compare && prevRows.length > 0) {
    const prevAligned = rows.map((_, idx) => {
      const p = prevRows[idx]
      return p ? metricValueOf(p, metric) : 0
    })
    series.push({
      name: '上一周期',
      type: 'line',
      symbol: 'none',
      smooth: 0.25,
      z: 10,
      lineStyle: { color: text3, width: 1.5, type: 'dashed' },
      itemStyle: { color: text3 },
      data: prevAligned
    })
  }

  const labelStep = rows.length <= 12 ? 0 : Math.max(1, Math.ceil(rows.length / 8) - 1)

  return {
    animationDuration: 240,
    grid: { top: 20, right: 16, bottom: 26, left: metric === 'cost' ? 54 : 50 },
    textStyle: { fontFamily: CHART_FONT },
    tooltip: {
      ...tooltipBase(colors),
      trigger: 'axis',
      axisPointer: { type: 'shadow', shadowStyle: { color: hover } },
      formatter(params) {
        if (!Array.isArray(params) || params.length === 0) {
          return ''
        }
        const idx = params[0].dataIndex
        const row = rows[idx]
        if (!row) {
          return ''
        }
        const overTag = budgetTokens !== null && row.totalTokens > budgetTokens
          ? `<span style="color:${alertColor}">超预算</span>`
          : ''
        const lines = [tooltipHeading(escapeHtml(labels[idx]), overTag)]
        for (let i = params.length - 1; i >= 0; i--) {
          const p = params[i]
          const val = Number(p.value || 0)
          if (val === 0 && p.seriesName !== '上一周期' && params.length > 2) {
            continue
          }
          const swatch = p.seriesName === '上一周期' ? text3 : (typeof p.color === 'string' ? p.color : '')
          lines.push(tooltipRow(swatch, escapeHtml(p.seriesName), formatMetricValue(val, metric), { muted: text3 }))
        }
        const total = metricValueOf(row, metric)
        lines.push(
          `<div style="margin-top:6px;padding-top:6px;border-top:1px solid ${border}">`
          + tooltipRow('', `合计 · ${formatInteger(row.requests)} 次请求`, formatMetricValue(total, metric), { muted: text3 })
          + `<div style="margin-top:4px;color:${text3};font-size:11px">点击查看该时段请求</div>`
          + `</div>`
        )
        return lines.join('')
      }
    },
    xAxis: {
      type: 'category',
      data: labels,
      axisLine: { lineStyle: { color: border } },
      axisTick: { show: false },
      axisLabel: {
        color: text3,
        fontSize: 11,
        margin: 10,
        interval: labelStep
      }
    },
    yAxis: {
      type: 'value',
      min: 0,
      max(value) {
        const dataMax = value.max || 0
        if (budgetTokens !== null && budgetTokens > dataMax) {
          return Math.ceil(budgetTokens * 1.12)
        }
        if (dataMax <= 0) {
          return 1
        }
        return undefined
      },
      splitNumber: 4,
      axisLabel: {
        color: text3,
        fontSize: 11,
        formatter(v) {
          if (v === 0) {
            return '0'
          }
          return formatMetricValue(v, metric)
        }
      },
      splitLine: { lineStyle: { color: gridLine, type: [3, 3] } }
    },
    series
  }
}

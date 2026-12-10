<script setup>
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  fetchBreakdown,
  fetchHealth,
  fetchHeatmap,
  fetchMeta,
  fetchOverview,
  fetchRequests,
  fetchSources,
  fetchTimeseries
} from '../api/dashboard'
import AnomalyCard from '../components/AnomalyCard.vue'
import FilterBar from '../components/FilterBar.vue'
import LiveTail from '../components/LiveTail.vue'
import { useChart } from '../composables/useChart'
import { useQuery } from '../composables/useQuery'
import { buildHeatmapOption, DAY_LABELS_TOP_DOWN, findHeatmapPeak } from '../charts/heatmapOption'
import { buildSparklineGeometry } from '../charts/sparklineOption'
import KpiSpark from '../components/KpiSpark.vue'
import { buildTrendOption, fillTimeBuckets } from '../charts/trendOption'
import { useDrillStore } from '../stores/drill'
import { queryKey, useFiltersStore } from '../stores/filters'
import { useLiveStore } from '../stores/live'
import { useThemeStore } from '../stores/theme'
import {
  escapeCsvCell,
  formatBeijingDate,
  formatBeijingDateTime,
  formatBeijingIso,
  formatBucketLabel,
  formatCompactTokens,
  formatInteger,
  formatPercent,
  formatSignedPercent,
  formatUsd
} from '../utils/format'

const route = useRoute()
const router = useRouter()
const filters = useFiltersStore()
const theme = useThemeStore()
const live = useLiveStore()
const drill = useDrillStore()

const filterPanelOpen = ref(false)
const modelsExpanded = ref(false)
const projectsExpanded = ref(false)
const meta = ref({ modules: [], models: [], projects: [], timezone: 'Asia/Shanghai' })
const health = ref(null)
const sources = ref([])
const lastSyncedAt = ref('')
let renderedTrendBuckets = []
let renderedTrendBucketUnit = 'day'

const trendChartRef = ref(null)
const heatmapChartRef = ref(null)
const trendChart = useChart(trendChartRef, { onClick: handleTrendClick })
const heatmapChart = useChart(heatmapChartRef, { onClick: handleHeatmapClick })

const rangeOptions = [
  { id: '30d', label: '近 30 天' },
  { id: '7d', label: '近 7 天' },
  { id: 'today', label: '今日' },
  { id: '90d', label: '近 90 天' },
  { id: 'custom', label: '自定义' }
]

const metricTabs = [
  { id: 'tokens', label: '总 Token' },
  { id: 'inputUncached', label: '未缓存输入' },
  { id: 'output', label: '输出' },
  { id: 'cacheRead', label: '缓存读取' },
  { id: 'cacheWrite', label: '缓存写入' },
  { id: 'cost', label: '费用' }
]

// Categorical model colors: deliberately disjoint from token-type and alert colors,
// and shared with the trend chart's "按模型" stacking (same rank → same color).
const modelBarColors = [
  'var(--cat1)',
  'var(--cat2)',
  'var(--cat3)',
  'var(--cat4)',
  'var(--cat5)',
  'var(--neutral-bar)'
]

const dashboardQuery = useQuery(async (snapshotParams, { signal }) => {
  const { apiParams, resolved, metric, stackBy, compare, breakdownMetric, heatmapMetric, heatmapAgg } = snapshotParams
  const tsMetric = metric === 'cost' ? 'cost' : 'tokens'
  const tsStack = metric === 'tokens' || metric === 'cost' ? stackBy : 'none'
  const tsParams = Object.assign({}, apiParams, {
    metric: tsMetric,
    bucket: resolved.bucket,
    stackBy: tsStack,
    compare: compare ? 'prev' : ''
  })

  const [overview, timeseries, modelBreakdown, moduleBreakdown, projectBreakdown, heatmap] = await Promise.all([
    fetchOverview(apiParams, { signal }),
    fetchTimeseries(tsParams, { signal }),
    fetchBreakdown(Object.assign({}, apiParams, { dim: 'model', metric: breakdownMetric, limit: 100 }), { signal }),
    fetchBreakdown(Object.assign({}, apiParams, { dim: 'module', metric: 'tokens', limit: 20 }), { signal }),
    fetchBreakdown(Object.assign({}, apiParams, { dim: 'project', metric: 'tokens', limit: 100 }), { signal }),
    fetchHeatmap(Object.assign({}, apiParams, { metric: heatmapMetric, agg: heatmapAgg }), { signal })
  ])

  return {
    resolved,
    overview,
    timeseries,
    modelBreakdown,
    moduleBreakdown,
    projectBreakdown,
    heatmap
  }
})

const resolvedRange = computed(() => {
  if (dashboardQuery.data.value && dashboardQuery.data.value.resolved) {
    return dashboardQuery.data.value.resolved
  }
  return filters.resolveRange()
})

const metrics = computed(() => {
  const ov = dashboardQuery.data.value && dashboardQuery.data.value.overview
  return ov && ov.metrics ? ov.metrics : null
})

const totalInputTokens = computed(() => {
  if (!metrics.value) {
    return 0
  }
  return Number(metrics.value.inputUncached.value || 0)
    + Number(metrics.value.cacheRead.value || 0)
    + Number(metrics.value.cacheWrite.value || 0)
})

const outputShare = computed(() => {
  if (!metrics.value) {
    return null
  }
  const total = Number(metrics.value.totalTokens.value || 0)
  if (total <= 0) {
    return 0
  }
  return Number(metrics.value.output.value || 0) / total
})

const dailyAvgCost = computed(() => {
  if (!metrics.value) {
    return null
  }
  const days = Math.max(1, resolvedRange.value.days || 1)
  return Number(metrics.value.costUsd.value || 0) / days
})

const unpricedRequests = computed(() => {
  if (!metrics.value || !metrics.value.costUsd) {
    return 0
  }
  return Number(metrics.value.costUsd.unpricedRequests || 0)
})

const kpiSparks = computed(() => {
  if (!metrics.value) {
    return { total: {}, input: {}, output: {}, cost: {} }
  }
  return {
    total: buildSparklineGeometry(metrics.value.totalTokens.spark),
    input: buildSparklineGeometry(metrics.value.inputUncached.spark),
    output: buildSparklineGeometry(metrics.value.output.spark),
    cost: buildSparklineGeometry(metrics.value.costUsd.spark)
  }
})

const hasTimeseriesData = computed(() => {
  const ts = dashboardQuery.data.value && dashboardQuery.data.value.timeseries
  return Boolean(ts && Array.isArray(ts.points) && ts.points.length > 0)
})

const modelRows = computed(() => {
  const bd = dashboardQuery.data.value && dashboardQuery.data.value.modelBreakdown
  const items = bd && Array.isArray(bd.items) ? bd.items : []
  if (items.length === 0) {
    return { rows: [], totalCount: 0, totalLabel: '0' }
  }

  const isCost = filters.breakdownMetric === 'cost'
  const totalVal = items.reduce((acc, it) => acc + Number(isCost ? it.costUsd : it.totalTokens), 0)
  const visibleSource = modelsExpanded.value ? items : items.slice(0, 5)
  const rest = modelsExpanded.value ? [] : items.slice(5)

  const mapped = visibleSource.map((it, idx) => {
    const val = Number(isCost ? it.costUsd : it.totalTokens)
    const pct = totalVal > 0 ? (val / totalVal) * 100 : 0
    return {
      key: it.key,
      name: it.key,
      isOther: false,
      value: val,
      tokens: Number(it.totalTokens || 0),
      costUsd: Number(it.costUsd || 0),
      requests: Number(it.requests || 0),
      unpricedRequests: Number(it.unpricedRequests || 0),
      pct,
      colorVar: idx < 5 ? modelBarColors[idx] : modelBarColors[5]
    }
  })

  if (rest.length > 0) {
    let otherVal = 0
    let otherTokens = 0
    let otherCost = 0
    let otherReqs = 0
    for (let i = 0; i < rest.length; i++) {
      const it = rest[i]
      otherVal += Number(isCost ? it.costUsd : it.totalTokens)
      otherTokens += Number(it.totalTokens || 0)
      otherCost += Number(it.costUsd || 0)
      otherReqs += Number(it.requests || 0)
    }
    mapped.push({
      key: '__others__',
      name: `其他 ${rest.length} 个模型`,
      isOther: true,
      value: otherVal,
      tokens: otherTokens,
      costUsd: otherCost,
      requests: otherReqs,
      unpricedRequests: 0,
      pct: totalVal > 0 ? (otherVal / totalVal) * 100 : 0,
      colorVar: modelBarColors[5]
    })
  }

  const maxPct = mapped.reduce((m, r) => (r.pct > m ? r.pct : m), 0)
  for (let i = 0; i < mapped.length; i++) {
    mapped[i].barWidth = maxPct > 0 ? Math.max(4, Math.round((mapped[i].pct / maxPct) * 100)) : 0
  }

  return {
    rows: mapped,
    totalCount: items.length,
    totalLabel: isCost ? formatUsd(totalVal) : formatCompactTokens(totalVal)
  }
})

const moduleRows = computed(() => {
  const bd = dashboardQuery.data.value && dashboardQuery.data.value.moduleBreakdown
  const items = bd && Array.isArray(bd.items) ? bd.items : []
  const maxTokens = items.reduce((m, it) => Math.max(m, Number(it.totalTokens || 0)), 0)
  return items.map((it) => {
    const total = Number(it.totalTokens || 0)
    const ratio = maxTokens > 0 ? (total / maxTokens) * 100 : 0
    const segTotal = Math.max(1, total)
    return {
      key: it.key,
      tokens: total,
      costUsd: Number(it.costUsd || 0),
      requests: Number(it.requests || 0),
      inW: (Number(it.inputUncached || 0) / segTotal) * ratio,
      crW: (Number(it.cacheRead || 0) / segTotal) * ratio,
      cwW: (Number(it.cacheWrite || 0) / segTotal) * ratio,
      outW: (Number(it.output || 0) / segTotal) * ratio
    }
  })
})

const projectRows = computed(() => {
  const bd = dashboardQuery.data.value && dashboardQuery.data.value.projectBreakdown
  const items = bd && Array.isArray(bd.items) ? bd.items : []
  const visible = projectsExpanded.value ? items : items.slice(0, 5)
  const maxTokens = items.reduce((m, it) => Math.max(m, Number(it.totalTokens || 0)), 0)
  return {
    totalCount: items.length,
    rows: visible.map((it) => {
      const total = Number(it.totalTokens || 0)
      return {
        key: it.key,
        tokens: total,
        costUsd: Number(it.costUsd || 0),
        requests: Number(it.requests || 0),
        share: Number(it.share || 0),
        barWidth: maxTokens > 0 ? Math.max(4, Math.round((total / maxTokens) * 100)) : 0
      }
    })
  }
})

const heatmapPeak = computed(() => {
  const hm = dashboardQuery.data.value && dashboardQuery.data.value.heatmap
  return findHeatmapPeak(hm)
})

const enabledSourceCount = computed(() => {
  return sources.value.filter((s) => s.enabled).length
})

const totalSourceErrors = computed(() => {
  return sources.value.reduce((acc, s) => acc + Number(s.parseErrors || 0), 0)
})

// Token volume changes are informational (neutral); only cost and cache efficiency carry good/bad color.
function deltaClass(changeRate, invertGood, neutral) {
  if (changeRate === null || changeRate === undefined) {
    return 'delta-muted'
  }
  const n = Number(changeRate)
  if (Math.abs(n) < 0.0005) {
    return 'delta-muted'
  }
  if (neutral) {
    return n > 0 ? 'delta-neutral up' : 'delta-neutral down'
  }
  if (invertGood) {
    return n > 0 ? 'delta-down' : 'delta-up'
  }
  return n > 0 ? 'delta-up' : 'delta-down'
}

function splitMetric(text) {
  const m = /^([^\d-]*)(-?[\d.,]+)(.*)$/.exec(String(text || ''))
  if (!m) {
    return { prefix: '', num: String(text || ''), unit: '' }
  }
  return { prefix: m[1].trim(), num: m[2], unit: m[3].trim() }
}

function readCssPalette() {
  if (typeof window === 'undefined') {
    return {}
  }
  const cs = window.getComputedStyle(document.documentElement)
  const get = (name) => cs.getPropertyValue(name).trim()
  return {
    in: get('--in'),
    out: get('--out'),
    cr: get('--cr'),
    cw: get('--cw'),
    cost: get('--cost'),
    alert: get('--crit'),
    alertSoft: get('--alert-soft-bar'),
    warn: get('--warn'),
    slate: get('--slate'),
    neutralBar: get('--neutral-bar'),
    gridLine: get('--grid-line'),
    text3: get('--text3'),
    surface: get('--surface'),
    border: get('--border'),
    text: get('--text'),
    text2: get('--text2'),
    overlay: get('--overlay'),
    shadowPop: get('--shadow-pop'),
    hover: get('--hover'),
    cat: [get('--cat1'), get('--cat2'), get('--cat3'), get('--cat4'), get('--cat5')],
    h0: get('--h0'),
    h1: get('--h1'),
    h2: get('--h2'),
    h3: get('--h3'),
    h4: get('--h4'),
    h5: get('--h5')
  }
}

async function renderCharts() {
  await nextTick()
  const payload = dashboardQuery.data.value
  if (!payload) {
    return
  }
  const palette = readCssPalette()
  const ts = payload.timeseries
  if (ts && Array.isArray(ts.points) && ts.points.length > 0) {
    const fromIso = ts.range ? ts.range.from : payload.resolved.from
    const toIso = ts.range ? ts.range.to : payload.resolved.to
    renderedTrendBucketUnit = payload.resolved.bucket
    renderedTrendBuckets = fillTimeBuckets(ts.points, fromIso, toIso, renderedTrendBucketUnit)
    const trendOpt = buildTrendOption({
      points: ts.points,
      previousPoints: ts.previousPoints,
      from: fromIso,
      to: toIso,
      previousFrom: ts.previousRange ? ts.previousRange.from : null,
      previousTo: ts.previousRange ? ts.previousRange.to : null,
      bucket: renderedTrendBucketUnit,
      metric: filters.metric,
      stackBy: filters.stackBy,
      compare: filters.compare,
      dailyBudgetTokens: filters.dailyBudgetM ? filters.dailyBudgetM * 1_000_000 : null,
      palette
    })
    trendChart.setOption(trendOpt)
  } else {
    renderedTrendBuckets = []
  }

  if (payload.heatmap) {
    const hmOpt = buildHeatmapOption(payload.heatmap, palette, filters.heatmapMetric)
    heatmapChart.setOption(hmOpt)
  }
}

function handleTrendClick(params) {
  if (!params || typeof params.dataIndex !== 'number') {
    return
  }
  const row = renderedTrendBuckets[params.dataIndex]
  if (!row) {
    return
  }
  const stepMs = renderedTrendBucketUnit === 'hour' ? 60 * 60 * 1000 : 24 * 60 * 60 * 1000
  const { params: baseParams } = filters.buildApiParams()
  const drillParams = Object.assign({}, baseParams, {
    from: formatBeijingIso(new Date(row.tsMs)),
    to: formatBeijingIso(new Date(row.tsMs + stepMs))
  })
  const label = formatBucketLabel(row.ts, renderedTrendBucketUnit)
  drill.openRequestsList(`趋势下钻 · ${label}`, drillParams)
}

function handleHeatmapClick(params) {
  if (!params || !Array.isArray(params.value)) {
    return
  }
  const hour = Number(params.value[0])
  const yIdx = Number(params.value[1])
  const dayOfWeek = 7 - yIdx // 1=Mon..7=Sun
  const dayLabel = DAY_LABELS_TOP_DOWN[dayOfWeek - 1] || ''
  const nextHr = (hour + 1) % 24
  const slotTitle = `${dayLabel} ${String(hour).padStart(2, '0')}:00–${String(nextHr).padStart(2, '0')}:00`
  const { params: baseParams } = filters.buildApiParams()
  const matchSlot = (item) => {
    const ms = Date.parse(item.ts || '')
    if (Number.isNaN(ms)) {
      return false
    }
    const bjt = new Date(ms + 8 * 60 * 60 * 1000)
    const jsDay = bjt.getUTCDay()
    const isoDay = jsDay === 0 ? 7 : jsDay
    return isoDay === dayOfWeek && bjt.getUTCHours() === hour
  }
  drill.openRequestsList(`热力图下钻 · ${slotTitle}`, Object.assign({}, baseParams, { limit: 300 }), matchSlot)
}

function drillByDimension(dim, key) {
  const { params: baseParams } = filters.buildApiParams()
  const next = Object.assign({}, baseParams)
  if (dim === 'model') {
    next.models = key
  } else if (dim === 'module') {
    next.modules = key
  } else if (dim === 'project') {
    next.projects = key
  }
  const dimName = dim === 'model' ? '模型' : dim === 'module' ? '模块' : '项目'
  drill.openRequestsList(`${dimName}下钻 · ${key}`, next)
}

async function loadStaticMeta() {
  try {
    const [m, h, s] = await Promise.all([
      fetchMeta().catch(() => null),
      fetchHealth().catch(() => null),
      fetchSources().catch(() => null)
    ])
    if (m) {
      meta.value = m
    }
    if (h) {
      health.value = h
    }
    if (s && Array.isArray(s.items)) {
      sources.value = s.items
    }
  } catch {
    // Individual fallbacks handled above
  }
}

async function loadDashboard() {
  const { params, resolved } = filters.buildApiParams()
  const res = await dashboardQuery.execute({
    apiParams: params,
    resolved,
    metric: filters.metric,
    stackBy: filters.stackBy,
    compare: filters.compare,
    breakdownMetric: filters.breakdownMetric,
    heatmapMetric: filters.heatmapMetric,
    heatmapAgg: filters.heatmapAgg
  })
  if (res) {
    lastSyncedAt.value = formatBeijingDateTime(new Date())
    await renderCharts()
  }
}

async function refreshAll() {
  await Promise.all([loadStaticMeta(), loadDashboard()])
}

function selectRange(id) {
  filters.range = id
}

function selectMetric(id) {
  filters.metric = id
  if (id !== 'tokens' && id !== 'cost') {
    filters.stackBy = 'tokenType'
  }
}

function exportCsv() {
  const payload = dashboardQuery.data.value
  if (!payload) {
    return
  }
  const lines = []
  lines.push('# TokenPulse 用量报表（固定北京时间 Asia/Shanghai）')
  lines.push(`# 统计范围,${escapeCsvCell(payload.resolved.subtitle)}`)
  lines.push('')
  lines.push('时间桶,请求数,总Token,未缓存输入,缓存读取,缓存写入,输出Token,估算费用(USD),缓存命中率')
  const pts = payload.timeseries && Array.isArray(payload.timeseries.points)
    ? payload.timeseries.points
    : []
  for (let i = 0; i < pts.length; i++) {
    const p = pts[i]
    lines.push([
      p.ts,
      p.requests,
      p.totalTokens,
      p.inputUncached,
      p.cacheRead,
      p.cacheWrite,
      p.output,
      p.costUsd,
      p.cacheHitRate
    ].map(escapeCsvCell).join(','))
  }
  lines.push('')
  lines.push('模型,请求数,总Token,未缓存输入,缓存读取,缓存写入,输出Token,估算费用(USD),占比')
  const models = payload.modelBreakdown && Array.isArray(payload.modelBreakdown.items)
    ? payload.modelBreakdown.items
    : []
  for (let i = 0; i < models.length; i++) {
    const m = models[i]
    lines.push([
      m.key,
      m.requests,
      m.totalTokens,
      m.inputUncached,
      m.cacheRead,
      m.cacheWrite,
      m.output,
      m.costUsd,
      m.share
    ].map(escapeCsvCell).join(','))
  }

  const csv = `\uFEFF${lines.join('\n')}`
  const blob = new Blob([csv], { type: 'text/csv;charset=utf-8;' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = `tokenpulse-report-${formatBeijingDate(new Date())}.csv`
  document.body.appendChild(a)
  a.click()
  document.body.removeChild(a)
  URL.revokeObjectURL(url)
}

let syncingFromRoute = false

watch(
  () => route.query,
  (nextQuery) => {
    const targetKey = queryKey(filters.toQuery())
    const incomingKey = queryKey(nextQuery)
    if (targetKey === incomingKey && dashboardQuery.data.value) {
      return
    }
    syncingFromRoute = true
    filters.applyQuery(nextQuery)
    syncingFromRoute = false
    loadDashboard()
  },
  { deep: true }
)

watch(
  () => filters.snapshot(),
  () => {
    if (syncingFromRoute) {
      return
    }
    const nextQuery = filters.toQuery()
    if (queryKey(nextQuery) !== queryKey(route.query)) {
      router.replace({ query: nextQuery })
    }
    loadDashboard()
  },
  { deep: true }
)

watch(
  () => theme.mode,
  () => {
    renderCharts()
  }
)

watch(
  () => live.aggregateVersion,
  () => {
    refreshAll()
  }
)

onMounted(async () => {
  syncingFromRoute = true
  filters.applyQuery(route.query)
  syncingFromRoute = false
  await Promise.all([loadStaticMeta(), loadDashboard()])
  if (live.events.length === 0) {
    fetchRequests({ limit: 20, sort: 'ts', order: 'desc' })
      .then((res) => {
        if (res && Array.isArray(res.items)) {
          live.seedEvents(res.items)
        }
      })
      .catch(() => {})
  }
})
</script>

<template>
  <section class="overview-page">
    <!-- Page Header -->
    <div class="page-head">
      <div>
        <h1 class="page-title">Token 用量总览</h1>
        <p class="page-sub">
          统计范围 {{ resolvedRange.subtitle }} · 固定北京时间 ({{ meta.timezone || 'Asia/Shanghai' }})
          <span v-if="lastSyncedAt"> · 更新于 {{ lastSyncedAt }}</span>
        </p>
      </div>

      <div class="controls">
        <div class="seg-group" role="group" aria-label="时间范围">
          <button
            v-for="r in rangeOptions"
            :key="r.id"
            type="button"
            class="seg-btn"
            :class="{ active: filters.range === r.id }"
            @click="selectRange(r.id)"
          >
            {{ r.label }}
          </button>
        </div>

        <button
          type="button"
          class="filter-btn"
          :class="{ active: filterPanelOpen || filters.activeFilterCount > 0 }"
          @click="filterPanelOpen = !filterPanelOpen"
        >
          <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><polygon points="22 3 2 3 10 12.46 10 19 14 21 14 12.46 22 3" /></svg>
          筛选
          <span v-if="filters.activeFilterCount > 0" class="count-badge">{{ filters.activeFilterCount }}</span>
        </button>

        <button
          type="button"
          class="icon-btn"
          :disabled="dashboardQuery.loading.value"
          title="重新查询数据"
          @click="refreshAll"
        >
          <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><polyline points="23 4 23 10 17 10" /><path d="M20.49 15a9 9 0 1 1-2.12-9.36L23 10" /></svg>
        </button>

        <button
          type="button"
          class="primary-btn"
          :disabled="!dashboardQuery.data.value"
          @click="exportCsv"
        >
          <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4" /><polyline points="7 10 12 15 17 10" /><line x1="12" y1="15" x2="12" y2="3" /></svg>
          导出报表
        </button>
      </div>
    </div>

    <!-- Multi-Dimension Filter Drawer & Active Chips -->
    <FilterBar
      :open="filterPanelOpen"
      :meta="meta"
      @close="filterPanelOpen = false"
    />

    <!-- Error Notice -->
    <div v-if="dashboardQuery.error.value" class="error-banner">
      <span>加载统计数据失败：{{ dashboardQuery.error.value }}</span>
      <button type="button" class="link-btn" @click="refreshAll">重试</button>
    </div>

    <!-- Row 1: 4 Hero KPI Cards -->
    <div class="kpi-grid" :class="{ 'is-loading': dashboardQuery.loading.value && !metrics }">
      <article
        class="card kpi-card clickable accent-ink"
        :class="{ selected: filters.metric === 'tokens' }"
        @click="selectMetric('tokens')"
      >
        <div class="kpi-top">
          <span class="kpi-label">总 Token 用量</span>
          <span class="kpi-icon ink" aria-hidden="true">
            <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><polygon points="12 2 2 7 12 12 22 7 12 2" /><polyline points="2 17 12 22 22 17" /><polyline points="2 12 12 17 22 12" /></svg>
          </span>
        </div>
        <div class="kpi-mid">
          <strong class="kpi-value"><template v-if="metrics"><span v-if="splitMetric(formatCompactTokens(metrics.totalTokens.value)).prefix" class="kpi-affix">{{ splitMetric(formatCompactTokens(metrics.totalTokens.value)).prefix }}</span>{{ splitMetric(formatCompactTokens(metrics.totalTokens.value)).num }}<span v-if="splitMetric(formatCompactTokens(metrics.totalTokens.value)).unit" class="kpi-unit">{{ splitMetric(formatCompactTokens(metrics.totalTokens.value)).unit }}</span></template><span v-else class="skeleton kpi-skel">000.0M</span></strong>
          <KpiSpark v-if="kpiSparks.total.hasData" :geometry="kpiSparks.total" color="var(--text2)" />
        </div>
        <div class="kpi-foot">
          <span :class="deltaClass(metrics && metrics.totalTokens.changeRate, false, true)">
            {{ metrics ? formatSignedPercent(metrics.totalTokens.changeRate) : '—' }}
            <span class="delta-label">较上周期</span>
          </span>
          <span class="kpi-hint">
            {{ metrics ? `${formatInteger(metrics.requests.value)} 次请求` : '' }}
          </span>
        </div>
      </article>

      <article
        class="card kpi-card clickable accent-in"
        :class="{ selected: filters.metric === 'inputUncached' }"
        @click="selectMetric('inputUncached')"
      >
        <div class="kpi-top">
          <span class="kpi-label">未缓存输入 (Prompt)</span>
          <span class="kpi-icon in" aria-hidden="true">
            <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><line x1="5" y1="12" x2="19" y2="12" /><polyline points="12 5 19 12 12 19" /></svg>
          </span>
        </div>
        <div class="kpi-mid">
          <strong class="kpi-value"><template v-if="metrics"><span v-if="splitMetric(formatCompactTokens(metrics.inputUncached.value)).prefix" class="kpi-affix">{{ splitMetric(formatCompactTokens(metrics.inputUncached.value)).prefix }}</span>{{ splitMetric(formatCompactTokens(metrics.inputUncached.value)).num }}<span v-if="splitMetric(formatCompactTokens(metrics.inputUncached.value)).unit" class="kpi-unit">{{ splitMetric(formatCompactTokens(metrics.inputUncached.value)).unit }}</span></template><span v-else class="skeleton kpi-skel">000.0M</span></strong>
          <KpiSpark v-if="kpiSparks.input.hasData" :geometry="kpiSparks.input" color="var(--in)" />
        </div>
        <div class="kpi-foot">
          <span :class="deltaClass(metrics && metrics.inputUncached.changeRate, false, true)">
            {{ metrics ? formatSignedPercent(metrics.inputUncached.changeRate) : '—' }}
            <span class="delta-label">较上周期</span>
          </span>
          <span class="kpi-hint">
            {{ metrics ? `总输入 ${formatCompactTokens(totalInputTokens)}` : '' }}
          </span>
        </div>
      </article>

      <article
        class="card kpi-card clickable accent-out"
        :class="{ selected: filters.metric === 'output' }"
        @click="selectMetric('output')"
      >
        <div class="kpi-top">
          <span class="kpi-label">输出 Token (Completion)</span>
          <span class="kpi-icon out" aria-hidden="true">
            <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><line x1="5" y1="12" x2="19" y2="12" /><polyline points="12 5 19 12 12 19" /></svg>
          </span>
        </div>
        <div class="kpi-mid">
          <strong class="kpi-value"><template v-if="metrics"><span v-if="splitMetric(formatCompactTokens(metrics.output.value)).prefix" class="kpi-affix">{{ splitMetric(formatCompactTokens(metrics.output.value)).prefix }}</span>{{ splitMetric(formatCompactTokens(metrics.output.value)).num }}<span v-if="splitMetric(formatCompactTokens(metrics.output.value)).unit" class="kpi-unit">{{ splitMetric(formatCompactTokens(metrics.output.value)).unit }}</span></template><span v-else class="skeleton kpi-skel">000.0M</span></strong>
          <KpiSpark v-if="kpiSparks.output.hasData" :geometry="kpiSparks.output" color="var(--out)" />
        </div>
        <div class="kpi-foot">
          <span :class="deltaClass(metrics && metrics.output.changeRate, false, true)">
            {{ metrics ? formatSignedPercent(metrics.output.changeRate) : '—' }}
            <span class="delta-label">较上周期</span>
          </span>
          <span class="kpi-hint">
            {{ outputShare !== null ? `占总量 ${formatPercent(outputShare)}` : '' }}
          </span>
        </div>
      </article>

      <article
        class="card kpi-card clickable accent-cost"
        :class="{ selected: filters.metric === 'cost' }"
        @click="selectMetric('cost')"
      >
        <div class="kpi-top">
          <span class="kpi-label">估算费用 (USD)</span>
          <span class="kpi-icon cost" aria-hidden="true">
            <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><line x1="12" y1="1" x2="12" y2="23" /><path d="M17 5H9.5a3.5 3.5 0 0 0 0 7h5a3.5 3.5 0 0 1 0 7H6" /></svg>
          </span>
        </div>
        <div class="kpi-mid">
          <strong class="kpi-value"><template v-if="metrics"><span v-if="splitMetric(formatUsd(metrics.costUsd.value)).prefix" class="kpi-affix">{{ splitMetric(formatUsd(metrics.costUsd.value)).prefix }}</span>{{ splitMetric(formatUsd(metrics.costUsd.value)).num }}<span v-if="splitMetric(formatUsd(metrics.costUsd.value)).unit" class="kpi-unit">{{ splitMetric(formatUsd(metrics.costUsd.value)).unit }}</span></template><span v-else class="skeleton kpi-skel">000.0M</span></strong>
          <KpiSpark v-if="kpiSparks.cost.hasData" :geometry="kpiSparks.cost" color="var(--cost)" />
        </div>
        <div class="kpi-foot">
          <span :class="deltaClass(metrics && metrics.costUsd.changeRate)">
            {{ metrics ? formatSignedPercent(metrics.costUsd.changeRate) : '—' }}
            <span class="delta-label">较上周期</span>
          </span>
          <RouterLink
            v-if="unpricedRequests > 0"
            class="unpriced-badge"
            to="/pricing"
            @click.stop
          >
            含 {{ formatInteger(unpricedRequests) }} 条未定价 →
          </RouterLink>
          <span v-else class="kpi-hint">
            {{ dailyAvgCost !== null ? `日均 ${formatUsd(dailyAvgCost)}` : '' }}
          </span>
        </div>
      </article>
    </div>

    <!-- Row 2: Main 2-Column Analytics -->
    <div class="main-grid">
      <article class="card panel">
        <div class="panel-head wrap">
          <div class="panel-title-group">
            <h2 class="panel-title">
              {{ filters.metric === 'cost' ? '费用趋势' : 'Token 用量趋势' }}（{{ resolvedRange.bucket === 'hour' ? '按小时' : '按天' }}）
            </h2>
            <div class="mini-tabs" role="tablist" aria-label="趋势指标">
              <button
                v-for="tab in metricTabs"
                :key="tab.id"
                type="button"
                class="mini-tab"
                :class="{ active: filters.metric === tab.id }"
                @click="selectMetric(tab.id)"
              >
                {{ tab.label }}
              </button>
            </div>
          </div>

          <div class="trend-toolbar">
            <div v-if="filters.metric === 'tokens' || filters.metric === 'cost'" class="mini-seg">
              <button
                type="button"
                class="mini-seg-btn"
                :class="{ active: filters.stackBy === 'tokenType' }"
                @click="filters.stackBy = 'tokenType'"
              >
                {{ filters.metric === 'cost' ? '合计' : '按类型' }}
              </button>
              <button
                type="button"
                class="mini-seg-btn"
                :class="{ active: filters.stackBy === 'module' }"
                @click="filters.stackBy = 'module'"
              >
                按模块
              </button>
              <button
                type="button"
                class="mini-seg-btn"
                :class="{ active: filters.stackBy === 'model' }"
                @click="filters.stackBy = 'model'"
              >
                按模型
              </button>
            </div>
            <button
              type="button"
              class="pill-toggle"
              :class="{ active: filters.compare }"
              @click="filters.compare = !filters.compare"
            >
              对比上周期
            </button>
          </div>
        </div>

        <div v-if="filters.metric === 'tokens' && filters.stackBy === 'tokenType'" class="legend">
          <span class="legend-item"><span class="sq" style="background:var(--in)"></span>未缓存输入</span>
          <span class="legend-item"><span class="sq" style="background:var(--cr)"></span>缓存读取</span>
          <span class="legend-item"><span class="sq" style="background:var(--cw)"></span>缓存写入</span>
          <span class="legend-item"><span class="sq" style="background:var(--out)"></span>输出 Token</span>
          <span v-if="filters.dailyBudgetM && resolvedRange.bucket === 'day'" class="legend-item">
            <span class="dash"></span>日预算上限 {{ filters.dailyBudgetM }}M
          </span>
          <span v-if="filters.compare" class="legend-item">
            <span class="dash-muted"></span>上一周期
          </span>
        </div>

        <div v-show="hasTimeseriesData" ref="trendChartRef" class="chart-box"></div>
        <div v-if="!hasTimeseriesData" class="empty-state">
          <p>{{ dashboardQuery.loading.value ? '正在查询本地统计...' : '当前筛选范围内暂无用量记录' }}</p>
          <button
            v-if="!dashboardQuery.loading.value && filters.activeFilterCount > 0"
            type="button"
            class="link-btn"
            @click="filters.resetDimensionFilters()"
          >
            清空筛选条件
          </button>
        </div>
      </article>

      <!-- Right: Model Share -->
      <article class="card panel">
        <div class="panel-head">
          <h2 class="panel-title">各模型用量占比</h2>
          <div class="panel-right-tools">
            <div class="mini-seg">
              <button
                type="button"
                class="mini-seg-btn"
                :class="{ active: filters.breakdownMetric === 'tokens' }"
                @click="filters.breakdownMetric = 'tokens'"
              >
                Token
              </button>
              <button
                type="button"
                class="mini-seg-btn"
                :class="{ active: filters.breakdownMetric === 'cost' }"
                @click="filters.breakdownMetric = 'cost'"
              >
                费用
              </button>
            </div>
            <RouterLink class="link-action" to="/pricing">价格表</RouterLink>
          </div>
        </div>

        <div v-if="modelRows.rows.length" class="model-list" :class="{ scrollable: modelsExpanded }">
          <div
            v-for="m in modelRows.rows"
            :key="m.key"
            class="model-row-wrap"
            :class="{ selected: !m.isOther && filters.models.includes(m.key) }"
          >
            <button
              type="button"
              class="model-row clickable"
              :title="m.isOther ? '点击展开全部模型' : `${m.name} · ${formatCompactTokens(m.tokens)} tokens · ${formatUsd(m.costUsd)} · ${formatInteger(m.requests)} 次请求`"
              @click="m.isOther ? (modelsExpanded = true) : filters.toggleModel(m.key)"
            >
              <span class="model-name mono" :class="{ 'other-link': m.isOther }">{{ m.name }}</span>
              <div class="bar-track">
                <div class="bar-fill" :style="{ width: `${m.barWidth}%`, background: m.colorVar }"></div>
              </div>
              <span class="model-pct">{{ m.pct.toFixed(1) }}%</span>
            </button>
            <button
              v-if="!m.isOther"
              type="button"
              class="drill-mini-btn"
              title="下钻查看该模型请求明细"
              @click="drillByDimension('model', m.key)"
            >
              ↗
            </button>
          </div>
        </div>
        <div v-else class="empty-state compact">
          <p>{{ dashboardQuery.loading.value ? '加载中...' : '暂无模型记录' }}</p>
        </div>

        <div class="panel-foot">
          <span class="foot-left">
            共 {{ modelRows.totalCount }} 个模型在用
            <button
              v-if="modelRows.totalCount > 5"
              type="button"
              class="link-btn"
              @click="modelsExpanded = !modelsExpanded"
            >
              {{ modelsExpanded ? '收起' : '展开全部' }}
            </button>
          </span>
          <span>合计 <strong>{{ modelRows.totalLabel }}</strong></span>
        </div>
      </article>
    </div>

    <!-- Row 3: Modules, Cache Efficiency, Projects -->
    <div class="three-grid">
      <!-- Local Modules -->
      <article class="card panel">
        <div class="panel-head">
          <h2 class="panel-title">本地模块分布</h2>
          <span class="panel-sub">点击按模块筛选</span>
        </div>
        <div v-if="moduleRows.length" class="module-list">
          <div
            v-for="mod in moduleRows"
            :key="mod.key"
            class="module-item"
            :class="{ selected: filters.modules.includes(mod.key) }"
          >
            <div class="module-top">
              <button type="button" class="plain-item-btn mono" @click="filters.toggleModule(mod.key)">
                <strong>{{ mod.key }}</strong>
              </button>
              <span class="module-meta">
                <span>{{ formatCompactTokens(mod.tokens) }}</span>
                <span>{{ formatUsd(mod.costUsd) }}</span>
                <button
                  type="button"
                  class="drill-mini-btn"
                  title="下钻查看该模块请求明细"
                  @click="drillByDimension('module', mod.key)"
                >
                  ↗
                </button>
              </span>
            </div>
            <div class="seg-bar" @click="filters.toggleModule(mod.key)">
              <span :style="{ width: `${mod.inW}%`, background: 'var(--in)' }"></span>
              <span :style="{ width: `${mod.crW}%`, background: 'var(--cr)' }"></span>
              <span :style="{ width: `${mod.cwW}%`, background: 'var(--cw)' }"></span>
              <span :style="{ width: `${mod.outW}%`, background: 'var(--out)' }"></span>
            </div>
          </div>
        </div>
        <div v-else class="empty-state compact">
          <p>暂无模块用量</p>
        </div>
        <div class="panel-foot push-bottom">
          <span>{{ enabledSourceCount }} 个数据源已启用</span>
          <RouterLink class="link-action" to="/sources">管理数据源</RouterLink>
        </div>
      </article>

      <!-- Cache Efficiency -->
      <article class="card panel">
        <div class="panel-head">
          <h2 class="panel-title">缓存与会话效率</h2>
          <span class="panel-sub">缓存读 / 总输入</span>
        </div>
        <div class="cache-grid">
          <div class="mini-stat">
            <span class="k">缓存命中率</span>
            <span class="v">{{ metrics ? formatPercent(metrics.cacheHitRate.value) : '—' }}</span>
            <span class="meter" aria-hidden="true"><span :style="{ width: `${metrics ? Math.min(100, Math.max(0, Number(metrics.cacheHitRate.value || 0) * 100)) : 0}%` }"></span></span>
            <span class="s" :class="deltaClass(metrics && metrics.cacheHitRate.changeRate, true)">
              {{ metrics ? `较上周期 ${formatSignedPercent(metrics.cacheHitRate.changeRate)}` : '—' }}
            </span>
          </div>
          <div class="mini-stat">
            <span class="k">活跃会话</span>
            <span class="v">{{ metrics ? formatInteger(metrics.sessions.value) : '—' }}</span>
            <span class="s">
              {{ metrics ? `${formatInteger(metrics.requests.value)} 次调用` : '—' }}
            </span>
          </div>
          <div class="mini-stat">
            <span class="k"><i class="kdot" style="background:var(--cr)"></i>缓存读取</span>
            <span class="v">{{ metrics ? formatCompactTokens(metrics.cacheRead.value) : '—' }}</span>
            <span class="s">
              {{ totalInputTokens > 0 && metrics ? `占输入 ${formatPercent(metrics.cacheRead.value / totalInputTokens)}` : '—' }}
            </span>
          </div>
          <div class="mini-stat">
            <span class="k"><i class="kdot" style="background:var(--cw)"></i>缓存写入</span>
            <span class="v">{{ metrics ? formatCompactTokens(metrics.cacheWrite.value) : '—' }}</span>
            <span class="s">
              {{ totalInputTokens > 0 && metrics ? `占输入 ${formatPercent(metrics.cacheWrite.value / totalInputTokens)}` : '—' }}
            </span>
          </div>
        </div>
        <div class="panel-foot push-bottom">
          <span>
            {{ unpricedRequests > 0 ? `未定价请求：${formatInteger(unpricedRequests)} 条` : '所选范围请求已全部匹配价格' }}
          </span>
          <RouterLink class="link-action" to="/pricing">
            {{ unpricedRequests > 0 ? '去补充单价' : '查看价格表' }}
          </RouterLink>
        </div>
      </article>

      <!-- Project Distribution -->
      <article class="card panel">
        <div class="panel-head">
          <h2 class="panel-title">项目分布</h2>
          <span class="panel-sub">点击按项目筛选</span>
        </div>
        <div v-if="projectRows.rows.length" class="project-list" :class="{ scrollable: projectsExpanded }">
          <div
            v-for="proj in projectRows.rows"
            :key="proj.key"
            class="project-item"
            :class="{ selected: filters.projects.includes(proj.key) }"
          >
            <div class="module-top">
              <button
                type="button"
                class="plain-item-btn project-name"
                :title="proj.key"
                @click="filters.toggleProject(proj.key)"
              >
                {{ proj.key }}
              </button>
              <span class="module-meta">
                <span>{{ formatCompactTokens(proj.tokens) }}</span>
                <span>{{ formatUsd(proj.costUsd) }}</span>
                <button
                  type="button"
                  class="drill-mini-btn"
                  title="下钻查看该项目请求明细"
                  @click="drillByDimension('project', proj.key)"
                >
                  ↗
                </button>
              </span>
            </div>
            <div class="bar-track thin" @click="filters.toggleProject(proj.key)">
              <div class="bar-fill" :style="{ width: `${proj.barWidth}%`, background: 'var(--entity)' }"></div>
            </div>
          </div>
        </div>
        <div v-else class="empty-state compact">
          <p>暂无项目统计</p>
        </div>
        <div class="panel-foot push-bottom">
          <span class="foot-left">
            共 {{ projectRows.totalCount }} 个项目
            <button
              v-if="projectRows.totalCount > 5"
              type="button"
              class="link-btn"
              @click="projectsExpanded = !projectsExpanded"
            >
              {{ projectsExpanded ? '收起' : '展开全部' }}
            </button>
          </span>
          <button
            v-if="filters.projects.length > 0"
            type="button"
            class="link-btn"
            @click="filters.projects = []"
          >
            清除项目筛选
          </button>
          <span v-else class="panel-sub">按工作目录自动归类</span>
        </div>
      </article>
    </div>

    <!-- Row 3.5: Anomaly Detection -->
    <AnomalyCard />

    <!-- Row 4: 7x24 Activity Heatmap + Live Tail -->
    <div class="split-grid">
      <article class="card panel">
        <div class="panel-head wrap">
          <div>
            <h2 class="panel-title">活跃时段热力图（星期 × 小时 · 北京时间）</h2>
            <p class="panel-sub inline-sub">
              <template v-if="heatmapPeak">
                高峰时段：{{ heatmapPeak.dayLabel }} {{ String(heatmapPeak.hour).padStart(2, '0') }}:00–{{ String((heatmapPeak.hour + 1) % 24).padStart(2, '0') }}:00（{{
                  filters.heatmapMetric === 'cost'
                    ? formatUsd(heatmapPeak.value)
                    : filters.heatmapMetric === 'requests'
                      ? `${formatInteger(heatmapPeak.value)} 次`
                      : formatCompactTokens(heatmapPeak.value)
                }}）· 点击格子可下钻
              </template>
              <template v-else>当前筛选范围内暂无活跃分布</template>
            </p>
          </div>

          <div class="trend-toolbar">
            <div class="mini-seg">
              <button
                type="button"
                class="mini-seg-btn"
                :class="{ active: filters.heatmapMetric === 'tokens' }"
                @click="filters.heatmapMetric = 'tokens'"
              >
                Token
              </button>
              <button
                type="button"
                class="mini-seg-btn"
                :class="{ active: filters.heatmapMetric === 'cost' }"
                @click="filters.heatmapMetric = 'cost'"
              >
                费用
              </button>
              <button
                type="button"
                class="mini-seg-btn"
                :class="{ active: filters.heatmapMetric === 'requests' }"
                @click="filters.heatmapMetric = 'requests'"
              >
                请求数
              </button>
            </div>
            <div class="mini-seg">
              <button
                type="button"
                class="mini-seg-btn"
                :class="{ active: filters.heatmapAgg === 'sum' }"
                @click="filters.heatmapAgg = 'sum'"
              >
                累计
              </button>
              <button
                type="button"
                class="mini-seg-btn"
                :class="{ active: filters.heatmapAgg === 'avg' }"
                @click="filters.heatmapAgg = 'avg'"
              >
                均值
              </button>
            </div>
          </div>
        </div>

        <div ref="heatmapChartRef" class="heatmap-box"></div>

        <div class="hm-legend">
          <span>点击趋势柱或热力格均可下钻到原始日志行</span>
          <span class="hm-scale">
            <span>低</span>
            <span class="hm-dot" style="background:var(--h0)"></span>
            <span class="hm-dot" style="background:var(--h1)"></span>
            <span class="hm-dot" style="background:var(--h2)"></span>
            <span class="hm-dot" style="background:var(--h3)"></span>
            <span class="hm-dot" style="background:var(--h4)"></span>
            <span class="hm-dot" style="background:var(--h5)"></span>
            <span>高</span>
          </span>
        </div>
      </article>

      <LiveTail :max-rows="10" compact />
    </div>

    <!-- Row 5: Local Data Sources Summary -->
    <div class="sources-section">
      <div class="section-bar">
        <span class="section-label">
          本地数据源状态
          <span v-if="health" class="health-inline">
            · DuckDB V{{ health.schemaVersion }} · {{ totalSourceErrors > 0 ? `${formatInteger(totalSourceErrors)} 行解析跳过/异常` : '运行正常' }}
          </span>
        </span>
        <RouterLink class="link-action" to="/sources">查看详情与重新扫描 →</RouterLink>
      </div>
      <div class="sources-grid">
        <article v-for="s in sources" :key="s.module" class="card source-card">
          <div class="source-top">
            <span class="source-name mono">{{ s.module }}</span>
            <span class="source-state" :class="s.enabled ? 'active' : 'idle'">
              <span class="state-dot"></span>
              {{ s.enabled ? (s.db ? '只读轮询' : '监听中') : '已禁用' }}
            </span>
          </div>
          <div class="source-path mono" :title="s.db || (s.roots && s.roots.join(', '))">
            {{ s.db || (s.roots && s.roots[0]) || '未配置路径' }}
          </div>
          <div class="source-stats">
            <div>
              <div class="sk">事件</div>
              <div class="sv">{{ formatInteger(s.parsedEvents) }}</div>
            </div>
            <div>
              <div class="sk">文件</div>
              <div class="sv">{{ formatInteger(s.totalFiles) }}</div>
            </div>
            <div>
              <div class="sk">解析异常</div>
              <div class="sv" :class="{ warn: s.parseErrors > 0 }">{{ formatInteger(s.parseErrors) }}</div>
            </div>
          </div>
        </article>
      </div>
    </div>
  </section>
</template>

<style scoped>
.overview-page {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.page-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}

.page-title {
  margin: 0;
  font-size: 22px;
  font-weight: 680;
  letter-spacing: -0.025em;
  line-height: 1.25;
}

.page-sub {
  margin: 4px 0 0;
  font-size: 12.5px;
  color: var(--text3);
}

.controls {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.seg-group {
  display: inline-flex;
  align-items: center;
  background: var(--surface);
  border: 1px solid var(--border);
  border-radius: 9px;
  padding: 3px;
  box-shadow: var(--shadow);
}

.seg-btn {
  border: 0;
  background: transparent;
  color: var(--text2);
  padding: 6px 12px;
  border-radius: 6px;
  font-size: 12.5px;
  font-weight: 500;
}

.seg-btn.active {
  background: var(--brand-soft);
  color: var(--brand-text);
  font-weight: 600;
}

.filter-btn {
  height: 36px;
  padding: 0 13px;
  border-radius: 9px;
  border: 1px solid var(--border);
  background: var(--surface);
  color: var(--text);
  display: inline-flex;
  align-items: center;
  gap: 7px;
  font-size: 12.5px;
  font-weight: 500;
  box-shadow: var(--shadow);
}

.filter-btn.active {
  border-color: var(--brand);
  color: var(--brand-text);
}

.icon-btn {
  width: 36px;
  height: 36px;
  border-radius: 9px;
  border: 1px solid var(--border);
  background: var(--surface);
  color: var(--text2);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  box-shadow: var(--shadow);
}

.icon-btn:hover:not(:disabled) {
  color: var(--text);
  background: var(--hover);
}

.count-badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 19px;
  height: 19px;
  padding: 0 5px;
  border-radius: 999px;
  background: var(--brand-soft);
  color: var(--brand-text);
  font-size: 11px;
  font-weight: 600;
}

.primary-btn {
  height: 36px;
  padding: 0 15px;
  border-radius: 9px;
  border: 0;
  background: var(--brand);
  color: #ffffff;
  display: inline-flex;
  align-items: center;
  gap: 7px;
  font-size: 12.5px;
  font-weight: 600;
}

.primary-btn:hover:not(:disabled) {
  background: var(--brand-hover);
}

.primary-btn:disabled {
  opacity: 0.65;
  cursor: not-allowed;
}

.error-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 14px;
  border-radius: 10px;
  background: var(--badge-red-bg);
  color: var(--badge-red-fg);
  font-size: 12.5px;
}

.link-btn {
  border: 0;
  background: transparent;
  color: var(--brand-text);
  font-weight: 600;
  font-size: 12px;
  padding: 0;
}

.card {
  background: var(--surface);
  border: 1px solid var(--border);
  border-radius: 12px;
  box-shadow: var(--shadow);
}

.kpi-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 16px;
}

.kpi-grid.is-loading {
  opacity: 0.72;
}

@media (max-width: 960px) {
  .kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

.kpi-card {
  --accent: var(--text2);
  --accent-soft: var(--chip);
  position: relative;
  overflow: hidden;
  padding: 16px 18px 15px;
  display: flex;
  flex-direction: column;
  gap: 12px;
  transition: border-color 0.15s ease, box-shadow 0.15s ease;
}

.kpi-card::before {
  content: '';
  position: absolute;
  left: 0;
  right: 0;
  top: 0;
  height: 2px;
  background: var(--accent);
  opacity: 0;
  transition: opacity 0.15s ease;
}

.kpi-card.accent-ink { --accent: var(--text); --accent-soft: var(--chip); }
.kpi-card.accent-in { --accent: var(--in); --accent-soft: var(--badge-blue-bg); }
.kpi-card.accent-out { --accent: var(--out); --accent-soft: var(--badge-green-bg); }
.kpi-card.accent-cost { --accent: var(--cost); --accent-soft: var(--cost-soft); }

.kpi-card.clickable {
  cursor: pointer;
}

.kpi-card.clickable:hover {
  border-color: var(--border2);
}

.kpi-card.selected {
  border-color: var(--border2);
  box-shadow: var(--shadow-pop);
}

.kpi-card.selected::before {
  opacity: 1;
}

.kpi-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.kpi-label {
  font-size: 12.5px;
  color: var(--text2);
  font-weight: 500;
}

.kpi-icon {
  width: 26px;
  height: 26px;
  border-radius: 7px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.kpi-icon {
  background: var(--accent-soft);
  color: var(--accent);
}

.kpi-mid {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 10px;
}

.kpi-value {
  font-size: 30px;
  font-weight: 650;
  letter-spacing: -0.035em;
  line-height: 1.1;
  font-variant-numeric: tabular-nums;
}

.kpi-unit,
.kpi-affix {
  font-size: 0.6em;
  font-weight: 550;
  color: var(--text3);
  letter-spacing: 0;
}

.kpi-unit {
  margin-left: 2px;
}

.kpi-affix {
  margin-right: 1px;
}

.kpi-skel {
  font-size: 26px;
}

.kpi-foot {
  font-size: 12px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}

.delta-up {
  color: var(--delta-up);
  font-weight: 600;
}

.delta-down {
  color: var(--delta-down);
  font-weight: 600;
}

.delta-neutral {
  color: var(--text);
  font-weight: 600;
}

.delta-muted,
.delta-label {
  color: var(--text3);
  font-weight: 400;
}

.kpi-hint {
  color: var(--text3);
  font-size: 11.5px;
}

.unpriced-badge {
  font-size: 11.5px;
  font-weight: 600;
  color: var(--badge-amber-fg);
  background: var(--badge-amber-bg);
  padding: 1px 7px;
  border-radius: 999px;
}

.main-grid {
  display: grid;
  grid-template-columns: 1.82fr 1fr;
  gap: 16px;
}

@media (max-width: 1024px) {
  .main-grid {
    grid-template-columns: 1fr;
  }
}

.panel {
  padding: 20px 22px;
  display: flex;
  flex-direction: column;
}

.panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 12px;
}

.panel-head.wrap {
  flex-wrap: wrap;
}

.panel-title-group {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.panel-title {
  margin: 0;
  font-size: 14px;
  font-weight: 620;
  letter-spacing: -0.01em;
}

.panel-sub {
  font-size: 12px;
  color: var(--text3);
}

.inline-sub {
  margin: 3px 0 0;
}

.panel-right-tools,
.trend-toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.mini-tabs {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  flex-wrap: wrap;
}

.mini-tab {
  border: 0;
  background: transparent;
  color: var(--text3);
  padding: 3px 8px;
  border-radius: 6px;
  font-size: 12px;
  font-weight: 500;
}

.mini-tab:hover {
  background: var(--hover);
  color: var(--text);
}

.mini-tab.active {
  background: var(--brand-soft);
  color: var(--brand-text);
  font-weight: 600;
}

.mini-seg {
  display: inline-flex;
  background: var(--subtle);
  border: 1px solid var(--border);
  border-radius: 7px;
  padding: 2px;
}

.mini-seg-btn {
  border: 0;
  background: transparent;
  color: var(--text2);
  padding: 3px 9px;
  border-radius: 5px;
  font-size: 11.5px;
}

.mini-seg-btn.active {
  background: var(--surface);
  color: var(--brand-text);
  font-weight: 600;
  box-shadow: 0 1px 2px rgba(15, 23, 42, 0.08);
}

.pill-toggle {
  border: 1px solid var(--border);
  background: var(--subtle);
  color: var(--text2);
  padding: 4px 10px;
  border-radius: 7px;
  font-size: 11.5px;
  font-weight: 500;
}

.pill-toggle.active {
  background: var(--brand-soft);
  border-color: var(--brand);
  color: var(--brand-text);
  font-weight: 600;
}

.link-action {
  font-size: 12.5px;
  font-weight: 500;
  color: var(--brand-text);
}

.legend {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 14px;
  font-size: 11.5px;
  color: var(--text2);
  margin-bottom: 4px;
}

.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.sq {
  width: 9px;
  height: 9px;
  border-radius: 2px;
  display: inline-block;
}

.dash {
  width: 15px;
  border-top: 2px dashed var(--crit);
  display: inline-block;
}

.dash-muted {
  width: 15px;
  border-top: 2px dashed var(--text3);
  display: inline-block;
}

.chart-box {
  width: 100%;
  height: 270px;
}

.heatmap-box {
  width: 100%;
  height: 218px;
}

.empty-state {
  min-height: 240px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  color: var(--text3);
}

.empty-state.compact {
  min-height: 140px;
}

.model-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  flex: 1;
  justify-content: center;
}

.model-list.scrollable {
  justify-content: flex-start;
  max-height: 280px;
  overflow-y: auto;
  padding-right: 4px;
}

.other-link {
  color: var(--brand-text);
}

.foot-left {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.model-row-wrap {
  display: flex;
  align-items: center;
  gap: 4px;
  border: 1px solid transparent;
  border-radius: 8px;
  padding-right: 4px;
}

.model-row-wrap:hover {
  background: var(--hover);
}

.model-row-wrap.selected {
  background: var(--brand-soft);
  border-color: var(--brand);
}

.model-row {
  flex: 1;
  min-width: 0;
  border: 0;
  background: transparent;
  padding: 5px 6px;
  border-radius: 8px;
  display: grid;
  grid-template-columns: 132px minmax(0, 1fr) 46px;
  align-items: center;
  gap: 10px;
  text-align: left;
}

.model-row:disabled {
  cursor: default;
}

.drill-mini-btn {
  width: 22px;
  height: 22px;
  border: 1px solid transparent;
  border-radius: 5px;
  background: transparent;
  color: var(--text3);
  font-size: 11px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.drill-mini-btn:hover {
  background: var(--surface);
  border-color: var(--border);
  color: var(--brand-text);
}

.plain-item-btn {
  border: 0;
  background: transparent;
  padding: 0;
  text-align: left;
  color: inherit;
  min-width: 0;
}

.split-grid {
  display: grid;
  grid-template-columns: 1.45fr 1fr;
  gap: 16px;
}

@media (max-width: 1024px) {
  .split-grid {
    grid-template-columns: 1fr;
  }
}

.model-name {
  font-size: 12px;
  font-weight: 500;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.bar-track {
  height: 8px;
  border-radius: 999px;
  background: var(--track);
  overflow: hidden;
}

.bar-track.thin {
  height: 6px;
}

.bar-fill {
  height: 100%;
  border-radius: 999px;
}

.model-pct {
  text-align: right;
  font-size: 12px;
  color: var(--text2);
}

.panel-foot {
  margin-top: 16px;
  padding-top: 12px;
  border-top: 1px solid var(--divider);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 12px;
  color: var(--text3);
}

.panel-foot.push-bottom {
  margin-top: auto;
}

.panel-foot strong {
  color: var(--text);
}

.three-grid {
  display: grid;
  grid-template-columns: 1.1fr 1.05fr 1.1fr;
  gap: 16px;
}

@media (max-width: 1024px) {
  .three-grid {
    grid-template-columns: 1fr;
  }
}

.module-list,
.project-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  margin-bottom: 14px;
}

.project-list.scrollable {
  max-height: 240px;
  overflow-y: auto;
  padding-right: 4px;
}

.module-item,
.project-item {
  width: 100%;
  border: 1px solid transparent;
  background: transparent;
  padding: 6px 8px;
  border-radius: 8px;
  display: flex;
  flex-direction: column;
  gap: 6px;
  text-align: left;
}

.module-item:hover,
.project-item:hover {
  background: var(--hover);
}

.module-item.selected,
.project-item.selected {
  background: var(--brand-soft);
  border-color: var(--brand);
}

.module-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 12.5px;
}

.project-name {
  font-weight: 500;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.module-meta {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  color: var(--text2);
  font-size: 12px;
  flex-shrink: 0;
}

.seg-bar {
  height: 6px;
  border-radius: 999px;
  background: var(--track);
  display: flex;
  overflow: hidden;
  gap: 1px;
}

.cache-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
  margin-bottom: 14px;
}

.mini-stat {
  background: var(--subtle);
  border: 1px solid var(--border);
  border-radius: 10px;
  padding: 12px 14px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.mini-stat .k {
  font-size: 11.5px;
  color: var(--text3);
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.mini-stat .kdot {
  width: 7px;
  height: 7px;
  border-radius: 2px;
  display: inline-block;
}

.mini-stat .meter {
  display: block;
  height: 4px;
  border-radius: 999px;
  background: var(--track);
  overflow: hidden;
  margin: 2px 0 1px;
}

.mini-stat .meter > span {
  display: block;
  height: 100%;
  border-radius: inherit;
  background: var(--cr);
  transition: width 0.3s ease;
}

.mini-stat .v {
  font-size: 19px;
  font-weight: 700;
  color: var(--text);
}

.mini-stat .s {
  font-size: 11px;
  color: var(--text3);
}

.hm-legend {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 6px;
  font-size: 11.5px;
  color: var(--text3);
}

.hm-scale {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.hm-dot {
  width: 11px;
  height: 11px;
  border-radius: 3px;
  display: inline-block;
}

.sources-section {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.section-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.section-label {
  font-size: 13.5px;
  font-weight: 650;
}

.health-inline {
  font-size: 12px;
  font-weight: 400;
  color: var(--text3);
}

.sources-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
}

@media (max-width: 960px) {
  .sources-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

.source-card {
  padding: 14px 16px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.source-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.source-name {
  font-size: 12.5px;
  font-weight: 650;
}

.source-state {
  font-size: 11.5px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.source-state.active {
  color: var(--badge-green-fg);
}

.source-state.idle {
  color: var(--text3);
}

.state-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
}

.source-path {
  font-size: 11px;
  color: var(--text3);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.source-stats {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 6px;
  padding-top: 8px;
  border-top: 1px solid var(--divider);
}

.source-stats .sk {
  font-size: 10.5px;
  color: var(--text3);
}

.source-stats .sv {
  font-size: 12.5px;
  font-weight: 600;
}

.source-stats .sv.warn {
  color: var(--badge-amber-fg);
}
</style>

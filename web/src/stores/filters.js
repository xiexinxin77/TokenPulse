import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { formatBeijingDate, resolveDateRange } from '../utils/format'

const VALID_RANGES = new Set(['today', '24h', '7d', '30d', '90d', 'custom'])
const VALID_SUBAGENTS = new Set(['all', 'main', 'subagent'])
const VALID_METRICS = new Set(['tokens', 'inputUncached', 'output', 'cacheRead', 'cacheWrite', 'cost'])
const VALID_STACK_BY = new Set(['tokenType', 'module', 'model'])
const VALID_HEATMAP_AGG = new Set(['sum', 'avg'])
const VALID_HEATMAP_METRIC = new Set(['tokens', 'cost', 'requests'])
const VALID_BREAKDOWN_METRIC = new Set(['tokens', 'cost'])

function readSingle(raw) {
  if (Array.isArray(raw)) {
    return raw.length > 0 ? String(raw[0] || '') : ''
  }
  return raw === undefined || raw === null ? '' : String(raw)
}

function readList(raw) {
  const parts = Array.isArray(raw) ? raw : [raw]
  const seen = new Set()
  const out = []
  for (let i = 0; i < parts.length; i++) {
    const item = parts[i]
    if (item === undefined || item === null) {
      continue
    }
    const split = String(item).split(',')
    for (let j = 0; j < split.length; j++) {
      const trimmed = split[j].trim()
      if (trimmed && !seen.has(trimmed)) {
        seen.add(trimmed)
        out.push(trimmed)
      }
    }
  }
  return out
}

function defaultCustomDates(now) {
  const refDate = now instanceof Date ? now : new Date()
  const to = formatBeijingDate(refDate)
  const from = formatBeijingDate(new Date(refDate.getTime() - 29 * 24 * 60 * 60 * 1000))
  return { from, to }
}

export function parseFiltersFromQuery(query, now) {
  const q = query || {}
  let rangeRaw = readSingle(q.range).trim()
  if (rangeRaw === '1d') {
    rangeRaw = 'today'
  }
  const range = VALID_RANGES.has(rangeRaw) ? rangeRaw : '30d'

  const defaults = defaultCustomDates(now)
  const fromRaw = readSingle(q.from).trim()
  const toRaw = readSingle(q.to).trim()
  const customFrom = /^\d{4}-\d{2}-\d{2}$/.test(fromRaw) ? fromRaw : defaults.from
  const customTo = /^\d{4}-\d{2}-\d{2}$/.test(toRaw) ? toRaw : defaults.to

  const subRaw = readSingle(q.subagent).trim().toLowerCase()
  const subagent = VALID_SUBAGENTS.has(subRaw) ? subRaw : 'all'

  const metricRaw = readSingle(q.metric).trim()
  const metric = VALID_METRICS.has(metricRaw) ? metricRaw : 'tokens'

  const stackRaw = readSingle(q.stackBy).trim()
  const stackBy = VALID_STACK_BY.has(stackRaw) ? stackRaw : 'tokenType'

  const compareRaw = readSingle(q.compare).trim().toLowerCase()
  const compare = compareRaw === '1' || compareRaw === 'true' || compareRaw === 'prev'

  const hmAggRaw = readSingle(q.hmAgg).trim().toLowerCase()
  const heatmapAgg = VALID_HEATMAP_AGG.has(hmAggRaw) ? hmAggRaw : 'sum'

  const hmMetricRaw = readSingle(q.hmMetric).trim().toLowerCase()
  const heatmapMetric = VALID_HEATMAP_METRIC.has(hmMetricRaw) ? hmMetricRaw : 'tokens'

  const bdMetricRaw = readSingle(q.bdMetric).trim().toLowerCase()
  const breakdownMetric = VALID_BREAKDOWN_METRIC.has(bdMetricRaw) ? bdMetricRaw : 'tokens'

  const budgetRaw = readSingle(q.budget).trim()
  const parsedBudget = budgetRaw ? Number(budgetRaw) : NaN
  const dailyBudgetM = Number.isFinite(parsedBudget) && parsedBudget > 0 ? parsedBudget : null

  return {
    range,
    customFrom,
    customTo,
    modules: readList(q.modules),
    models: readList(q.models),
    projects: readList(q.projects),
    subagent,
    metric,
    stackBy,
    compare,
    heatmapAgg,
    heatmapMetric,
    breakdownMetric,
    dailyBudgetM
  }
}

export function serializeFiltersToQuery(state) {
  const query = {}
  if (state.range && state.range !== '30d') {
    query.range = state.range
  }
  if (state.range === 'custom') {
    if (state.customFrom) {
      query.from = state.customFrom
    }
    if (state.customTo) {
      query.to = state.customTo
    }
  }
  if (state.modules && state.modules.length > 0) {
    query.modules = state.modules.join(',')
  }
  if (state.models && state.models.length > 0) {
    query.models = state.models.join(',')
  }
  if (state.projects && state.projects.length > 0) {
    query.projects = state.projects.join(',')
  }
  if (state.subagent && state.subagent !== 'all') {
    query.subagent = state.subagent
  }
  if (state.metric && state.metric !== 'tokens') {
    query.metric = state.metric
  }
  if (state.stackBy && state.stackBy !== 'tokenType') {
    query.stackBy = state.stackBy
  }
  if (state.compare) {
    query.compare = '1'
  }
  if (state.heatmapAgg && state.heatmapAgg !== 'sum') {
    query.hmAgg = state.heatmapAgg
  }
  if (state.heatmapMetric && state.heatmapMetric !== 'tokens') {
    query.hmMetric = state.heatmapMetric
  }
  if (state.breakdownMetric && state.breakdownMetric !== 'tokens') {
    query.bdMetric = state.breakdownMetric
  }
  if (typeof state.dailyBudgetM === 'number' && state.dailyBudgetM > 0) {
    query.budget = String(state.dailyBudgetM)
  }
  return query
}

export function queryKey(query) {
  const q = query || {}
  const keys = Object.keys(q).sort()
  return keys.map((k) => `${k}=${readSingle(q[k])}`).join('&')
}

export const useFiltersStore = defineStore('filters', () => {
  const initial = parseFiltersFromQuery({})

  const range = ref(initial.range)
  const customFrom = ref(initial.customFrom)
  const customTo = ref(initial.customTo)
  const modules = ref(initial.modules)
  const models = ref(initial.models)
  const projects = ref(initial.projects)
  const subagent = ref(initial.subagent)
  const metric = ref(initial.metric)
  const stackBy = ref(initial.stackBy)
  const compare = ref(initial.compare)
  const heatmapAgg = ref(initial.heatmapAgg)
  const heatmapMetric = ref(initial.heatmapMetric)
  const breakdownMetric = ref(initial.breakdownMetric)
  const dailyBudgetM = ref(initial.dailyBudgetM)

  const activeFilterCount = computed(() => {
    return modules.value.length
      + models.value.length
      + projects.value.length
      + (subagent.value !== 'all' ? 1 : 0)
  })

  function snapshot() {
    return {
      range: range.value,
      customFrom: customFrom.value,
      customTo: customTo.value,
      modules: modules.value,
      models: models.value,
      projects: projects.value,
      subagent: subagent.value,
      metric: metric.value,
      stackBy: stackBy.value,
      compare: compare.value,
      heatmapAgg: heatmapAgg.value,
      heatmapMetric: heatmapMetric.value,
      breakdownMetric: breakdownMetric.value,
      dailyBudgetM: dailyBudgetM.value
    }
  }

  function applyQuery(query) {
    const parsed = parseFiltersFromQuery(query)
    range.value = parsed.range
    customFrom.value = parsed.customFrom
    customTo.value = parsed.customTo
    modules.value = parsed.modules
    models.value = parsed.models
    projects.value = parsed.projects
    subagent.value = parsed.subagent
    metric.value = parsed.metric
    stackBy.value = parsed.stackBy
    compare.value = parsed.compare
    heatmapAgg.value = parsed.heatmapAgg
    heatmapMetric.value = parsed.heatmapMetric
    breakdownMetric.value = parsed.breakdownMetric
    dailyBudgetM.value = parsed.dailyBudgetM
  }

  function toQuery() {
    return serializeFiltersToQuery(snapshot())
  }

  function resolveRange(now) {
    return resolveDateRange(range.value, customFrom.value, customTo.value, now)
  }

  function buildApiParams(now) {
    const resolved = resolveRange(now)
    const params = {
      from: resolved.from,
      to: resolved.to
    }
    if (modules.value.length > 0) {
      params.modules = modules.value.join(',')
    }
    if (models.value.length > 0) {
      params.models = models.value.join(',')
    }
    if (projects.value.length > 0) {
      params.projects = projects.value.join(',')
    }
    if (subagent.value !== 'all') {
      params.subagent = subagent.value
    }
    return { params, resolved }
  }

  function toggleInList(targetRef, item) {
    const idx = targetRef.value.indexOf(item)
    if (idx >= 0) {
      targetRef.value = targetRef.value.filter((v) => v !== item)
    } else {
      targetRef.value = targetRef.value.concat([item])
    }
  }

  function toggleModule(mod) {
    toggleInList(modules, mod)
  }

  function toggleModel(model) {
    toggleInList(models, model)
  }

  function toggleProject(project) {
    toggleInList(projects, project)
  }

  function setCustomRange(fromDate, toDate) {
    if (fromDate) {
      customFrom.value = fromDate
    }
    if (toDate) {
      customTo.value = toDate
    }
    range.value = 'custom'
  }

  function setDailyBudgetM(val) {
    if (val === null || val === undefined || val === '') {
      dailyBudgetM.value = null
      return
    }
    const num = Number(val)
    dailyBudgetM.value = Number.isFinite(num) && num > 0 ? num : null
  }

  function resetDimensionFilters() {
    modules.value = []
    models.value = []
    projects.value = []
    subagent.value = 'all'
  }

  return {
    range,
    customFrom,
    customTo,
    modules,
    models,
    projects,
    subagent,
    metric,
    stackBy,
    compare,
    heatmapAgg,
    heatmapMetric,
    breakdownMetric,
    dailyBudgetM,
    activeFilterCount,
    snapshot,
    applyQuery,
    toQuery,
    resolveRange,
    buildApiParams,
    toggleModule,
    toggleModel,
    toggleProject,
    setCustomRange,
    setDailyBudgetM,
    resetDimensionFilters
  }
})

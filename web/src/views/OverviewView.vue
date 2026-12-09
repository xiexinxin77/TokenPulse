<script setup>
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { apiGet } from '../api/client'
import { useChart } from '../composables/useChart'
import { buildTrendOption } from '../charts/trendOption'
import { useThemeStore } from '../stores/theme'

const theme = useThemeStore()
const health = ref(null)
const healthError = ref('')
const activeRange = ref('30d')
const showDemo = ref(true)
const chartRef = ref(null)
const { setOption } = useChart(chartRef)

const ranges = [
  { id: '30d', label: '近 30 天', subtitle: '2026-11-10 至 2026-12-09（30 天）' },
  { id: '7d', label: '近 7 天', subtitle: '2026-12-03 至 2026-12-09（7 天）' },
  { id: '1d', label: '今日', subtitle: '2026-12-09 00:00 至当前' },
  { id: 'custom', label: '自定义', subtitle: '2026-11-10 至 2026-12-09' }
]

const demo30d = [
  { label: '11/10', input: 2.8, output: 1.4 },
  { label: '11/11', input: 2.7, output: 1.35 },
  { label: '11/12', input: 2.8, output: 1.4 },
  { label: '11/13', input: 2.9, output: 1.45 },
  { label: '11/14', input: 2.1, output: 1.0 },
  { label: '11/15', input: 2.2, output: 1.05 },
  { label: '11/16', input: 2.85, output: 1.4 },
  { label: '11/17', input: 2.9, output: 1.45 },
  { label: '11/18', input: 2.8, output: 1.4 },
  { label: '11/19', input: 3.1, output: 1.5 },
  { label: '11/20', input: 2.85, output: 1.4 },
  { label: '11/21', input: 2.15, output: 1.05 },
  { label: '11/22', input: 2.1, output: 1.0 },
  { label: '11/23', input: 3.1, output: 1.5 },
  { label: '11/24', input: 3.0, output: 1.48 },
  { label: '11/25', input: 3.15, output: 1.5 },
  { label: '11/26', input: 3.3, output: 1.55 },
  { label: '11/27', input: 3.0, output: 1.45 },
  { label: '11/28', input: 2.25, output: 1.1 },
  { label: '11/29', input: 2.35, output: 1.15 },
  { label: '11/30', input: 3.25, output: 1.58 },
  { label: '12/01', input: 3.1, output: 1.45 },
  { label: '12/02', input: 3.45, output: 1.62 },
  { label: '12/03', input: 3.3, output: 1.55 },
  { label: '12/04', input: 4.1, output: 2.05 },
  { label: '12/05', input: 2.45, output: 1.2 },
  { label: '12/06', input: 2.35, output: 1.15 },
  { label: '12/07', input: 3.25, output: 1.58 },
  { label: '12/08', input: 3.25, output: 1.58 },
  { label: '12/09', input: 3.42, output: 1.66 }
]

const demoModels = [
  { name: 'Claude Sonnet', pct: 34.2, barWidth: 82, colorVar: 'var(--in)' },
  { name: 'GPT-5 Codex', pct: 24.6, barWidth: 60, colorVar: 'var(--out)' },
  { name: 'Claude Opus', pct: 18.3, barWidth: 45, colorVar: 'var(--warn)' },
  { name: 'Gemini 4 Pro', pct: 12.1, barWidth: 30, colorVar: 'var(--crit)' },
  { name: 'Claude Haiku', pct: 7.4, barWidth: 19, colorVar: 'var(--slate)' },
  { name: '其他模型', pct: 3.4, barWidth: 9, colorVar: 'var(--neutral-bar)' }
]

const activeRangeMeta = computed(() => {
  return ranges.find((r) => r.id === activeRange.value) || ranges[0]
})

const trendPoints = computed(() => {
  if (!showDemo.value) {
    return []
  }
  if (activeRange.value === '7d') {
    return demo30d.slice(-7)
  }
  if (activeRange.value === '1d') {
    return demo30d.slice(-1)
  }
  return demo30d
})

const kpis = computed(() => {
  if (!showDemo.value) {
    return {
      total: '0',
      input: '0',
      output: '0',
      cost: '¥0.00',
      delta: '待接入采集',
      costDelta: '待接入采集'
    }
  }
  if (activeRange.value === '7d') {
    return {
      total: '33.6M',
      input: '22.3M',
      output: '11.3M',
      cost: '¥926.40',
      delta: '↑ +18.2%',
      costDelta: '↑ +19.0%'
    }
  }
  if (activeRange.value === '1d') {
    return {
      total: '5.1M',
      input: '3.4M',
      output: '1.7M',
      cost: '¥141.20',
      delta: '↑ +6.4%',
      costDelta: '↑ +5.8%'
    }
  }
  return {
    total: '128.4M',
    input: '86.2M',
    output: '42.2M',
    cost: '¥3,538.25',
    delta: '↑ +23.9%',
    costDelta: '↑ +24.1%'
  }
})

const modelRows = computed(() => (showDemo.value ? demoModels : []))

function readCssPalette() {
  if (typeof window === 'undefined') {
    return {}
  }
  const cs = window.getComputedStyle(document.documentElement)
  const get = (name) => cs.getPropertyValue(name).trim()
  return {
    in: get('--in'),
    out: get('--out'),
    alert: get('--crit'),
    alertSoft: get('--alert-soft-bar'),
    gridLine: get('--grid-line'),
    text3: get('--text3'),
    surface: get('--surface'),
    border: get('--border'),
    text: get('--text')
  }
}

async function renderChart() {
  await nextTick()
  const option = buildTrendOption(trendPoints.value, readCssPalette(), 6.0)
  setOption(option)
}

watch([trendPoints, () => theme.mode], () => {
  renderChart()
})

onMounted(async () => {
  renderChart()
  try {
    health.value = await apiGet('/health')
  } catch (err) {
    healthError.value = err && err.message ? err.message : '无法连接本地后端服务'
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
          统计范围 {{ activeRangeMeta.subtitle }} · 固定北京时间 ({{ health ? health.timezone : 'Asia/Shanghai' }})
        </p>
      </div>

      <div class="controls">
        <div class="seg-group" role="group" aria-label="时间范围">
          <button
            v-for="r in ranges"
            :key="r.id"
            type="button"
            class="seg-btn"
            :class="{ active: activeRange === r.id }"
            @click="activeRange = r.id"
          >
            {{ r.label }}
          </button>
        </div>

        <button type="button" class="filter-btn" @click="showDemo = !showDemo">
          {{ showDemo ? '示意预览中' : '当前为空态' }}
          <span class="count-badge">{{ showDemo ? modelRows.length : 0 }}</span>
        </button>

        <button type="button" class="primary-btn" disabled title="接入真实数据后可用">
          导出报表
        </button>
      </div>
    </div>

    <!-- Demo Notice Strip -->
    <div v-if="showDemo" class="demo-banner">
      <span>当前展示 M0 首页布局示意数据，接入 M1–M3 日志采集后自动切换为本机真实统计。</span>
      <button type="button" class="link-btn" @click="showDemo = false">切换真实空态</button>
    </div>

    <!-- Row 1: 4 Hero KPI Cards -->
    <div class="kpi-grid">
      <article class="card kpi-card">
        <div class="kpi-top">
          <span class="kpi-label">总 Token 用量</span>
          <span class="kpi-icon blue" aria-hidden="true">
            <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><polygon points="12 2 2 7 12 12 22 7 12 2" /><polyline points="2 17 12 22 22 17" /><polyline points="2 12 12 17 22 12" /></svg>
          </span>
        </div>
        <strong class="kpi-value">{{ kpis.total }}</strong>
        <div class="kpi-foot">
          <span :class="showDemo ? 'delta-up' : 'delta-muted'">{{ kpis.delta }}</span>
          <span v-if="showDemo" class="delta-label">较上一周期</span>
        </div>
      </article>

      <article class="card kpi-card">
        <div class="kpi-top">
          <span class="kpi-label">输入 Token (Prompt)</span>
          <span class="kpi-icon green" aria-hidden="true">
            <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><line x1="5" y1="12" x2="19" y2="12" /><polyline points="12 5 19 12 12 19" /></svg>
          </span>
        </div>
        <strong class="kpi-value">{{ kpis.input }}</strong>
        <div class="kpi-foot">
          <span :class="showDemo ? 'delta-up' : 'delta-muted'">{{ kpis.delta }}</span>
          <span v-if="showDemo" class="delta-label">较上一周期</span>
        </div>
      </article>

      <article class="card kpi-card">
        <div class="kpi-top">
          <span class="kpi-label">输出 Token (Completion)</span>
          <span class="kpi-icon amber" aria-hidden="true">
            <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><line x1="5" y1="12" x2="19" y2="12" /><polyline points="12 5 19 12 12 19" /></svg>
          </span>
        </div>
        <strong class="kpi-value">{{ kpis.output }}</strong>
        <div class="kpi-foot">
          <span :class="showDemo ? 'delta-up' : 'delta-muted'">{{ kpis.delta }}</span>
          <span v-if="showDemo" class="delta-label">较上一周期</span>
        </div>
      </article>

      <article class="card kpi-card">
        <div class="kpi-top">
          <span class="kpi-label">预估费用</span>
          <span class="kpi-icon red" aria-hidden="true">
            <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M6 4l6 8 6-8" /><line x1="12" y1="12" x2="12" y2="21" /><line x1="7" y1="14" x2="17" y2="14" /><line x1="7" y1="18" x2="17" y2="18" /></svg>
          </span>
        </div>
        <strong class="kpi-value">{{ kpis.cost }}</strong>
        <div class="kpi-foot">
          <span :class="showDemo ? 'delta-up' : 'delta-muted'">{{ kpis.costDelta }}</span>
          <span v-if="showDemo" class="delta-label">较上一周期</span>
        </div>
      </article>
    </div>

    <!-- Row 2: Main 2-Column Analytics -->
    <div class="main-grid">
      <article class="card panel">
        <div class="panel-head">
          <h2 class="panel-title">Token 用量趋势（按天）</h2>
          <div class="legend">
            <span class="legend-item"><span class="sq" style="background:var(--in)"></span>输入 Token</span>
            <span class="legend-item"><span class="sq" style="background:var(--out)"></span>输出 Token</span>
            <span class="legend-item"><span class="dash"></span>日预算上限 6.0M</span>
          </div>
        </div>
        <div v-show="showDemo" ref="chartRef" class="chart-box"></div>
        <div v-if="!showDemo" class="empty-state">
          <p>暂无采集数据，完成 M1 采集模块后将自动展示按天趋势柱状图。</p>
          <button type="button" class="link-btn" @click="showDemo = true">恢复示意预览</button>
        </div>
      </article>

      <article class="card panel">
        <div class="panel-head">
          <h2 class="panel-title">各模型用量占比</h2>
          <RouterLink class="link-action" to="/pricing">查看全部</RouterLink>
        </div>

        <div v-if="modelRows.length" class="model-list">
          <div v-for="m in modelRows" :key="m.name" class="model-row">
            <span class="model-name">{{ m.name }}</span>
            <div class="bar-track">
              <div class="bar-fill" :style="{ width: `${m.barWidth}%`, background: m.colorVar }"></div>
            </div>
            <span class="model-pct">{{ m.pct.toFixed(1) }}%</span>
          </div>
        </div>
        <div v-else class="empty-state">
          <p>暂无模型用量记录</p>
        </div>

        <div class="panel-foot">
          <span>共 {{ modelRows.length }} 个模型在用</span>
          <span>合计 <strong>{{ kpis.total }}</strong></span>
        </div>
      </article>
    </div>

    <!-- Local Engine Health Strip -->
    <article class="card health-card">
      <div class="health-head">
        <span class="health-title">本地运行状态</span>
        <span class="health-badge" :class="{ ok: health && health.status === 'ok', err: !!healthError }">
          {{ healthError ? '后端未连接' : (health ? `运行正常 · DuckDB V${health.schemaVersion}` : '检查中...') }}
        </span>
      </div>
      <div v-if="health && health.tables" class="table-chips">
        <span v-for="t in health.tables" :key="t" class="chip mono">{{ t }}</span>
      </div>
      <p v-else-if="healthError" class="err-msg">{{ healthError }}</p>
    </article>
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
  font-size: 23px;
  font-weight: 700;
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
  padding: 6px 13px;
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
  font-size: 12.5px;
  font-weight: 600;
}

.primary-btn:disabled {
  opacity: 0.72;
  cursor: not-allowed;
}

.demo-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 9px 14px;
  border-radius: 9px;
  background: var(--brand-soft);
  color: var(--brand-text);
  font-size: 12px;
}

.link-btn {
  border: 0;
  background: transparent;
  color: var(--brand-text);
  font-weight: 600;
  padding: 0;
}

.card {
  background: var(--surface);
  border: 1px solid var(--border);
  border-radius: 13px;
  box-shadow: var(--shadow);
}

.kpi-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 16px;
}

@media (max-width: 960px) {
  .kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

.kpi-card {
  padding: 20px 22px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.kpi-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.kpi-label {
  font-size: 13px;
  color: var(--text2);
  font-weight: 500;
}

.kpi-icon {
  width: 28px;
  height: 28px;
  border-radius: 8px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.kpi-icon.blue { background: var(--badge-blue-bg); color: var(--badge-blue-fg); }
.kpi-icon.green { background: var(--badge-green-bg); color: var(--badge-green-fg); }
.kpi-icon.amber { background: var(--badge-amber-bg); color: var(--badge-amber-fg); }
.kpi-icon.red { background: var(--badge-red-bg); color: var(--badge-red-fg); }

.kpi-value {
  font-size: 31px;
  font-weight: 700;
  letter-spacing: -0.03em;
  line-height: 1.1;
}

.kpi-foot {
  font-size: 12px;
  display: flex;
  align-items: center;
  gap: 5px;
}

.delta-up {
  color: var(--cost);
  font-weight: 600;
}

.delta-muted,
.delta-label {
  color: var(--text3);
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
  margin-bottom: 14px;
}

.panel-title {
  margin: 0;
  font-size: 15px;
  font-weight: 650;
}

.link-action {
  font-size: 12.5px;
  font-weight: 500;
  color: var(--brand-text);
}

.legend {
  display: flex;
  align-items: center;
  gap: 14px;
  font-size: 12px;
  color: var(--text2);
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
  width: 16px;
  border-top: 2px dashed var(--crit);
  display: inline-block;
}

.chart-box {
  width: 100%;
  height: 270px;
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

.model-list {
  display: flex;
  flex-direction: column;
  gap: 17px;
  flex: 1;
  justify-content: center;
}

.model-row {
  display: grid;
  grid-template-columns: 118px minmax(0, 1fr) 48px;
  align-items: center;
  gap: 12px;
}

.model-name {
  font-size: 13px;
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

.bar-fill {
  height: 100%;
  border-radius: 999px;
}

.model-pct {
  text-align: right;
  font-size: 12.5px;
  color: var(--text2);
}

.panel-foot {
  margin-top: 18px;
  padding-top: 14px;
  border-top: 1px solid var(--divider);
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
  color: var(--text3);
}

.panel-foot strong {
  color: var(--text);
}

.health-card {
  padding: 14px 18px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.health-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.health-title {
  font-size: 13px;
  font-weight: 600;
}

.health-badge {
  font-size: 12px;
  color: var(--text3);
}

.health-badge.ok {
  color: var(--good);
  font-weight: 600;
}

.health-badge.err {
  color: var(--crit);
  font-weight: 600;
}

.table-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.chip {
  font-size: 11.5px;
  color: var(--text2);
  background: var(--subtle);
  border: 1px solid var(--border);
  border-radius: 6px;
  padding: 3px 8px;
}

.err-msg {
  margin: 0;
  color: var(--crit);
  font-size: 12px;
}
</style>

<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { dismissAnomaly, fetchAnomalies } from '../api/dashboard'
import { useDrillStore } from '../stores/drill'
import { useFiltersStore } from '../stores/filters'
import { useLiveStore } from '../stores/live'
import { formatBeijingDateTime } from '../utils/format'

const router = useRouter()
const route = useRoute()
const drill = useDrillStore()
const filters = useFiltersStore()
const live = useLiveStore()

const severityFilter = ref('')
const includeDismissed = ref(false)
const items = ref([])
const coldStart = ref({ historyHours: 0, spikeReady: true, weekOverWeekReady: true })
const loading = ref(false)
const dismissingId = ref('')
const expanded = ref(false)

const visibleItems = computed(() => {
  return expanded.value ? items.value : items.value.slice(0, 6)
})

const severityLabel = (sev) => {
  if (sev === 'critical') return '严重'
  if (sev === 'warn') return '警告'
  return '提示'
}

const coldStartHint = computed(() => {
  if (!coldStart.value) {
    return ''
  }
  if (!coldStart.value.spikeReady) {
    return `数据积累中（已累计 ${coldStart.value.historyHours} 小时，满 72 小时启用小时突增检测，满 8 天启用周同比检测）`
  }
  if (!coldStart.value.weekOverWeekReady) {
    return `周同比规则数据积累中（已累计 ${Math.floor(coldStart.value.historyHours / 24)} 天，满 8 天启用）`
  }
  return ''
})

async function load() {
  loading.value = true
  try {
    const res = await fetchAnomalies({
      severity: severityFilter.value || undefined,
      includeDismissed: includeDismissed.value ? 'true' : 'false',
      limit: 50
    })
    items.value = res && Array.isArray(res.items) ? res.items : []
    if (res && res.coldStart) {
      coldStart.value = res.coldStart
    }
  } catch {
    // Keep previous state on transient network error
  } finally {
    loading.value = false
  }
}

async function handleDismiss(item) {
  if (!item || !item.anomalyId || dismissingId.value) {
    return
  }
  dismissingId.value = item.anomalyId
  try {
    await dismissAnomaly(item.anomalyId)
    if (includeDismissed.value) {
      item.dismissed = true
    } else {
      items.value = items.value.filter((x) => x.anomalyId !== item.anomalyId)
    }
  } finally {
    dismissingId.value = ''
  }
}

function handleDrill(item) {
  const d = item && item.drill ? item.drill : null
  if (!d) {
    return
  }
  if (d.type === 'requests') {
    const params = {}
    if (d.from) params.from = d.from
    if (d.to) params.to = d.to
    if (d.module) params.modules = d.module
    drill.openRequestsList(item.title, params)
    return
  }
  if (d.type === 'request' && d.eventId) {
    drill.openRequestDetail(d.eventId)
    return
  }
  if (d.type === 'overview' && d.day) {
    filters.setCustomRange(d.day, d.day)
    filters.metric = 'cost'
    if (d.stackBy) {
      filters.stackBy = d.stackBy
    }
    return
  }
  if (d.type === 'sessions') {
    router.push('/sessions')
    return
  }
  if (d.type === 'sources') {
    router.push('/sources')
    return
  }
  if (d.type === 'pricing') {
    router.push({ path: '/pricing', query: d.model ? { prefill: d.model } : {} })
  }
}

watch([severityFilter, includeDismissed], () => {
  load()
})

watch(
  () => live.lastAnomaly,
  () => {
    load()
  }
)

watch(
  () => live.aggregateVersion,
  () => {
    load()
  }
)

// The macOS app opens /overview?anomaly=<id> when a notification is clicked: drill into that anomaly once.
async function openLinkedAnomaly(anomalyId) {
  if (!anomalyId) {
    return
  }
  const query = { ...route.query }
  delete query.anomaly
  router.replace({ query })
  await load()
  const item = items.value.find((x) => x.anomalyId === anomalyId)
  if (item) {
    handleDrill(item)
  }
}

watch(
  () => route.query.anomaly,
  (anomalyId) => {
    openLinkedAnomaly(typeof anomalyId === 'string' ? anomalyId : '')
  }
)

onMounted(() => {
  const anomalyId = route.query.anomaly
  if (typeof anomalyId === 'string' && anomalyId) {
    openLinkedAnomaly(anomalyId)
  } else {
    load()
  }
})

// Backend descriptions embed raw integers (e.g. 1413571); add thousands separators for readability.
function prettyNumbers(text) {
  return String(text || '').replace(/(?<![\d.])\d{5,}(?![\d.])/g, (n) => Number(n).toLocaleString('en-US'))
}
</script>

<template>
  <article class="card panel anomaly-card">
    <div class="panel-head wrap">
      <div class="title-group">
        <h2 class="panel-title">异常检测</h2>
        <span class="count-pill" :class="{ alert: items.length > 0 }">
          {{ items.length }}
        </span>
        <span v-if="coldStartHint" class="cold-hint">{{ coldStartHint }}</span>
      </div>

      <div class="tools">
        <div class="mini-seg">
          <button
            type="button"
            class="mini-seg-btn"
            :class="{ active: severityFilter === '' }"
            @click="severityFilter = ''"
          >
            全部
          </button>
          <button
            type="button"
            class="mini-seg-btn"
            :class="{ active: severityFilter === 'critical' }"
            @click="severityFilter = 'critical'"
          >
            严重
          </button>
          <button
            type="button"
            class="mini-seg-btn"
            :class="{ active: severityFilter === 'warn' }"
            @click="severityFilter = 'warn'"
          >
            警告
          </button>
          <button
            type="button"
            class="mini-seg-btn"
            :class="{ active: severityFilter === 'info' }"
            @click="severityFilter = 'info'"
          >
            提示
          </button>
        </div>

        <label class="toggle-dismissed">
          <input v-model="includeDismissed" type="checkbox" />
          <span>含已忽略</span>
        </label>
      </div>
    </div>

    <div v-if="loading && items.length === 0" class="empty-msg">正在检查统计异常...</div>
    <div v-else-if="items.length === 0" class="empty-msg ok">
      当前无未处理异常（已启用小时突增、周同比、单请求离群、缓存骤降、解析质量与未定价模型共 6 条规则）。
    </div>
    <div v-else class="anomaly-grid">
      <div
        v-for="item in visibleItems"
        :key="item.anomalyId"
        class="anomaly-item"
        :class="{ dismissed: item.dismissed }"
      >
        <div class="anomaly-top">
          <div class="anomaly-title-wrap">
            <span class="sev" :class="item.severity">{{ severityLabel(item.severity) }}</span>
            <strong class="anomaly-title">{{ item.title }}</strong>
          </div>
          <span class="anomaly-time mono">{{ formatBeijingDateTime(item.windowStart || item.detectedAt) }}</span>
        </div>

        <p class="anomaly-desc">{{ prettyNumbers(item.description) }}</p>

        <div class="anomaly-actions">
          <button type="button" class="action-link" @click="handleDrill(item)">
            下钻排查 →
          </button>
          <button
            v-if="!item.dismissed"
            type="button"
            class="dismiss-btn"
            :disabled="dismissingId === item.anomalyId"
            @click="handleDismiss(item)"
          >
            {{ dismissingId === item.anomalyId ? '处理中...' : '忽略' }}
          </button>
          <span v-else class="dismissed-tag">已忽略</span>
        </div>
      </div>
    </div>

    <div v-if="items.length > 6" class="expand-foot">
      <button type="button" class="action-link" @click="expanded = !expanded">
        {{ expanded ? '收起异常列表' : `展开全部 ${items.length} 条异常` }}
      </button>
    </div>
  </article>
</template>

<style scoped>
.card {
  background: var(--surface);
  border: 1px solid var(--border);
  border-radius: 12px;
  box-shadow: var(--shadow);
}

.panel {
  padding: 18px 22px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.panel-head.wrap {
  flex-wrap: wrap;
}

.title-group {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.panel-title {
  margin: 0;
  font-size: 15px;
  font-weight: 650;
}

.count-pill {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 22px;
  height: 20px;
  padding: 0 6px;
  border-radius: 999px;
  background: var(--subtle);
  color: var(--text3);
  font-size: 11.5px;
  font-weight: 600;
}

.count-pill.alert {
  background: var(--badge-red-bg);
  color: var(--badge-red-fg);
}

.cold-hint {
  font-size: 11.5px;
  color: var(--text3);
}

.tools {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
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

.toggle-dismissed {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  color: var(--text2);
  cursor: pointer;
}

.empty-msg {
  padding: 14px 4px;
  font-size: 12.5px;
  color: var(--text3);
}

.empty-msg.ok {
  color: var(--badge-green-fg);
}

.anomaly-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
}

@media (max-width: 1080px) {
  .anomaly-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 700px) {
  .anomaly-grid {
    grid-template-columns: 1fr;
  }
}

.anomaly-item {
  padding: 12px 14px;
  border-radius: 10px;
  background: var(--subtle);
  border: 1px solid var(--border);
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.anomaly-item.dismissed {
  opacity: 0.6;
}

.anomaly-top {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
}

.anomaly-title-wrap {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.anomaly-title {
  font-size: 12.5px;
  font-weight: 600;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.sev {
  font-size: 10.5px;
  font-weight: 600;
  padding: 1px 6px;
  border-radius: 5px;
  flex-shrink: 0;
}

.sev.critical {
  background: var(--badge-red-bg);
  color: var(--badge-red-fg);
}

.sev.warn {
  background: var(--badge-amber-bg);
  color: var(--badge-amber-fg);
}

.sev.info {
  background: var(--badge-blue-bg);
  color: var(--badge-blue-fg);
}

.anomaly-time {
  font-size: 11px;
  color: var(--text3);
  flex-shrink: 0;
}

.anomaly-desc {
  margin: 0;
  font-size: 12px;
  color: var(--text2);
  line-height: 1.45;
  flex: 1;
}

.anomaly-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-top: 6px;
  border-top: 1px solid var(--divider);
}

.action-link {
  border: 0;
  background: transparent;
  padding: 0;
  color: var(--brand-text);
  font-size: 12px;
  font-weight: 600;
}

.dismiss-btn {
  border: 1px solid var(--border);
  background: var(--surface);
  color: var(--text3);
  border-radius: 6px;
  padding: 2px 8px;
  font-size: 11.5px;
}

.dismiss-btn:hover:not(:disabled) {
  color: var(--text);
  border-color: var(--border2);
}

.dismissed-tag {
  font-size: 11px;
  color: var(--text3);
}

.expand-foot {
  display: flex;
  justify-content: center;
  padding-top: 4px;
}
</style>

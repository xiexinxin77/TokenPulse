<script setup>
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { fetchMeta, fetchSessions } from '../api/dashboard'
import { useDrillStore } from '../stores/drill'
import { useLiveStore } from '../stores/live'
import {
  formatBeijingDateTime,
  formatCompactTokens,
  formatInteger,
  formatUsd,
  resolveDateRange
} from '../utils/format'

const drill = useDrillStore()
const live = useLiveStore()

const range = ref('30d')
const selectedModule = ref('')
const selectedProject = ref('')
const sortField = ref('lastTs')
const sortOrder = ref('desc')

const meta = ref({ modules: [], projects: [] })
const sessions = ref([])
const loading = ref(false)
const errorMsg = ref('')

let controller = null

const ranges = [
  { id: 'today', label: '今日' },
  { id: '7d', label: '近 7 天' },
  { id: '30d', label: '近 30 天' },
  { id: '90d', label: '近 90 天' }
]

const sortOptions = [
  { id: 'lastTs', label: '最近活跃' },
  { id: 'totalTokens', label: '总 Token' },
  { id: 'costUsd', label: '总费用' },
  { id: 'requests', label: '请求轮数' }
]

function formatDuration(firstIso, lastIso) {
  const a = Date.parse(firstIso || '')
  const b = Date.parse(lastIso || '')
  if (Number.isNaN(a) || Number.isNaN(b) || b <= a) {
    return '< 1 分钟'
  }
  const mins = Math.round((b - a) / 60_000)
  if (mins < 60) {
    return `${mins} 分钟`
  }
  const hrs = Math.floor(mins / 60)
  const rem = mins % 60
  return rem > 0 ? `${hrs} 小时 ${rem} 分` : `${hrs} 小时`
}

async function loadSessions() {
  if (controller) {
    controller.abort()
  }
  controller = new AbortController()
  loading.value = true
  errorMsg.value = ''
  try {
    const resolved = resolveDateRange(range.value)
    const params = {
      from: resolved.from,
      to: resolved.to,
      sort: sortField.value,
      order: sortOrder.value,
      limit: 150
    }
    if (selectedModule.value) {
      params.modules = selectedModule.value
    }
    if (selectedProject.value) {
      params.projects = selectedProject.value
    }
    const res = await fetchSessions(params, { signal: controller.signal })
    sessions.value = res && Array.isArray(res.items) ? res.items : []
  } catch (err) {
    if (err && err.name === 'AbortError') {
      return
    }
    errorMsg.value = err && err.message ? err.message : '加载会话列表失败'
  } finally {
    loading.value = false
  }
}

function toggleSort(id) {
  if (sortField.value === id) {
    sortOrder.value = sortOrder.value === 'desc' ? 'asc' : 'desc'
  } else {
    sortField.value = id
    sortOrder.value = 'desc'
  }
}

watch([range, selectedModule, selectedProject, sortField, sortOrder], () => {
  loadSessions()
})

watch(
  () => live.aggregateVersion,
  () => {
    loadSessions()
  }
)

onMounted(async () => {
  fetchMeta()
    .then((m) => {
      if (m) meta.value = m
    })
    .catch(() => {})
  await loadSessions()
})

onBeforeUnmount(() => {
  if (controller) {
    controller.abort()
  }
})
</script>

<template>
  <section class="page">
    <div class="page-head">
      <div>
        <h1 class="page-title">会话列表</h1>
        <p class="page-sub">按模块与会话 ID 汇总 · 点击任意会话展开逐轮时间线并下钻到原始日志行</p>
      </div>
      <div class="seg-group">
        <button
          v-for="r in ranges"
          :key="r.id"
          type="button"
          class="seg-btn"
          :class="{ active: range === r.id }"
          @click="range = r.id"
        >
          {{ r.label }}
        </button>
      </div>
    </div>

    <div class="card toolbar">
      <select v-model="selectedModule" class="select-box mono">
        <option value="">全部模块</option>
        <option v-for="m in meta.modules" :key="m" :value="m">{{ m }}</option>
      </select>

      <select v-model="selectedProject" class="select-box">
        <option value="">全部项目</option>
        <option value="未归属">未归属</option>
        <option v-for="p in meta.projects" :key="p" :value="p">{{ p }}</option>
      </select>

      <div class="sort-group">
        <span class="sort-label">排序</span>
        <button
          v-for="opt in sortOptions"
          :key="opt.id"
          type="button"
          class="sort-btn"
          :class="{ active: sortField === opt.id }"
          @click="toggleSort(opt.id)"
        >
          {{ opt.label }}
          <span v-if="sortField === opt.id">{{ sortOrder === 'desc' ? '↓' : '↑' }}</span>
        </button>
      </div>
    </div>

    <div v-if="errorMsg" class="err-strip">{{ errorMsg }}</div>

    <article class="card table-card">
      <div v-if="loading" class="table-state">正在加载会话汇总...</div>
      <div v-else-if="sessions.length === 0" class="table-state">当前范围内暂无会话记录</div>
      <div v-else class="table-wrap">
        <table class="data-table">
          <thead>
            <tr>
              <th>模块</th>
              <th>会话 ID</th>
              <th>项目</th>
              <th>最近活跃（北京时间）</th>
              <th>持续时长</th>
              <th>涉及模型</th>
              <th class="num">轮数</th>
              <th class="num">总 Token</th>
              <th class="num">估算费用</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="s in sessions"
              :key="`${s.module}:${s.sessionId}`"
              class="clickable-row"
              @click="drill.openSessionTimeline(s.module, s.sessionId)"
            >
              <td class="mono">{{ s.module }}</td>
              <td class="mono session-id-cell" :title="s.sessionId">{{ s.sessionId }}</td>
              <td class="muted">{{ s.project || '未归属' }}</td>
              <td class="mono muted">{{ formatBeijingDateTime(s.lastTs) }}</td>
              <td class="muted">{{ formatDuration(s.firstTs, s.lastTs) }}</td>
              <td>
                <div class="model-tags">
                  <span v-for="m in (s.models || []).slice(0, 2)" :key="m" class="mtag mono">{{ m }}</span>
                  <span v-if="(s.models || []).length > 2" class="mtag">+{{ s.models.length - 2 }}</span>
                </div>
              </td>
              <td class="num mono">{{ formatInteger(s.requests) }}</td>
              <td class="num mono bold">{{ formatCompactTokens(s.totalTokens) }}</td>
              <td class="num mono bold">{{ formatUsd(s.costUsd) }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </article>
  </section>
</template>

<style scoped>
.page {
  display: flex;
  flex-direction: column;
  gap: 16px;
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
  font-weight: 700;
  letter-spacing: -0.02em;
}

.page-sub {
  margin: 4px 0 0;
  font-size: 12.5px;
  color: var(--text3);
}

.seg-group {
  display: inline-flex;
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

.card {
  background: var(--surface);
  border: 1px solid var(--border);
  border-radius: 13px;
  box-shadow: var(--shadow);
}

.toolbar {
  padding: 12px 16px;
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.select-box {
  height: 34px;
  padding: 0 10px;
  border-radius: 8px;
  border: 1px solid var(--border);
  background: var(--subtle);
  color: var(--text);
  font-size: 12px;
}

.sort-group {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  margin-left: auto;
  flex-wrap: wrap;
}

.sort-label {
  font-size: 12px;
  color: var(--text3);
  margin-right: 4px;
}

.sort-btn {
  border: 1px solid var(--border);
  background: var(--subtle);
  color: var(--text2);
  border-radius: 6px;
  padding: 4px 9px;
  font-size: 11.5px;
}

.sort-btn.active {
  background: var(--brand-soft);
  border-color: var(--brand);
  color: var(--brand-text);
  font-weight: 600;
}

.err-strip {
  padding: 10px 14px;
  border-radius: 9px;
  background: var(--badge-red-bg);
  color: var(--badge-red-fg);
  font-size: 12.5px;
}

.table-card {
  overflow: hidden;
}

.table-wrap {
  overflow-x: auto;
}

.data-table {
  width: 100%;
  border-collapse: collapse;
  min-width: 960px;
}

.data-table th {
  text-align: left;
  font-size: 11.5px;
  font-weight: 600;
  color: var(--text3);
  padding: 10px 14px;
  background: var(--subtle);
  border-bottom: 1px solid var(--divider);
}

.data-table td {
  padding: 11px 14px;
  font-size: 12.5px;
  border-bottom: 1px solid var(--divider);
}

.clickable-row {
  cursor: pointer;
}

.clickable-row:hover td {
  background: var(--hover);
}

.session-id-cell {
  max-width: 210px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.model-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.mtag {
  font-size: 11px;
  padding: 1px 6px;
  border-radius: 5px;
  background: var(--subtle);
  border: 1px solid var(--border);
  color: var(--text2);
}

.num {
  text-align: right;
}

.muted {
  color: var(--text3);
}

.bold {
  font-weight: 600;
}

.table-state {
  padding: 56px 16px;
  text-align: center;
  color: var(--text3);
}
</style>

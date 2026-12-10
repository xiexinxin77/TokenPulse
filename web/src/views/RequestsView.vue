<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { fetchMeta, fetchRequests } from '../api/dashboard'
import LiveTail from '../components/LiveTail.vue'
import { useDrillStore } from '../stores/drill'
import { useLiveStore } from '../stores/live'
import {
  formatBeijingDateTime,
  formatCompactTokens,
  formatUsd,
  resolveDateRange
} from '../utils/format'

const ROW_HEIGHT = 44
const VIEWPORT_HEIGHT = 560
const OVERSCAN = 8

const drill = useDrillStore()
const live = useLiveStore()

const range = ref('30d')
const selectedModule = ref('')
const selectedModel = ref('')
const subagent = ref('all')
const searchText = ref('')
const sortField = ref('ts')
const sortOrder = ref('desc')
const showLiveTail = ref(false)

const meta = ref({ modules: [], models: [], projects: [] })
const items = ref([])
const nextCursor = ref(null)
const hasMore = ref(false)
const loading = ref(false)
const loadingMore = ref(false)
const errorMsg = ref('')

const scrollerRef = ref(null)
const scrollTop = ref(0)

let activeController = null
let searchDebounce = null

const ranges = [
  { id: 'today', label: '今日' },
  { id: '7d', label: '近 7 天' },
  { id: '30d', label: '近 30 天' },
  { id: '90d', label: '近 90 天' }
]

const sortOptions = [
  { id: 'ts', label: '时间' },
  { id: 'tokens', label: '总 Token' },
  { id: 'cost', label: '费用' },
  { id: 'output', label: '输出' },
  { id: 'latency', label: '延迟' }
]

const totalHeight = computed(() => items.value.length * ROW_HEIGHT)
const startIndex = computed(() => Math.max(0, Math.floor(scrollTop.value / ROW_HEIGHT) - OVERSCAN))
const visibleCount = Math.ceil(VIEWPORT_HEIGHT / ROW_HEIGHT) + OVERSCAN * 2
const endIndex = computed(() => Math.min(items.value.length, startIndex.value + visibleCount))
const visibleRows = computed(() => items.value.slice(startIndex.value, endIndex.value))
const offsetY = computed(() => startIndex.value * ROW_HEIGHT)

function buildParams(cursor) {
  const resolved = resolveDateRange(range.value)
  const params = {
    from: resolved.from,
    to: resolved.to,
    sort: sortField.value,
    order: sortOrder.value,
    limit: 100
  }
  if (selectedModule.value) {
    params.modules = selectedModule.value
  }
  if (selectedModel.value) {
    params.models = selectedModel.value
  }
  if (subagent.value !== 'all') {
    params.subagent = subagent.value
  }
  if (searchText.value.trim()) {
    params.q = searchText.value.trim()
  }
  if (cursor) {
    params.cursor = cursor
  }
  return params
}

async function loadInitial() {
  if (activeController) {
    activeController.abort()
  }
  activeController = new AbortController()
  loading.value = true
  errorMsg.value = ''
  try {
    const res = await fetchRequests(buildParams(null), { signal: activeController.signal })
    items.value = Array.isArray(res.items) ? res.items : []
    nextCursor.value = res.nextCursor || null
    hasMore.value = Boolean(res.hasMore)
    if (scrollerRef.value) {
      scrollerRef.value.scrollTop = 0
      scrollTop.value = 0
    }
    if (live.events.length === 0 && items.value.length > 0) {
      live.seedEvents(items.value.slice(0, 20))
    }
  } catch (err) {
    if (err && err.name === 'AbortError') {
      return
    }
    errorMsg.value = err && err.message ? err.message : '加载请求日志失败'
  } finally {
    loading.value = false
  }
}

async function loadMore() {
  if (!hasMore.value || !nextCursor.value || loadingMore.value || loading.value) {
    return
  }
  loadingMore.value = true
  try {
    const res = await fetchRequests(buildParams(nextCursor.value))
    const extra = Array.isArray(res.items) ? res.items : []
    items.value = items.value.concat(extra)
    nextCursor.value = res.nextCursor || null
    hasMore.value = Boolean(res.hasMore)
  } catch (err) {
    errorMsg.value = err && err.message ? err.message : '加载下一页失败'
  } finally {
    loadingMore.value = false
  }
}

function onScroll(e) {
  const el = e.target
  scrollTop.value = el.scrollTop
  const remaining = el.scrollHeight - el.scrollTop - el.clientHeight
  if (remaining < 280 && hasMore.value && !loadingMore.value) {
    loadMore()
  }
}

function toggleSort(field) {
  if (sortField.value === field) {
    sortOrder.value = sortOrder.value === 'desc' ? 'asc' : 'desc'
  } else {
    sortField.value = field
    sortOrder.value = 'desc'
  }
}

watch([range, selectedModule, selectedModel, subagent, sortField, sortOrder], () => {
  loadInitial()
})

watch(searchText, () => {
  if (searchDebounce) {
    clearTimeout(searchDebounce)
  }
  searchDebounce = setTimeout(() => {
    loadInitial()
  }, 220)
})

watch(
  () => live.aggregateVersion,
  () => {
    if (sortField.value === 'ts' && sortOrder.value === 'desc' && scrollTop.value < 80) {
      loadInitial()
    }
  }
)

onMounted(async () => {
  fetchMeta()
    .then((m) => {
      if (m) meta.value = m
    })
    .catch(() => {})
  await loadInitial()
})

onBeforeUnmount(() => {
  if (searchDebounce) {
    clearTimeout(searchDebounce)
  }
  if (activeController) {
    activeController.abort()
  }
})
</script>

<template>
  <section class="page">
    <div class="page-head">
      <div>
        <h1 class="page-title">请求日志</h1>
        <p class="page-sub">游标分页 + 虚拟滚动 · 点击任意请求查看详情、所属会话与原始日志行（默认打码）</p>
      </div>
      <div class="head-controls">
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
        <button
          type="button"
          class="toggle-btn"
          :class="{ active: showLiveTail }"
          @click="showLiveTail = !showLiveTail"
        >
          {{ showLiveTail ? '隐藏实时流' : '展开实时流' }}
        </button>
      </div>
    </div>

    <LiveTail v-if="showLiveTail" :max-rows="15" />

    <!-- Filter & Sort Toolbar -->
    <div class="card toolbar">
      <input
        v-model="searchText"
        type="search"
        class="search-box"
        placeholder="按请求 ID、会话 ID、模型或项目搜索..."
      />

      <select v-model="selectedModule" class="select-box mono">
        <option value="">全部模块</option>
        <option v-for="m in meta.modules" :key="m" :value="m">{{ m }}</option>
      </select>

      <select v-model="selectedModel" class="select-box mono">
        <option value="">全部模型</option>
        <option v-for="m in meta.models" :key="m" :value="m">{{ m }}</option>
      </select>

      <select v-model="subagent" class="select-box">
        <option value="all">全部层级</option>
        <option value="main">仅主线</option>
        <option value="subagent">仅子代理</option>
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

    <!-- Virtual Scroll Table -->
    <article class="card table-card">
      <div class="vtable-head">
        <span>时间 (北京时间)</span>
        <span>模块</span>
        <span>模型</span>
        <span>项目</span>
        <span class="num"><i class="hdot" style="background:var(--in)"></i>未缓存入</span>
        <span class="num"><i class="hdot" style="background:var(--cr)"></i>缓存读</span>
        <span class="num"><i class="hdot" style="background:var(--cw)"></i>缓存写</span>
        <span class="num"><i class="hdot" style="background:var(--out)"></i>输出</span>
        <span class="num">总 Token</span>
        <span class="num">延迟</span>
        <span class="num"><i class="hdot" style="background:var(--cost)"></i>估算费用</span>
      </div>

      <div v-if="loading" class="table-state">正在查询请求明细...</div>
      <div v-else-if="items.length === 0" class="table-state">当前筛选条件下暂无请求记录</div>
      <div
        v-else
        ref="scrollerRef"
        class="vtable-scroller"
        :style="{ height: `${VIEWPORT_HEIGHT}px` }"
        @scroll="onScroll"
      >
        <div class="vtable-spacer" :style="{ height: `${totalHeight}px` }">
          <div class="vtable-window" :style="{ transform: `translateY(${offsetY}px)` }">
            <button
              v-for="row in visibleRows"
              :key="row.eventId"
              type="button"
              class="vtable-row"
              :style="{ height: `${ROW_HEIGHT}px` }"
              @click="drill.openRequestDetail(row.eventId)"
            >
              <span class="mono muted">{{ formatBeijingDateTime(row.ts) }}</span>
              <span class="mono mod-cell">
                {{ row.module }}
                <span v-if="row.isSubagent" class="sub-dot" title="子代理调用">sub</span>
              </span>
              <span
                class="mono ellipsis"
                :title="row.requestModel && row.requestModel !== row.model ? `${row.model} (request: ${row.requestModel})` : row.model"
              >
                {{ row.model }}
              </span>
              <span class="ellipsis muted" :title="row.project || '未归属'">{{ row.project || '未归属' }}</span>
              <span class="num mono">{{ formatCompactTokens(row.inputUncached) }}</span>
              <span class="num mono muted">{{ formatCompactTokens(row.cacheRead) }}</span>
              <span class="num mono muted">{{ formatCompactTokens(row.cacheWrite) }}</span>
              <span class="num mono">{{ formatCompactTokens(row.output) }}</span>
              <span class="num mono bold">{{ formatCompactTokens(row.totalTokens) }}</span>
              <span class="num mono muted">
                {{ row.latencyMs !== null && row.latencyMs !== undefined ? `${row.latencyMs}ms` : '—' }}
              </span>
              <span class="num mono" :class="row.costSource === 'unpriced' ? 'unpriced' : 'bold'">
                {{ row.costSource === 'unpriced' ? '未定价' : formatUsd(row.costUsd) }}
              </span>
            </button>
          </div>
        </div>
      </div>

      <div class="table-foot">
        <span>已加载 {{ items.length }} 条{{ hasMore ? ' · 向下滚动自动加载更多' : ' · 已加载全部' }}</span>
        <button
          v-if="hasMore"
          type="button"
          class="more-btn"
          :disabled="loadingMore"
          @click="loadMore"
        >
          {{ loadingMore ? '加载中...' : '加载下一页' }}
        </button>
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
  font-weight: 680;
  letter-spacing: -0.02em;
}

.page-sub {
  margin: 4px 0 0;
  font-size: 12.5px;
  color: var(--text3);
}

.head-controls {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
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

.toggle-btn {
  height: 36px;
  padding: 0 13px;
  border-radius: 9px;
  border: 1px solid var(--border);
  background: var(--surface);
  color: var(--text);
  font-size: 12.5px;
  font-weight: 500;
}

.toggle-btn.active {
  border-color: var(--brand);
  color: var(--brand-text);
  background: var(--brand-soft);
}

.card {
  background: var(--surface);
  border: 1px solid var(--border);
  border-radius: 12px;
  box-shadow: var(--shadow);
}

.toolbar {
  padding: 12px 16px;
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.search-box {
  flex: 1;
  min-width: 220px;
  height: 34px;
  padding: 0 11px;
  border-radius: 8px;
  border: 1px solid var(--border);
  background: var(--subtle);
  color: var(--text);
  font-size: 12.5px;
}

.select-box {
  height: 34px;
  padding: 0 10px;
  border-radius: 8px;
  border: 1px solid var(--border);
  background: var(--subtle);
  color: var(--text);
  font-size: 12px;
  max-width: 190px;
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

.vtable-head,
.vtable-row {
  display: grid;
  grid-template-columns: 128px 110px minmax(150px, 1.4fr) minmax(90px, 0.9fr) 74px 74px 74px 68px 78px 66px 86px;
  align-items: center;
  gap: 8px;
  padding: 0 16px;
}

.vtable-head {
  height: 38px;
  background: var(--subtle);
  border-bottom: 1px solid var(--border);
  font-size: 11.5px;
  font-weight: 550;
  color: var(--text3);
}

.hdot {
  display: inline-block;
  width: 6px;
  height: 6px;
  border-radius: 2px;
  margin-right: 5px;
  vertical-align: 1px;
}

.vtable-scroller {
  overflow-y: auto;
  overflow-x: auto;
  position: relative;
}

.vtable-spacer {
  position: relative;
  min-width: 1020px;
}

.vtable-window {
  position: absolute;
  top: 0;
  left: 0;
  right: 0;
}

.vtable-row {
  width: 100%;
  border: 0;
  border-bottom: 1px solid var(--divider);
  background: transparent;
  text-align: left;
  font-size: 12px;
  color: var(--text);
}

.vtable-row:hover {
  background: var(--hover);
}

.mod-cell {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  white-space: nowrap;
}

.sub-dot {
  font-size: 10px;
  padding: 0 4px;
  border-radius: 4px;
  background: var(--badge-amber-bg);
  color: var(--badge-amber-fg);
}

.ellipsis {
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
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

.unpriced {
  color: var(--badge-amber-fg);
  font-weight: 600;
}

.table-state {
  padding: 56px 16px;
  text-align: center;
  color: var(--text3);
}

.table-foot {
  padding: 11px 16px;
  border-top: 1px solid var(--divider);
  background: var(--subtle);
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
  color: var(--text3);
}

.more-btn {
  border: 1px solid var(--border);
  background: var(--surface);
  color: var(--brand-text);
  border-radius: 6px;
  padding: 4px 11px;
  font-size: 12px;
  font-weight: 600;
}
</style>

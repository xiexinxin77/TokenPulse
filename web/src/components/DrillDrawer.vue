<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { fetchRequestDetail, fetchRequests, fetchSessionTimeline } from '../api/dashboard'
import { useDrillStore } from '../stores/drill'
import {
  formatBeijingDateTime,
  formatCompactTokens,
  formatInteger,
  formatUsd
} from '../utils/format'
import RawLogView from './RawLogView.vue'

const drill = useDrillStore()
const router = useRouter()

const loading = ref(false)
const errorMsg = ref('')

// Mode: requests list
const listItems = ref([])
const nextCursor = ref(null)
const hasMore = ref(false)
const loadingMore = ref(false)

// Mode: single request detail
const detail = ref(null)

// Mode: session timeline
const timeline = ref([])

let activeController = null

const displayedList = computed(() => {
  const cur = drill.current
  if (!cur || cur.mode !== 'requests') {
    return []
  }
  if (typeof cur.clientFilter === 'function') {
    return listItems.value.filter(cur.clientFilter)
  }
  return listItems.value
})

const sessionTotals = computed(() => {
  let tokens = 0
  let cost = 0
  for (let i = 0; i < timeline.value.length; i++) {
    tokens += Number(timeline.value[i].totalTokens || 0)
    cost += Number(timeline.value[i].costUsd || 0)
  }
  return { count: timeline.value.length, tokens, cost }
})

function abortActive() {
  if (activeController) {
    activeController.abort()
    activeController = null
  }
}

async function loadCurrent() {
  abortActive()
  const cur = drill.current
  if (!cur) {
    return
  }
  activeController = new AbortController()
  const signal = activeController.signal
  loading.value = true
  errorMsg.value = ''

  try {
    if (cur.mode === 'requests') {
      listItems.value = []
      nextCursor.value = null
      hasMore.value = false
      const params = Object.assign({ limit: 80, sort: 'ts', order: 'desc' }, cur.params || {})
      const res = await fetchRequests(params, { signal })
      listItems.value = Array.isArray(res.items) ? res.items : []
      nextCursor.value = res.nextCursor || null
      hasMore.value = Boolean(res.hasMore)
    } else if (cur.mode === 'request') {
      detail.value = null
      detail.value = await fetchRequestDetail(cur.eventId, { signal })
    } else if (cur.mode === 'session') {
      timeline.value = []
      const res = await fetchSessionTimeline(cur.module, cur.sessionId, { signal })
      timeline.value = Array.isArray(res.items) ? res.items : []
    }
  } catch (err) {
    if (err && err.name === 'AbortError') {
      return
    }
    errorMsg.value = err && err.message ? err.message : '加载下钻数据失败'
  } finally {
    loading.value = false
  }
}

async function loadMoreRequests() {
  const cur = drill.current
  if (!cur || cur.mode !== 'requests' || !hasMore.value || !nextCursor.value || loadingMore.value) {
    return
  }
  loadingMore.value = true
  try {
    const params = Object.assign(
      { limit: 80, sort: 'ts', order: 'desc' },
      cur.params || {},
      { cursor: nextCursor.value }
    )
    const res = await fetchRequests(params)
    const extra = Array.isArray(res.items) ? res.items : []
    listItems.value = listItems.value.concat(extra)
    nextCursor.value = res.nextCursor || null
    hasMore.value = Boolean(res.hasMore)
  } catch (err) {
    errorMsg.value = err && err.message ? err.message : '加载更多失败'
  } finally {
    loadingMore.value = false
  }
}

function goToPricingForModel(model) {
  drill.close()
  router.push({ path: '/pricing', query: model ? { prefill: model } : {} })
}

function onKeydown(e) {
  if (e.key === 'Escape' && drill.isOpen) {
    drill.close()
  }
}

watch(
  () => drill.current,
  () => {
    if (drill.isOpen) {
      loadCurrent()
    } else {
      abortActive()
    }
  },
  { deep: true }
)

onMounted(() => {
  window.addEventListener('keydown', onKeydown)
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeydown)
  abortActive()
})
</script>

<template>
  <Teleport to="body">
    <div v-if="drill.isOpen" class="drawer-backdrop" @click.self="drill.close()">
      <aside class="drawer" role="dialog" aria-modal="true" :aria-label="drill.current.title">
        <!-- Header -->
        <header class="drawer-head">
          <div class="head-left">
            <button
              v-if="drill.canGoBack"
              type="button"
              class="back-btn"
              @click="drill.goBack()"
            >
              ← 返回
            </button>
            <h2 class="drawer-title">{{ drill.current.title }}</h2>
          </div>
          <button type="button" class="close-btn" aria-label="关闭抽屉" @click="drill.close()">✕</button>
        </header>

        <!-- Body -->
        <div class="drawer-body">
          <div v-if="loading" class="drawer-state">正在加载本地记录...</div>
          <div v-else-if="errorMsg" class="drawer-state err">{{ errorMsg }}</div>

          <!-- 1. Requests List Mode -->
          <template v-else-if="drill.current.mode === 'requests'">
            <div class="list-summary">
              <span>已载入 {{ displayedList.length }} 条请求{{ hasMore ? '（可继续加载）' : '' }}</span>
              <span>点击任意条目查看详情与原始日志行</span>
            </div>

            <div v-if="displayedList.length === 0" class="drawer-state">
              当前下钻条件下没有匹配的请求记录。
            </div>
            <div v-else class="req-cards">
              <button
                v-for="r in displayedList"
                :key="r.eventId"
                type="button"
                class="req-item"
                @click="drill.openRequestDetail(r.eventId, true)"
              >
                <div class="req-top">
                  <span class="mono req-model">{{ r.model }}</span>
                  <span class="mono req-cost" :class="{ unpriced: r.costSource === 'unpriced' }">
                    {{ r.costSource === 'unpriced' ? '未定价' : formatUsd(r.costUsd) }}
                  </span>
                </div>
                <div class="req-mid">
                  <span class="tag mono">{{ r.module }}</span>
                  <span v-if="r.project" class="tag">{{ r.project }}</span>
                  <span v-if="r.isSubagent" class="tag warn">子代理</span>
                  <span class="req-time mono">{{ formatBeijingDateTime(r.ts) }}</span>
                </div>
                <div class="req-toks mono">
                  <span class="tot">总 {{ formatCompactTokens(r.totalTokens) }}</span>
                  <span><i style="background:var(--in)"></i>入 {{ formatCompactTokens(r.inputUncached) }}</span>
                  <span><i style="background:var(--cr)"></i>缓读 {{ formatCompactTokens(r.cacheRead) }}</span>
                  <span><i style="background:var(--cw)"></i>缓写 {{ formatCompactTokens(r.cacheWrite) }}</span>
                  <span><i style="background:var(--out)"></i>出 {{ formatCompactTokens(r.output) }}</span>
                </div>
                <div v-if="r.totalTokens > 0" class="req-stack" aria-hidden="true">
                  <span v-if="r.inputUncached > 0" :style="{ flexGrow: r.inputUncached, background: 'var(--in)' }"></span>
                  <span v-if="r.cacheRead > 0" :style="{ flexGrow: r.cacheRead, background: 'var(--cr)' }"></span>
                  <span v-if="r.cacheWrite > 0" :style="{ flexGrow: r.cacheWrite, background: 'var(--cw)' }"></span>
                  <span v-if="r.output > 0" :style="{ flexGrow: r.output, background: 'var(--out)' }"></span>
                </div>
              </button>
            </div>

            <button
              v-if="hasMore"
              type="button"
              class="load-more-btn"
              :disabled="loadingMore"
              @click="loadMoreRequests"
            >
              {{ loadingMore ? '加载中...' : '加载更多请求' }}
            </button>
          </template>

          <!-- 2. Single Request Detail Mode -->
          <template v-else-if="drill.current.mode === 'request' && detail">
            <div class="detail-hero">
              <div class="detail-id mono">{{ detail.eventId }}</div>
              <div class="detail-badges">
                <span class="tag mono">{{ detail.module }}</span>
                <span class="tag mono">{{ detail.model }}</span>
                <span v-if="detail.requestModel && detail.requestModel !== detail.model" class="tag mono">
                  请求模型: {{ detail.requestModel }}
                </span>
                <span class="tag">{{ detail.isSubagent ? '子代理' : '主线' }}</span>
                <span v-if="detail.statusCode" class="tag mono">HTTP {{ detail.statusCode }}</span>
              </div>
            </div>

            <!-- Token & Cost Grid -->
            <div class="stat-grid">
              <div class="stat-cell">
                <span class="sk">总 Token</span>
                <strong class="sv">{{ formatInteger(detail.totalTokens) }}</strong>
              </div>
              <div class="stat-cell">
                <span class="sk">未缓存输入</span>
                <strong class="sv" style="color:var(--in)">{{ formatInteger(detail.inputUncached) }}</strong>
              </div>
              <div class="stat-cell">
                <span class="sk">缓存读取</span>
                <strong class="sv" style="color:var(--cr)">{{ formatInteger(detail.cacheRead) }}</strong>
              </div>
              <div class="stat-cell">
                <span class="sk">缓存写入</span>
                <strong class="sv" style="color:var(--cw)">
                  {{ formatInteger(detail.cacheWrite) }}
                  <small v-if="detail.cacheWrite1h" class="sub-note">(1h: {{ formatInteger(detail.cacheWrite1h) }})</small>
                </strong>
              </div>
              <div class="stat-cell">
                <span class="sk">输出 Token</span>
                <strong class="sv" style="color:var(--out)">
                  {{ formatInteger(detail.output) }}
                  <small v-if="detail.thinking" class="sub-note">(思考: {{ formatInteger(detail.thinking) }})</small>
                </strong>
              </div>
              <div class="stat-cell">
                <span class="sk">估算费用</span>
                <strong class="sv" :class="{ unpriced: detail.costSource === 'unpriced' }">
                  {{ detail.costSource === 'unpriced' ? '未定价 ($0.00)' : formatUsd(detail.costUsd) }}
                </strong>
                <button
                  v-if="detail.costSource === 'unpriced'"
                  type="button"
                  class="inline-price-link"
                  @click="goToPricingForModel(detail.model)"
                >
                  去补充单价 →
                </button>
              </div>
            </div>

            <!-- Metadata Table -->
            <dl class="meta-list">
              <div class="meta-row">
                <dt>请求时间（北京时间）</dt>
                <dd class="mono">{{ formatBeijingDateTime(detail.ts) }}</dd>
              </div>
              <div class="meta-row">
                <dt>所属会话</dt>
                <dd class="meta-session">
                  <span class="mono">{{ detail.sessionId }}</span>
                  <button
                    type="button"
                    class="session-link"
                    @click="drill.openSessionTimeline(detail.module, detail.sessionId, true)"
                  >
                    查看会话时间线 →
                  </button>
                </dd>
              </div>
              <div class="meta-row">
                <dt>项目 / 工作目录</dt>
                <dd class="mono">{{ detail.project || '未归属' }}<span v-if="detail.cwd"> · {{ detail.cwd }}</span></dd>
              </div>
              <div v-if="detail.gitBranch" class="meta-row">
                <dt>Git 分支</dt>
                <dd class="mono">{{ detail.gitBranch }}</dd>
              </div>
              <div class="meta-row">
                <dt>延迟 / 首字延迟</dt>
                <dd class="mono">
                  {{ detail.latencyMs !== null && detail.latencyMs !== undefined ? `${detail.latencyMs} ms` : '—' }}
                  <span v-if="detail.firstTokenMs !== null && detail.firstTokenMs !== undefined">
                    / TTFT {{ detail.firstTokenMs }} ms
                  </span>
                </dd>
              </div>
              <div class="meta-row">
                <dt>成本来源 / 命中规则</dt>
                <dd class="mono">{{ detail.costSource || '—' }} / {{ detail.priceRule || '未匹配' }}</dd>
              </div>
            </dl>

            <!-- Raw Log Viewer (Masked by Default) -->
            <RawLogView :event-id="detail.eventId" />
          </template>

          <!-- 3. Session Timeline Mode -->
          <template v-else-if="drill.current.mode === 'session'">
            <div class="session-banner">
              <div>
                <div class="mono session-id">{{ drill.current.sessionId }}</div>
                <div class="session-sub">
                  模块 <strong class="mono">{{ drill.current.module }}</strong> · {{ sessionTotals.count }} 轮请求
                </div>
              </div>
              <div class="session-kpis">
                <span><strong>{{ formatCompactTokens(sessionTotals.tokens) }}</strong> Token</span>
                <span><strong>{{ formatUsd(sessionTotals.cost) }}</strong></span>
              </div>
            </div>

            <div v-if="timeline.length === 0" class="drawer-state">该会话下暂无请求记录。</div>
            <div v-else class="timeline">
              <button
                v-for="(item, idx) in timeline"
                :key="item.eventId"
                type="button"
                class="tl-item"
                @click="drill.openRequestDetail(item.eventId, true)"
              >
                <div class="tl-index mono">#{{ idx + 1 }}</div>
                <div class="tl-content">
                  <div class="req-top">
                    <span class="mono req-model">{{ item.model }}</span>
                    <span class="mono req-cost" :class="{ unpriced: item.costSource === 'unpriced' }">
                      {{ item.costSource === 'unpriced' ? '未定价' : formatUsd(item.costUsd) }}
                    </span>
                  </div>
                  <div class="req-mid">
                    <span class="req-time mono">{{ formatBeijingDateTime(item.ts) }}</span>
                    <span v-if="item.isSubagent" class="tag warn">子代理</span>
                    <span class="mono tl-tok">总 {{ formatCompactTokens(item.totalTokens) }}（出 {{ formatCompactTokens(item.output) }}）</span>
                  </div>
                </div>
              </button>
            </div>
          </template>
        </div>
      </aside>
    </div>
  </Teleport>
</template>

<style scoped>
.drawer-backdrop {
  position: fixed;
  inset: 0;
  z-index: 60;
  background: rgba(15, 23, 42, 0.28);
  backdrop-filter: blur(2px);
  display: flex;
  justify-content: flex-end;
  animation: tp-fade 0.16s ease-out;
}

@keyframes tp-fade {
  from { opacity: 0; }
  to { opacity: 1; }
}

@keyframes tp-slide {
  from { transform: translateX(24px); opacity: 0.6; }
  to { transform: none; opacity: 1; }
}

.drawer {
  width: min(680px, 94vw);
  height: 100vh;
  background: var(--surface);
  border-left: 1px solid var(--border);
  box-shadow: -12px 0 40px rgba(15, 23, 42, 0.18);
  display: flex;
  flex-direction: column;
  animation: tp-slide 0.2s cubic-bezier(0.2, 0.8, 0.2, 1);
}

@media (prefers-reduced-motion: reduce) {
  .drawer-backdrop,
  .drawer {
    animation: none;
  }
}

.drawer-head {
  padding: 15px 20px;
  border-bottom: 1px solid var(--border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.head-left {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}

.back-btn {
  border: 1px solid var(--border);
  background: var(--subtle);
  color: var(--text2);
  border-radius: 7px;
  padding: 4px 10px;
  font-size: 12px;
  flex-shrink: 0;
}

.back-btn:hover {
  background: var(--hover);
  color: var(--text);
}

.drawer-title {
  margin: 0;
  font-size: 15px;
  font-weight: 650;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.close-btn {
  border: 1px solid var(--border);
  background: var(--subtle);
  color: var(--text2);
  width: 30px;
  height: 30px;
  border-radius: 7px;
  font-size: 13px;
}

.close-btn:hover {
  background: var(--hover);
  color: var(--text);
}

.drawer-body {
  flex: 1;
  overflow-y: auto;
  padding: 18px 20px 28px;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.drawer-state {
  padding: 36px 12px;
  text-align: center;
  color: var(--text3);
  font-size: 13px;
}

.drawer-state.err {
  color: var(--crit);
}

.list-summary {
  display: flex;
  justify-content: space-between;
  gap: 8px;
  font-size: 12px;
  color: var(--text3);
}

.req-cards,
.timeline {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.req-item,
.tl-item {
  width: 100%;
  border: 1px solid var(--border);
  background: var(--subtle);
  border-radius: 10px;
  padding: 11px 13px;
  text-align: left;
  display: flex;
  flex-direction: column;
  gap: 6px;
  transition: border-color 0.12s ease, background-color 0.12s ease;
}

.tl-item {
  flex-direction: row;
  align-items: flex-start;
  gap: 10px;
}

.req-item:hover,
.tl-item:hover {
  background: var(--hover);
  border-color: var(--brand);
}

.req-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.req-model {
  font-size: 12.5px;
  font-weight: 600;
}

.req-cost {
  font-size: 12.5px;
  font-weight: 600;
}

.req-cost.unpriced,
.sv.unpriced {
  color: var(--badge-amber-fg);
}

.req-mid {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.req-time {
  font-size: 11.5px;
  color: var(--text3);
  margin-left: auto;
}

.tl-item .req-time {
  margin-left: 0;
}

.tl-index {
  min-width: 30px;
  font-size: 11.5px;
  color: var(--text3);
  padding-top: 2px;
}

.tl-content {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.tl-tok {
  margin-left: auto;
  font-size: 11.5px;
  color: var(--text2);
}

.req-toks {
  display: flex;
  gap: 12px;
  flex-wrap: wrap;
  font-size: 11.5px;
  color: var(--text2);
}

.req-toks span {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.req-toks i {
  width: 6px;
  height: 6px;
  border-radius: 2px;
  display: inline-block;
}

.req-toks .tot {
  color: var(--text);
  font-weight: 600;
}

.req-stack {
  display: flex;
  gap: 1px;
  height: 3px;
  margin-top: 8px;
  border-radius: 999px;
  overflow: hidden;
  background: var(--track);
}

.req-stack span {
  flex-basis: 0;
  min-width: 0;
}

.tag {
  font-size: 11px;
  padding: 1px 7px;
  border-radius: 5px;
  background: var(--surface);
  border: 1px solid var(--border);
  color: var(--text2);
}

.tag.warn {
  background: var(--badge-amber-bg);
  color: var(--badge-amber-fg);
  border-color: transparent;
}

.load-more-btn {
  height: 36px;
  border-radius: 8px;
  border: 1px solid var(--border);
  background: var(--subtle);
  color: var(--brand-text);
  font-weight: 600;
  font-size: 12.5px;
}

.detail-hero {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.detail-id {
  font-size: 12.5px;
  font-weight: 600;
  word-break: break-all;
}

.detail-badges {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.stat-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
}

@media (max-width: 560px) {
  .stat-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

.stat-cell {
  background: var(--subtle);
  border: 1px solid var(--border);
  border-radius: 9px;
  padding: 10px 12px;
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.stat-cell .sk {
  font-size: 11px;
  color: var(--text3);
}

.stat-cell .sv {
  font-size: 15px;
  font-weight: 700;
}

.sub-note {
  display: block;
  font-size: 10.5px;
  font-weight: 400;
  color: var(--text3);
}

.inline-price-link {
  border: 0;
  background: transparent;
  padding: 0;
  text-align: left;
  color: var(--brand-text);
  font-size: 11px;
  font-weight: 600;
}

.meta-list {
  margin: 0;
  border: 1px solid var(--border);
  border-radius: 10px;
  overflow: hidden;
}

.meta-row {
  display: grid;
  grid-template-columns: 140px minmax(0, 1fr);
  gap: 10px;
  padding: 9px 13px;
  border-bottom: 1px solid var(--divider);
  font-size: 12px;
}

.meta-row:last-child {
  border-bottom: 0;
}

.meta-row dt {
  color: var(--text3);
}

.meta-row dd {
  margin: 0;
  word-break: break-all;
}

.meta-session {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}

.session-link {
  border: 0;
  background: transparent;
  padding: 0;
  color: var(--brand-text);
  font-size: 12px;
  font-weight: 600;
}

.session-banner {
  background: var(--subtle);
  border: 1px solid var(--border);
  border-radius: 10px;
  padding: 12px 14px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.session-id {
  font-size: 12.5px;
  font-weight: 600;
  word-break: break-all;
}

.session-sub {
  margin-top: 3px;
  font-size: 11.5px;
  color: var(--text3);
}

.session-kpis {
  display: flex;
  gap: 14px;
  font-size: 12.5px;
}
</style>

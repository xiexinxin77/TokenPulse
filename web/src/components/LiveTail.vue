<script setup>
import { computed, ref } from 'vue'
import { useDrillStore } from '../stores/drill'
import { MAX_LIVE_EVENTS, useLiveStore } from '../stores/live'
import { formatCompactTokens, formatUsd, toBeijingParts } from '../utils/format'

const props = defineProps({
  maxRows: { type: Number, default: 12 },
  compact: { type: Boolean, default: false }
})

const live = useLiveStore()
const drill = useDrillStore()
const moduleFilter = ref('')

const visibleEvents = computed(() => {
  const list = live.events
  const filtered = moduleFilter.value
    ? list.filter((e) => e.module === moduleFilter.value)
    : list
  return filtered.slice(0, props.maxRows)
})

const modulesInStream = computed(() => {
  const seen = new Set()
  for (let i = 0; i < live.events.length; i++) {
    if (live.events[i].module) {
      seen.add(live.events[i].module)
    }
  }
  return Array.from(seen)
})

function formatShortTime(iso) {
  const p = toBeijingParts(iso)
  if (!p) {
    return '--:--:--'
  }
  return `${String(p.hour).padStart(2, '0')}:${String(p.minute).padStart(2, '0')}:${String(p.second).padStart(2, '0')}`
}

function tokenSegments(ev) {
  const total = Math.max(1, Number(ev.totalTokens || 0))
  return {
    inW: (Number(ev.inputUncached || 0) / total) * 100,
    crW: (Number(ev.cacheRead || 0) / total) * 100,
    cwW: (Number(ev.cacheWrite || 0) / total) * 100,
    outW: (Number(ev.output || 0) / total) * 100
  }
}

const statusLabel = computed(() => {
  if (live.status === 'connected') return '实时连接'
  if (live.status === 'paused') return '已暂停'
  if (live.status === 'reconnecting') return '重连中'
  return '连接中'
})
</script>

<template>
  <article class="card panel live-panel">
    <div class="panel-head">
      <div class="head-title-row">
        <h2 class="panel-title">实时日志流</h2>
        <span class="live-badge" :class="live.status">
          <span class="dot"></span>
          {{ statusLabel }}
        </span>
      </div>
      <div class="head-actions">
        <select v-if="modulesInStream.length > 1" v-model="moduleFilter" class="mod-select mono">
          <option value="">全部模块</option>
          <option v-for="m in modulesInStream" :key="m" :value="m">{{ m }}</option>
        </select>
        <button type="button" class="mini-btn" @click="live.togglePause()">
          {{ live.paused ? '继续' : '暂停' }}
        </button>
      </div>
    </div>

    <div v-if="visibleEvents.length === 0" class="stream-empty">
      <p>正在监听本地日志文件变化，新调用将在 2 秒内实时显示于此。</p>
    </div>
    <div v-else class="stream-list" :class="{ compact }">
      <button
        v-for="ev in visibleEvents"
        :key="ev.eventId"
        type="button"
        class="stream-row"
        @click="drill.openRequestDetail(ev.eventId)"
      >
        <span class="stream-time mono">{{ formatShortTime(ev.ts) }}</span>
        <div class="stream-main">
          <div class="stream-title">
            <span class="mod-tag mono">{{ ev.module }}</span>
            <span class="model-txt mono">{{ ev.model }}</span>
            <span v-if="ev.project" class="proj-txt">· {{ ev.project }}</span>
          </div>
          <div class="mini-bar">
            <span :style="{ width: `${tokenSegments(ev).inW}%`, background: 'var(--in)' }"></span>
            <span :style="{ width: `${tokenSegments(ev).crW}%`, background: 'var(--cr)' }"></span>
            <span :style="{ width: `${tokenSegments(ev).cwW}%`, background: 'var(--cw)' }"></span>
            <span :style="{ width: `${tokenSegments(ev).outW}%`, background: 'var(--out)' }"></span>
          </div>
        </div>
        <div class="stream-val mono">
          <span class="stream-tok">{{ formatCompactTokens(ev.totalTokens) }}</span>
          <span class="stream-cost" :class="{ unpriced: ev.costSource === 'unpriced' }">
            {{ ev.costSource === 'unpriced' ? '未定价' : formatUsd(ev.costUsd) }}
          </span>
        </div>
      </button>
    </div>

    <div class="panel-foot">
      <span>缓冲 {{ live.events.length }} / {{ MAX_LIVE_EVENTS }} 条 · 点击条目查看原始行</span>
      <RouterLink class="link-action" to="/requests">全部请求 →</RouterLink>
    </div>
  </article>
</template>

<style scoped>
.card {
  background: var(--surface);
  border: 1px solid var(--border);
  border-radius: 13px;
  box-shadow: var(--shadow);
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
  gap: 10px;
  margin-bottom: 10px;
  flex-wrap: wrap;
}

.head-title-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.panel-title {
  margin: 0;
  font-size: 15px;
  font-weight: 650;
}

.live-badge {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 11px;
  font-weight: 600;
  padding: 2px 7px;
  border-radius: 999px;
  background: var(--subtle);
  color: var(--text3);
}

.live-badge.connected {
  background: var(--badge-green-bg);
  color: var(--badge-green-fg);
}

.live-badge.reconnecting {
  background: var(--badge-amber-bg);
  color: var(--badge-amber-fg);
}

.dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
}

.head-actions {
  display: flex;
  align-items: center;
  gap: 6px;
}

.mod-select {
  height: 26px;
  border-radius: 6px;
  border: 1px solid var(--border);
  background: var(--subtle);
  color: var(--text);
  font-size: 11px;
  padding: 0 6px;
}

.mini-btn {
  height: 26px;
  padding: 0 9px;
  border-radius: 6px;
  border: 1px solid var(--border);
  background: var(--subtle);
  color: var(--text2);
  font-size: 11.5px;
}

.mini-btn:hover {
  background: var(--hover);
  color: var(--text);
}

.stream-empty {
  flex: 1;
  min-height: 200px;
  display: flex;
  align-items: center;
  justify-content: center;
  text-align: center;
  color: var(--text3);
  font-size: 12px;
  padding: 16px;
}

.stream-list {
  display: flex;
  flex-direction: column;
  max-height: 244px;
  overflow-y: auto;
  flex: 1;
}

.stream-list.compact {
  max-height: 218px;
}

.stream-row {
  width: 100%;
  border: 0;
  background: transparent;
  display: grid;
  grid-template-columns: 58px minmax(0, 1fr) 72px;
  align-items: center;
  gap: 10px;
  padding: 8px 6px;
  border-bottom: 1px solid var(--divider);
  text-align: left;
  border-radius: 6px;
}

.stream-row:last-child {
  border-bottom: 0;
}

.stream-row:hover {
  background: var(--hover);
}

.stream-time {
  font-size: 11px;
  color: var(--text3);
}

.stream-main {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.stream-title {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  min-width: 0;
}

.mod-tag {
  font-size: 10.5px;
  padding: 0 5px;
  border-radius: 4px;
  background: var(--subtle);
  border: 1px solid var(--border);
  color: var(--text2);
  flex-shrink: 0;
}

.model-txt {
  font-weight: 500;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.proj-txt {
  color: var(--text3);
  font-size: 11.5px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.mini-bar {
  height: 4px;
  border-radius: 999px;
  background: var(--track);
  display: flex;
  overflow: hidden;
}

.stream-val {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 1px;
}

.stream-tok {
  font-size: 12px;
  font-weight: 600;
}

.stream-cost {
  font-size: 11px;
  color: var(--text3);
}

.stream-cost.unpriced {
  color: var(--badge-amber-fg);
}

.panel-foot {
  margin-top: 12px;
  padding-top: 10px;
  border-top: 1px solid var(--divider);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 11.5px;
  color: var(--text3);
}

.link-action {
  color: var(--brand-text);
  font-weight: 500;
}
</style>

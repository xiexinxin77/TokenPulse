<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { searchGlobal } from '../api/dashboard'
import { useDrillStore } from '../stores/drill'
import { useFiltersStore } from '../stores/filters'
import { useThemeStore } from '../stores/theme'
import { formatBeijingDateTime, formatCompactTokens } from '../utils/format'

const props = defineProps({
  open: { type: Boolean, default: false }
})

const emit = defineEmits(['close'])

const router = useRouter()
const drill = useDrillStore()
const filters = useFiltersStore()
const theme = useThemeStore()

const inputRef = ref(null)
const query = ref('')
const loading = ref(false)
const selectedIndex = ref(0)
const remote = ref({ sessions: [], requests: [], projects: [], models: [] })

let debounceTimer = null
let controller = null

const localCommands = [
  { id: 'nav-overview', group: '页面跳转', title: '前往 · Token 用量总览', hint: '/overview', run: () => router.push('/overview') },
  { id: 'nav-requests', group: '页面跳转', title: '前往 · 请求日志', hint: '/requests', run: () => router.push('/requests') },
  { id: 'nav-sessions', group: '页面跳转', title: '前往 · 会话列表', hint: '/sessions', run: () => router.push('/sessions') },
  { id: 'nav-sources', group: '页面跳转', title: '前往 · 数据源与解析器', hint: '/sources', run: () => router.push('/sources') },
  { id: 'nav-pricing', group: '页面跳转', title: '前往 · 模型价格表', hint: '/pricing', run: () => router.push('/pricing') },
  { id: 'theme-light', group: '主题外观', title: '切换主题 · 白色模式（默认）', hint: 'light', run: () => theme.apply('light') },
  { id: 'theme-warm', group: '主题外观', title: '切换主题 · 暖白护眼', hint: 'warm', run: () => theme.apply('warm') },
  { id: 'theme-dark', group: '主题外观', title: '切换主题 · 深色模式', hint: 'dark', run: () => theme.apply('dark') },
  { id: 'range-today', group: '时间范围', title: '查看今日统计', hint: 'today', run: () => { filters.range = 'today'; router.push('/overview') } },
  { id: 'range-7d', group: '时间范围', title: '查看近 7 天统计', hint: '7d', run: () => { filters.range = '7d'; router.push('/overview') } },
  { id: 'range-30d', group: '时间范围', title: '查看近 30 天统计', hint: '30d', run: () => { filters.range = '30d'; router.push('/overview') } },
  { id: 'range-90d', group: '时间范围', title: '查看近 90 天统计', hint: '90d', run: () => { filters.range = '90d'; router.push('/overview') } }
]

const flatItems = computed(() => {
  const kw = query.value.trim().toLowerCase()
  const out = []

  for (let i = 0; i < localCommands.length; i++) {
    const cmd = localCommands[i]
    if (!kw || cmd.title.toLowerCase().indexOf(kw) !== -1 || cmd.hint.toLowerCase().indexOf(kw) !== -1) {
      out.push(cmd)
    }
  }

  if (kw) {
    const models = Array.isArray(remote.value.models) ? remote.value.models : []
    for (let i = 0; i < models.length; i++) {
      const m = models[i]
      out.push({
        id: `model-${m}`,
        group: '模型',
        title: m,
        hint: '筛选此模型',
        mono: true,
        run: () => {
          filters.models = [m]
          router.push({ path: '/overview', query: filters.toQuery() })
        }
      })
    }

    const projects = Array.isArray(remote.value.projects) ? remote.value.projects : []
    for (let i = 0; i < projects.length; i++) {
      const p = projects[i]
      out.push({
        id: `proj-${p}`,
        group: '项目',
        title: p,
        hint: '筛选此项目',
        run: () => {
          filters.projects = [p]
          router.push({ path: '/overview', query: filters.toQuery() })
        }
      })
    }

    const sessions = Array.isArray(remote.value.sessions) ? remote.value.sessions : []
    for (let i = 0; i < sessions.length; i++) {
      const s = sessions[i]
      out.push({
        id: `sess-${s.module}-${s.sessionId}`,
        group: '会话',
        title: s.sessionId,
        hint: `${s.module}${s.project ? ` · ${s.project}` : ''} · ${formatCompactTokens(s.totalTokens)}`,
        mono: true,
        run: () => drill.openSessionTimeline(s.module, s.sessionId)
      })
    }

    const requests = Array.isArray(remote.value.requests) ? remote.value.requests : []
    for (let i = 0; i < requests.length; i++) {
      const r = requests[i]
      out.push({
        id: `req-${r.eventId}`,
        group: '请求',
        title: r.eventId,
        hint: `${r.module} · ${r.model} · ${formatBeijingDateTime(r.ts)}`,
        mono: true,
        run: () => drill.openRequestDetail(r.eventId)
      })
    }
  }

  return out
})

function close() {
  emit('close')
}

function executeItem(item) {
  if (!item) {
    return
  }
  close()
  item.run()
}

function triggerSearch(text) {
  if (debounceTimer) {
    clearTimeout(debounceTimer)
    debounceTimer = null
  }
  if (controller) {
    controller.abort()
    controller = null
  }
  const trimmed = text.trim()
  if (!trimmed) {
    remote.value = { sessions: [], requests: [], projects: [], models: [] }
    loading.value = false
    return
  }
  loading.value = true
  debounceTimer = setTimeout(async () => {
    controller = new AbortController()
    try {
      const res = await searchGlobal(trimmed, 8, { signal: controller.signal })
      if (res) {
        remote.value = res
      }
    } catch (err) {
      if (!err || err.name !== 'AbortError') {
        remote.value = { sessions: [], requests: [], projects: [], models: [] }
      }
    } finally {
      loading.value = false
    }
  }, 160)
}

function onInputKeydown(e) {
  const list = flatItems.value
  if (e.key === 'Escape') {
    e.preventDefault()
    close()
    return
  }
  if (e.key === 'ArrowDown') {
    e.preventDefault()
    if (list.length > 0) {
      selectedIndex.value = (selectedIndex.value + 1) % list.length
    }
    return
  }
  if (e.key === 'ArrowUp') {
    e.preventDefault()
    if (list.length > 0) {
      selectedIndex.value = (selectedIndex.value - 1 + list.length) % list.length
    }
    return
  }
  if (e.key === 'Enter') {
    e.preventDefault()
    if (list[selectedIndex.value]) {
      executeItem(list[selectedIndex.value])
    }
  }
}

watch(query, (val) => {
  selectedIndex.value = 0
  triggerSearch(val)
})

watch(
  () => props.open,
  async (isOpen) => {
    if (isOpen) {
      query.value = ''
      selectedIndex.value = 0
      remote.value = { sessions: [], requests: [], projects: [], models: [] }
      await nextTick()
      if (inputRef.value) {
        inputRef.value.focus()
      }
    } else if (controller) {
      controller.abort()
      controller = null
    }
  }
)

onBeforeUnmount(() => {
  if (debounceTimer) {
    clearTimeout(debounceTimer)
  }
  if (controller) {
    controller.abort()
  }
})
</script>

<template>
  <Teleport to="body">
    <div v-if="open" class="palette-backdrop" @click.self="close">
      <div class="palette" role="dialog" aria-modal="true" aria-label="快速搜索与命令面板">
        <div class="search-row">
          <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="11" cy="11" r="8" /><line x1="21" y1="21" x2="16.65" y2="16.65" /></svg>
          <input
            ref="inputRef"
            v-model="query"
            type="text"
            class="search-input"
            placeholder="搜索会话 ID、请求 ID、模型、项目或输入命令..."
            @keydown="onInputKeydown"
          />
          <span v-if="loading" class="searching-tag">搜索中...</span>
          <kbd class="kbd">ESC</kbd>
        </div>

        <div class="result-list">
          <div v-if="flatItems.length === 0" class="empty-msg">没有匹配的命令或本地记录</div>
          <button
            v-for="(item, idx) in flatItems"
            :key="item.id"
            type="button"
            class="result-item"
            :class="{ active: idx === selectedIndex }"
            @mouseenter="selectedIndex = idx"
            @click="executeItem(item)"
          >
            <span class="group-pill">{{ item.group }}</span>
            <span class="item-title" :class="{ mono: item.mono }">{{ item.title }}</span>
            <span class="item-hint mono">{{ item.hint }}</span>
          </button>
        </div>

        <div class="palette-foot">
          <span>↑↓ 移动 · Enter 执行 · Esc 关闭</span>
          <span>仅检索本机 DuckDB</span>
        </div>
      </div>
    </div>
  </Teleport>
</template>

<style scoped>
.palette-backdrop {
  position: fixed;
  inset: 0;
  z-index: 70;
  background: rgba(15, 23, 42, 0.45);
  display: flex;
  justify-content: center;
  align-items: flex-start;
  padding-top: 11vh;
}

.palette {
  width: min(620px, 92vw);
  background: var(--overlay);
  border: 1px solid var(--border2);
  border-radius: 14px;
  box-shadow: 0 18px 50px rgba(15, 23, 42, 0.24);
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

.search-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 13px 16px;
  border-bottom: 1px solid var(--divider);
  color: var(--text3);
}

.search-input {
  flex: 1;
  border: 0;
  outline: 0;
  background: transparent;
  color: var(--text);
  font-size: 14px;
  font-family: inherit;
}

.searching-tag {
  font-size: 11.5px;
  color: var(--brand-text);
}

.kbd {
  font-family: var(--font-mono);
  font-size: 10.5px;
  padding: 2px 6px;
  border-radius: 5px;
  border: 1px solid var(--border);
  background: var(--subtle);
  color: var(--text3);
}

.result-list {
  max-height: 390px;
  overflow-y: auto;
  padding: 8px;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.empty-msg {
  padding: 28px 12px;
  text-align: center;
  color: var(--text3);
  font-size: 12.5px;
}

.result-item {
  width: 100%;
  border: 0;
  background: transparent;
  padding: 9px 10px;
  border-radius: 8px;
  display: flex;
  align-items: center;
  gap: 10px;
  text-align: left;
}

.result-item.active {
  background: var(--brand-soft);
}

.group-pill {
  font-size: 10.5px;
  font-weight: 600;
  padding: 1px 6px;
  border-radius: 5px;
  background: var(--subtle);
  border: 1px solid var(--border);
  color: var(--text3);
  flex-shrink: 0;
}

.item-title {
  font-size: 12.5px;
  font-weight: 500;
  color: var(--text);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.item-hint {
  margin-left: auto;
  font-size: 11px;
  color: var(--text3);
  white-space: nowrap;
  flex-shrink: 0;
}

.palette-foot {
  padding: 9px 16px;
  border-top: 1px solid var(--divider);
  background: var(--subtle);
  display: flex;
  justify-content: space-between;
  font-size: 11px;
  color: var(--text3);
}
</style>

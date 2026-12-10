<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import CommandPalette from './components/CommandPalette.vue'
import DrillDrawer from './components/DrillDrawer.vue'
import { useLiveStore } from './stores/live'
import { useThemeStore } from './stores/theme'

const theme = useThemeStore()
const live = useLiveStore()
const paletteOpen = ref(false)

const navItems = [
  { to: '/overview', label: '总览' },
  { to: '/requests', label: '请求日志' },
  { to: '/sessions', label: '会话' },
  { to: '/sources', label: '数据源' },
  { to: '/pricing', label: '价格表' }
]

const liveStatusText = computed(() => {
  if (live.status === 'connected') return '实时监听'
  if (live.status === 'paused') return '实时已暂停'
  if (live.status === 'reconnecting') return 'SSE 重连中'
  return '仅本地运行'
})

function onGlobalKeydown(e) {
  if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k') {
    e.preventDefault()
    paletteOpen.value = !paletteOpen.value
  }
}

onMounted(() => {
  live.start()
  window.addEventListener('keydown', onGlobalKeydown)
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onGlobalKeydown)
  live.stop()
})
</script>

<template>
  <div class="shell">
    <header class="topbar">
      <div class="topbar-inner">
        <div class="brand">
          <span class="brand-mark" aria-hidden="true">TP</span>
          <span class="brand-name">TokenPulse</span>
          <span class="brand-tag">macOS · 本机</span>
        </div>

        <nav class="nav" aria-label="主导航">
          <RouterLink
            v-for="item in navItems"
            :key="item.to"
            :to="item.to"
            class="nav-link"
            active-class="active"
          >
            {{ item.label }}
          </RouterLink>
        </nav>

        <div class="actions">
          <button type="button" class="cmd-btn" title="快速搜索与命令 (⌘K)" @click="paletteOpen = true">
            <svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="11" cy="11" r="8" /><line x1="21" y1="21" x2="16.65" y2="16.65" /></svg>
            <span>搜索</span>
            <kbd class="cmd-kbd">⌘K</kbd>
          </button>

          <RouterLink to="/sources" class="pill" :title="`SSE 状态：${liveStatusText}`">
            <span class="dot" :class="live.status"></span>
            {{ liveStatusText }}
          </RouterLink>

          <div class="theme-switch" role="group" aria-label="主题切换">
            <button
              v-for="opt in theme.options"
              :key="opt.id"
              type="button"
              class="theme-opt"
              :class="{ active: theme.mode === opt.id }"
              @click="theme.apply(opt.id)"
            >
              <span class="swatch" :style="{ background: opt.swatch }"></span>
              {{ opt.label }}
            </button>
          </div>
        </div>
      </div>
    </header>

    <main class="main">
      <RouterView />
    </main>

    <footer class="footer">
      <span>TokenPulse · 仅本地运行 · 127.0.0.1 · 固定北京时间 (Asia/Shanghai)</span>
      <span>日志内容不会离开本机</span>
    </footer>

    <DrillDrawer />
    <CommandPalette :open="paletteOpen" @close="paletteOpen = false" />
  </div>
</template>

<style scoped>
.shell {
  min-height: 100vh;
  display: flex;
  flex-direction: column;
}

.topbar {
  position: sticky;
  top: 0;
  z-index: 20;
  background: var(--glass);
  backdrop-filter: saturate(150%) blur(12px);
  border-bottom: 1px solid var(--border);
}

.topbar-inner {
  max-width: 1360px;
  margin: 0 auto;
  padding: 0 32px;
  min-height: 56px;
  display: flex;
  align-items: center;
  gap: 20px;
}

.brand {
  display: flex;
  align-items: center;
  gap: 9px;
}

.brand-mark {
  width: 26px;
  height: 26px;
  border-radius: 7px;
  background: var(--brand);
  color: #ffffff;
  font-size: 12px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.brand-name {
  font-size: 14px;
  font-weight: 650;
  letter-spacing: -0.015em;
}

.brand-tag {
  font-size: 11px;
  color: var(--text3);
  background: var(--subtle);
  border: 1px solid var(--border);
  padding: 1px 6px;
  border-radius: 5px;
}

.nav {
  display: flex;
  align-items: center;
  gap: 4px;
}

.nav-link {
  padding: 6px 11px;
  border-radius: 7px;
  color: var(--text2);
  font-weight: 500;
  transition: background-color 0.15s ease, color 0.15s ease;
}

.nav-link:hover {
  background: var(--hover);
  color: var(--text);
}

.nav-link.active {
  background: var(--brand-soft);
  color: var(--brand-text);
  font-weight: 600;
}

.actions {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 10px;
}

.cmd-btn {
  height: 30px;
  padding: 0 9px;
  border-radius: 8px;
  border: 1px solid var(--border);
  background: var(--surface);
  color: var(--text2);
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
}

.cmd-btn:hover {
  background: var(--hover);
  color: var(--text);
}

.cmd-kbd {
  font-family: var(--font-mono);
  font-size: 10.5px;
  padding: 0 5px;
  border-radius: 4px;
  background: var(--subtle);
  border: 1px solid var(--border);
  color: var(--text3);
}

.pill {
  height: 30px;
  padding: 0 10px;
  border-radius: 8px;
  border: 1px solid var(--border);
  background: var(--surface);
  color: var(--text2);
  display: inline-flex;
  align-items: center;
  gap: 7px;
  font-size: 12px;
}

.pill:hover {
  background: var(--hover);
}

.dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--out);
}

.dot.reconnecting {
  background: var(--warn);
}

.dot.paused,
.dot.disconnected {
  background: var(--neutral-bar);
}

.theme-switch {
  display: inline-flex;
  align-items: center;
  padding: 3px;
  background: var(--subtle);
  border: 1px solid var(--border);
  border-radius: 9px;
  gap: 2px;
}

.theme-opt {
  border: 0;
  background: transparent;
  color: var(--text2);
  padding: 4px 10px;
  border-radius: 6px;
  font-size: 12px;
  font-weight: 500;
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.theme-opt.active {
  background: var(--surface);
  color: var(--text);
  box-shadow: 0 1px 2px rgba(15, 23, 42, 0.08);
  font-weight: 600;
}

.swatch {
  width: 9px;
  height: 9px;
  border-radius: 50%;
  border: 1px solid rgba(128, 138, 152, 0.5);
  display: inline-block;
}

.main {
  flex: 1;
  width: 100%;
  max-width: 1360px;
  margin: 0 auto;
  padding: 24px 32px 44px;
}

.footer {
  max-width: 1360px;
  width: 100%;
  margin: 0 auto;
  padding: 16px 32px 24px;
  border-top: 1px solid var(--divider);
  display: flex;
  justify-content: space-between;
  gap: 12px;
  color: var(--text3);
  font-size: 12px;
}
</style>

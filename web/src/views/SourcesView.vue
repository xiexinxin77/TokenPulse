<script setup>
import { onMounted, ref, watch } from 'vue'
import { fetchSourceErrors, fetchSources, rescanSource } from '../api/dashboard'
import { useLiveStore } from '../stores/live'
import { formatBeijingDateTime, formatInteger } from '../utils/format'

const live = useLiveStore()

const sources = ref([])
const loading = ref(false)
const errorMsg = ref('')
const noticeMsg = ref('')

const rescanningModule = ref('')
const activeErrorModule = ref('')
const errorSamples = ref([])
const loadingErrors = ref(false)

async function loadSources() {
  loading.value = true
  errorMsg.value = ''
  try {
    const res = await fetchSources()
    sources.value = res && Array.isArray(res.items) ? res.items : []
  } catch (err) {
    errorMsg.value = err && err.message ? err.message : '加载数据源状态失败'
  } finally {
    loading.value = false
  }
}

async function openErrors(module) {
  if (activeErrorModule.value === module) {
    activeErrorModule.value = ''
    errorSamples.value = []
    return
  }
  activeErrorModule.value = module
  loadingErrors.value = true
  errorSamples.value = []
  try {
    const res = await fetchSourceErrors(module, 100)
    errorSamples.value = res && Array.isArray(res.items) ? res.items : []
  } catch (err) {
    errorMsg.value = err && err.message ? err.message : '加载坏行样本失败'
  } finally {
    loadingErrors.value = false
  }
}

async function triggerRescan(module) {
  if (rescanningModule.value) {
    return
  }
  if (typeof window !== 'undefined' && !window.confirm(`确定重置 ${module} 的读取检查点并重新扫描所有日志文件吗？重复事件会自动去重。`)) {
    return
  }
  rescanningModule.value = module
  errorMsg.value = ''
  noticeMsg.value = ''
  try {
    const res = await rescanSource(module)
    noticeMsg.value = `数据源 ${module} 已完成重新扫描（重置 ${res.resetFiles} 个文件检查点）。`
    await loadSources()
    if (activeErrorModule.value === module) {
      const errRes = await fetchSourceErrors(module, 100)
      errorSamples.value = errRes && Array.isArray(errRes.items) ? errRes.items : []
    }
  } catch (err) {
    errorMsg.value = err && err.message ? err.message : '重新扫描失败'
  } finally {
    rescanningModule.value = ''
  }
}

watch(
  () => live.sourceStatus,
  () => {
    loadSources()
  }
)

onMounted(() => {
  loadSources()
})
</script>

<template>
  <section class="page">
    <div class="page-head">
      <div>
        <h1 class="page-title">数据源与解析器</h1>
        <p class="page-sub">全部数据源均以只读方式接入本机日志，仅统计元信息与坏行位置，从不修改原文件</p>
      </div>
      <button type="button" class="refresh-btn" :disabled="loading" @click="loadSources">
        {{ loading ? '刷新中...' : '刷新状态' }}
      </button>
    </div>

    <div v-if="noticeMsg" class="notice-strip">{{ noticeMsg }}</div>
    <div v-if="errorMsg" class="err-strip">{{ errorMsg }}</div>

    <div class="source-grid">
      <article v-for="s in sources" :key="s.module" class="card source-card">
        <div class="card-top">
          <div>
            <h2 class="mod-title mono">{{ s.module }}</h2>
            <div class="mod-mode">
              {{ s.db ? 'SQLite 只读轮询（仅 proxy_request_logs）' : 'macOS FSEvents 监听 + 增量回填' }}
            </div>
          </div>
          <span class="state-pill" :class="s.enabled ? 'enabled' : 'disabled'">
            <span class="dot"></span>
            {{ s.enabled ? '已启用' : '已禁用' }}
          </span>
        </div>

        <div class="paths-box mono">
          <template v-if="s.db">
            <div>{{ s.db }}</div>
          </template>
          <template v-else-if="s.roots && s.roots.length">
            <div v-for="r in s.roots" :key="r">{{ r }}</div>
          </template>
          <div v-else>未配置扫描路径</div>
        </div>

        <div class="metrics-grid">
          <div class="mcell">
            <span class="mk">已解析事件</span>
            <strong class="mv">{{ formatInteger(s.parsedEvents) }}</strong>
          </div>
          <div class="mcell">
            <span class="mk">总文件 / 活跃 / 归档</span>
            <strong class="mv">{{ formatInteger(s.totalFiles) }} / {{ formatInteger(s.activeFiles) }} / {{ formatInteger(s.doneFiles) }}</strong>
          </div>
          <div class="mcell">
            <span class="mk">跳过行</span>
            <strong class="mv">{{ formatInteger(s.skippedLines) }}</strong>
          </div>
          <div class="mcell">
            <span class="mk">解析异常 / 缺失文件</span>
            <strong class="mv" :class="{ warn: s.parseErrors > 0 || s.missingFiles > 0 }">
              {{ formatInteger(s.parseErrors) }} / {{ formatInteger(s.missingFiles) }}
            </strong>
          </div>
        </div>

        <div class="card-foot">
          <span class="last-time mono">
            最近读取：{{ s.lastIngested ? formatBeijingDateTime(s.lastIngested) : '尚无记录' }}
          </span>
          <div class="card-actions">
            <button
              type="button"
              class="btn-outline"
              :class="{ active: activeErrorModule === s.module }"
              @click="openErrors(s.module)"
            >
              {{ activeErrorModule === s.module ? '收起坏行' : `坏行样本 (${formatInteger(s.parseErrors)})` }}
            </button>
            <button
              type="button"
              class="btn-primary"
              :disabled="!s.enabled || rescanningModule !== ''"
              @click="triggerRescan(s.module)"
            >
              {{ rescanningModule === s.module ? '重扫中...' : '重新扫描' }}
            </button>
          </div>
        </div>
      </article>
    </div>

    <!-- Parse Errors Drawer Panel -->
    <article v-if="activeErrorModule" class="card errors-panel">
      <div class="errors-head">
        <div>
          <h3 class="errors-title mono">{{ activeErrorModule }} · 解析异常样本（最多每文件 100 条）</h3>
          <p class="errors-sub">仅展示文件路径、行号与错误原因，绝不包含原始对话正文</p>
        </div>
        <button type="button" class="btn-outline" @click="activeErrorModule = ''">关闭</button>
      </div>

      <div v-if="loadingErrors" class="table-state">正在查询坏行样本...</div>
      <div v-else-if="errorSamples.length === 0" class="table-state">该数据源当前没有解析异常样本。</div>
      <div v-else class="table-wrap">
        <table class="err-table">
          <thead>
            <tr>
              <th>时间（北京时间）</th>
              <th>错误码</th>
              <th>行号</th>
              <th>原因</th>
              <th>文件路径</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="(err, idx) in errorSamples" :key="`${err.file}-${err.lineNo}-${idx}`">
              <td class="mono muted">{{ formatBeijingDateTime(err.seenAt) }}</td>
              <td><span class="code-badge mono">{{ err.code }}</span></td>
              <td class="mono">{{ err.lineNo }}</td>
              <td>{{ err.message }}</td>
              <td class="mono muted path-cell" :title="err.file">{{ err.file }}</td>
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

.refresh-btn {
  height: 34px;
  padding: 0 14px;
  border-radius: 8px;
  border: 1px solid var(--border);
  background: var(--surface);
  color: var(--text);
  font-size: 12.5px;
  font-weight: 500;
}

.notice-strip {
  padding: 10px 14px;
  border-radius: 9px;
  background: var(--badge-green-bg);
  color: var(--badge-green-fg);
  font-size: 12.5px;
}

.err-strip {
  padding: 10px 14px;
  border-radius: 9px;
  background: var(--badge-red-bg);
  color: var(--badge-red-fg);
  font-size: 12.5px;
}

.card {
  background: var(--surface);
  border: 1px solid var(--border);
  border-radius: 13px;
  box-shadow: var(--shadow);
}

.source-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
}

@media (max-width: 960px) {
  .source-grid {
    grid-template-columns: 1fr;
  }
}

.source-card {
  padding: 18px 20px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.card-top {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.mod-title {
  margin: 0;
  font-size: 16px;
  font-weight: 700;
}

.mod-mode {
  margin-top: 2px;
  font-size: 12px;
  color: var(--text3);
}

.state-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 3px 9px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 600;
}

.state-pill.enabled {
  background: var(--badge-green-bg);
  color: var(--badge-green-fg);
}

.state-pill.disabled {
  background: var(--subtle);
  color: var(--text3);
}

.dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
}

.paths-box {
  padding: 8px 11px;
  border-radius: 8px;
  background: var(--subtle);
  border: 1px solid var(--border);
  font-size: 11.5px;
  color: var(--text2);
  display: flex;
  flex-direction: column;
  gap: 3px;
  word-break: break-all;
}

.metrics-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.mcell {
  background: var(--subtle);
  border: 1px solid var(--divider);
  border-radius: 9px;
  padding: 10px 12px;
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.mk {
  font-size: 11px;
  color: var(--text3);
}

.mv {
  font-size: 14px;
  font-weight: 700;
}

.mv.warn {
  color: var(--badge-amber-fg);
}

.card-foot {
  padding-top: 10px;
  border-top: 1px solid var(--divider);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.last-time {
  font-size: 11.5px;
  color: var(--text3);
}

.card-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.btn-outline {
  height: 30px;
  padding: 0 11px;
  border-radius: 7px;
  border: 1px solid var(--border);
  background: var(--subtle);
  color: var(--text2);
  font-size: 12px;
  font-weight: 500;
}

.btn-outline.active,
.btn-outline:hover {
  border-color: var(--brand);
  color: var(--brand-text);
}

.btn-primary {
  height: 30px;
  padding: 0 12px;
  border-radius: 7px;
  border: 0;
  background: var(--brand);
  color: #ffffff;
  font-size: 12px;
  font-weight: 600;
}

.btn-primary:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.errors-panel {
  overflow: hidden;
}

.errors-head {
  padding: 15px 18px;
  border-bottom: 1px solid var(--divider);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.errors-title {
  margin: 0;
  font-size: 14px;
  font-weight: 650;
}

.errors-sub {
  margin: 3px 0 0;
  font-size: 12px;
  color: var(--text3);
}

.table-wrap {
  overflow-x: auto;
}

.err-table {
  width: 100%;
  border-collapse: collapse;
  min-width: 820px;
}

.err-table th {
  text-align: left;
  font-size: 11.5px;
  font-weight: 600;
  color: var(--text3);
  padding: 9px 14px;
  background: var(--subtle);
  border-bottom: 1px solid var(--divider);
}

.err-table td {
  padding: 9px 14px;
  font-size: 12px;
  border-bottom: 1px solid var(--divider);
}

.code-badge {
  font-size: 11px;
  padding: 1px 6px;
  border-radius: 5px;
  background: var(--badge-amber-bg);
  color: var(--badge-amber-fg);
  font-weight: 600;
}

.path-cell {
  max-width: 300px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.muted {
  color: var(--text3);
}

.table-state {
  padding: 36px 16px;
  text-align: center;
  color: var(--text3);
}
</style>

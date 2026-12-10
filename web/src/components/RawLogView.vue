<script setup>
import { computed, ref, watch } from 'vue'
import { fetchRequestRaw } from '../api/dashboard'

const props = defineProps({
  eventId: { type: String, required: true }
})

const loading = ref(false)
const revealed = ref(false)
const rawData = ref(null)
const errorMsg = ref('')
const gone = ref(false)
const copied = ref(false)

let controller = null

const formattedText = computed(() => {
  if (!rawData.value || typeof rawData.value.raw !== 'string') {
    return ''
  }
  try {
    const parsed = JSON.parse(rawData.value.raw)
    return JSON.stringify(parsed, null, 2)
  } catch {
    return rawData.value.raw
  }
})

async function loadRaw(wantReveal) {
  if (controller) {
    controller.abort()
  }
  controller = new AbortController()
  loading.value = true
  errorMsg.value = ''
  gone.value = false
  try {
    const res = await fetchRequestRaw(props.eventId, wantReveal, { signal: controller.signal })
    rawData.value = res
    revealed.value = Boolean(res && res.revealed)
  } catch (err) {
    if (err && err.name === 'AbortError') {
      return
    }
    const msg = err && err.message ? err.message : '读取原始日志失败'
    if (msg.indexOf('410') !== -1 || msg.indexOf('no longer exists') !== -1 || msg.indexOf('not available') !== -1 || msg.indexOf('truncated') !== -1) {
      gone.value = true
    }
    errorMsg.value = msg
    rawData.value = null
  } finally {
    loading.value = false
  }
}

function toggleReveal() {
  loadRaw(!revealed.value)
}

async function copyRaw() {
  if (!formattedText.value || typeof navigator === 'undefined' || !navigator.clipboard) {
    return
  }
  try {
    await navigator.clipboard.writeText(formattedText.value)
    copied.value = true
    setTimeout(() => {
      copied.value = false
    }, 1500)
  } catch {
    // clipboard unavailable
  }
}

watch(
  () => props.eventId,
  (id) => {
    revealed.value = false
    rawData.value = null
    if (id) {
      loadRaw(false)
    }
  },
  { immediate: true }
)
</script>

<template>
  <div class="raw-box">
    <div class="raw-head">
      <div class="raw-title-wrap">
        <span class="raw-title">原始日志行</span>
        <span class="privacy-tag" :class="{ revealed }">
          {{ revealed ? '已显示原文（仅本机读取）' : '正文字段已打码' }}
        </span>
      </div>
      <div class="raw-actions">
        <button
          v-if="rawData && !gone"
          type="button"
          class="raw-btn"
          :disabled="loading"
          @click="toggleReveal"
        >
          {{ revealed ? '重新打码' : '显示原文' }}
        </button>
        <button
          v-if="formattedText"
          type="button"
          class="raw-btn"
          @click="copyRaw"
        >
          {{ copied ? '已复制' : '复制 JSON' }}
        </button>
      </div>
    </div>

    <div v-if="rawData && rawData.file" class="raw-meta mono">
      <span>{{ rawData.file }}</span>
      <span>第 {{ rawData.lineNo }} 行</span>
    </div>

    <div v-if="loading" class="raw-state">正在从本地源文件读取原始行...</div>
    <div v-else-if="gone" class="raw-state gone">
      源文件不可用或无对应原始 JSONL 行（{{ errorMsg }}）。
    </div>
    <div v-else-if="errorMsg" class="raw-state err">
      {{ errorMsg }}
      <button type="button" class="retry-link" @click="loadRaw(revealed)">重试</button>
    </div>
    <pre v-else-if="formattedText" class="raw-pre mono">{{ formattedText }}</pre>
  </div>
</template>

<style scoped>
.raw-box {
  border: 1px solid var(--border);
  border-radius: 10px;
  background: var(--subtle);
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

.raw-head {
  padding: 10px 14px;
  background: var(--surface);
  border-bottom: 1px solid var(--divider);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.raw-title-wrap {
  display: flex;
  align-items: center;
  gap: 8px;
}

.raw-title {
  font-size: 12.5px;
  font-weight: 650;
}

.privacy-tag {
  font-size: 11px;
  padding: 1px 7px;
  border-radius: 999px;
  background: var(--badge-green-bg);
  color: var(--badge-green-fg);
  font-weight: 500;
}

.privacy-tag.revealed {
  background: var(--badge-amber-bg);
  color: var(--badge-amber-fg);
}

.raw-actions {
  display: flex;
  align-items: center;
  gap: 6px;
}

.raw-btn {
  border: 1px solid var(--border);
  background: var(--surface);
  color: var(--text);
  border-radius: 6px;
  padding: 4px 10px;
  font-size: 11.5px;
  font-weight: 500;
}

.raw-btn:hover:not(:disabled) {
  background: var(--hover);
  border-color: var(--border2);
}

.raw-meta {
  padding: 7px 14px;
  font-size: 11px;
  color: var(--text3);
  border-bottom: 1px solid var(--divider);
  display: flex;
  justify-content: space-between;
  gap: 12px;
  word-break: break-all;
}

.raw-state {
  padding: 18px 14px;
  font-size: 12px;
  color: var(--text3);
}

.raw-state.gone {
  color: var(--badge-amber-fg);
}

.raw-state.err {
  color: var(--crit);
}

.retry-link {
  border: 0;
  background: transparent;
  color: var(--brand-text);
  font-weight: 600;
  margin-left: 8px;
}

.raw-pre {
  margin: 0;
  padding: 12px 14px;
  max-height: 360px;
  overflow: auto;
  font-size: 11.5px;
  line-height: 1.55;
  color: var(--text);
  white-space: pre-wrap;
  word-break: break-word;
}
</style>

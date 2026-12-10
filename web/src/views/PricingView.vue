<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { fetchPricing, updatePricing } from '../api/dashboard'
import { formatInteger } from '../utils/format'

const route = useRoute()

const version = ref(1)
const rules = ref([])
const unpricedModels = ref([])
const searchText = ref('')
const loading = ref(false)
const saving = ref(false)
const dirty = ref(false)
const errorMsg = ref('')
const successMsg = ref('')

let rowUid = 0

function makeEditableRule(r, isNew) {
  rowUid += 1
  return {
    _uid: rowUid,
    _isNew: Boolean(isNew),
    match: r.match || '',
    input: r.input !== null && r.input !== undefined ? String(r.input) : '0',
    output: r.output !== null && r.output !== undefined ? String(r.output) : '0',
    cacheRead: r.cacheRead !== null && r.cacheRead !== undefined ? String(r.cacheRead) : '0',
    cacheWrite5m: r.cacheWrite5m !== null && r.cacheWrite5m !== undefined ? String(r.cacheWrite5m) : '0',
    cacheWrite1h: r.cacheWrite1h !== null && r.cacheWrite1h !== undefined ? String(r.cacheWrite1h) : '',
    source: r.source || 'manual'
  }
}

const filteredRules = computed(() => {
  const kw = searchText.value.trim().toLowerCase()
  if (!kw) {
    return rules.value
  }
  return rules.value.filter((r) => {
    return r.match.toLowerCase().indexOf(kw) !== -1 || r.source.toLowerCase().indexOf(kw) !== -1
  })
})

async function loadPricing() {
  loading.value = true
  errorMsg.value = ''
  try {
    const res = await fetchPricing()
    version.value = Number(res.version || 1)
    const rawRules = Array.isArray(res.rules) ? res.rules : []
    rules.value = rawRules.map((r) => makeEditableRule(r, false))
    unpricedModels.value = Array.isArray(res.unpricedModels) ? res.unpricedModels : []
    dirty.value = false

    const prefill = typeof route.query.prefill === 'string' ? route.query.prefill.trim() : ''
    if (prefill) {
      addRuleForModel(prefill)
    }
  } catch (err) {
    errorMsg.value = err && err.message ? err.message : '加载价格表失败'
  } finally {
    loading.value = false
  }
}

function addRuleForModel(modelName) {
  const name = (modelName || '').trim()
  const existing = name
    ? rules.value.find((r) => r.match.toLowerCase() === name.toLowerCase())
    : null
  if (existing) {
    searchText.value = name
    return
  }
  searchText.value = ''
  rules.value.unshift(makeEditableRule({
    match: name,
    input: '0',
    output: '0',
    cacheRead: '0',
    cacheWrite5m: '0',
    cacheWrite1h: '',
    source: 'manual'
  }, true))
  dirty.value = true
}

function removeRule(uid) {
  rules.value = rules.value.filter((r) => r._uid !== uid)
  dirty.value = true
}

function markEdited(row) {
  if (row.source === 'cc-switch') {
    row.source = 'manual'
  }
  dirty.value = true
}

function parseNonNegative(text, label, matchName, allowNull) {
  const trimmed = String(text === null || text === undefined ? '' : text).trim()
  if (!trimmed) {
    return allowNull ? null : 0
  }
  const num = Number(trimmed)
  if (!Number.isFinite(num) || num < 0) {
    throw new Error(`规则 "${matchName}" 的 ${label} 必须为非负数字`)
  }
  return num
}

async function savePricing() {
  errorMsg.value = ''
  successMsg.value = ''
  let payloadRules
  try {
    payloadRules = rules.value.map((r) => {
      const match = r.match.trim()
      if (!match) {
        throw new Error('存在空的模型匹配规则，请填写模型名或删除空行')
      }
      return {
        match,
        input: parseNonNegative(r.input, '输入单价', match, false),
        output: parseNonNegative(r.output, '输出单价', match, false),
        cacheRead: parseNonNegative(r.cacheRead, '缓存读单价', match, false),
        cacheWrite5m: parseNonNegative(r.cacheWrite5m, '缓存写(5m)单价', match, false),
        cacheWrite1h: parseNonNegative(r.cacheWrite1h, '缓存写(1h)单价', match, true),
        source: r.source || 'manual'
      }
    })
  } catch (err) {
    errorMsg.value = err && err.message ? err.message : '价格校验失败'
    return
  }

  saving.value = true
  try {
    const res = await updatePricing({
      version: version.value + 1,
      rules: payloadRules
    })
    version.value = Number(res.version || version.value + 1)
    const savedRules = Array.isArray(res.rules) ? res.rules : payloadRules
    rules.value = savedRules.map((r) => makeEditableRule(r, false))
    unpricedModels.value = Array.isArray(res.unpricedModels) ? res.unpricedModels : []
    dirty.value = false
    successMsg.value = `已保存价格表 V${version.value}，重算 ${formatInteger(res.updatedEvents)} 条非代理事件，当前剩余 ${unpricedModels.value.length} 个未定价模型。`
  } catch (err) {
    errorMsg.value = err && err.message ? err.message : '保存价格表失败'
  } finally {
    saving.value = false
  }
}

onMounted(() => {
  loadPricing()
})
</script>

<template>
  <section class="page">
    <div class="page-head">
      <div>
        <h1 class="page-title">模型价格表</h1>
        <p class="page-sub">
          单位：美元 (USD) / 百万 Token · 精确匹配优先于最长前缀通配（如 <code class="mono">claude-sonnet-4-6*</code>）· 当前版本 V{{ version }}
        </p>
      </div>
      <div class="head-actions">
        <button type="button" class="btn-outline" @click="addRuleForModel('')">+ 新增规则</button>
        <button
          type="button"
          class="btn-primary"
          :disabled="saving || loading"
          @click="savePricing"
        >
          {{ saving ? '保存并重算中...' : '保存并重算历史成本' }}
        </button>
      </div>
    </div>

    <div v-if="successMsg" class="notice-strip">{{ successMsg }}</div>
    <div v-if="errorMsg" class="err-strip">{{ errorMsg }}</div>

    <!-- Unpriced Models Pinned Card -->
    <article v-if="unpricedModels.length > 0" class="card unpriced-card">
      <div class="unpriced-head">
        <div>
          <h2 class="unpriced-title">待补价模型（{{ unpricedModels.length }} 个）</h2>
          <p class="unpriced-sub">这些模型在本地记录中出现过但尚未匹配价格，目前记为 $0.00，点击可一键创建规则行</p>
        </div>
      </div>
      <div class="unpriced-pills">
        <button
          v-for="m in unpricedModels"
          :key="m"
          type="button"
          class="unpriced-pill mono"
          @click="addRuleForModel(m)"
        >
          <span>+ {{ m }}</span>
        </button>
      </div>
    </article>

    <!-- Editable Rules Table -->
    <article class="card table-card">
      <div class="table-toolbar">
        <input
          v-model="searchText"
          type="search"
          class="search-box"
          :placeholder="`搜索模型规则（共 ${rules.length} 条）...`"
          :aria-label="`搜索模型规则（共 ${rules.length} 条）`"
        />
        <span class="rule-count">
          显示 {{ filteredRules.length }} / {{ rules.length }} 条规则
          <strong v-if="dirty" class="dirty-dot">· 有未保存修改</strong>
        </span>
      </div>

      <div v-if="loading" class="table-state">正在加载本地价格表...</div>
      <div v-else class="table-wrap">
        <table class="price-table">
          <thead>
            <tr>
              <th style="min-width:220px">模型匹配规则</th>
              <th>输入 ($/M)</th>
              <th>输出 ($/M)</th>
              <th>缓存读 ($/M)</th>
              <th>缓存写 5m ($/M)</th>
              <th>缓存写 1h (选填)</th>
              <th>来源</th>
              <th class="num">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="r in filteredRules" :key="r._uid" :class="{ 'is-new': r._isNew }">
              <td>
                <input
                  v-model="r.match"
                  type="text"
                  class="cell-input mono match-input"
                  placeholder="例如 claude-opus-5-5"
                  @input="markEdited(r)"
                />
              </td>
              <td>
                <input
                  v-model="r.input"
                  type="number"
                  min="0"
                  step="any"
                  class="cell-input mono num-input"
                  @input="markEdited(r)"
                />
              </td>
              <td>
                <input
                  v-model="r.output"
                  type="number"
                  min="0"
                  step="any"
                  class="cell-input mono num-input"
                  @input="markEdited(r)"
                />
              </td>
              <td>
                <input
                  v-model="r.cacheRead"
                  type="number"
                  min="0"
                  step="any"
                  class="cell-input mono num-input"
                  @input="markEdited(r)"
                />
              </td>
              <td>
                <input
                  v-model="r.cacheWrite5m"
                  type="number"
                  min="0"
                  step="any"
                  class="cell-input mono num-input"
                  @input="markEdited(r)"
                />
              </td>
              <td>
                <input
                  v-model="r.cacheWrite1h"
                  type="number"
                  min="0"
                  step="any"
                  class="cell-input mono num-input"
                  placeholder="同 5m"
                  @input="markEdited(r)"
                />
              </td>
              <td>
                <span class="src-tag mono">{{ r.source }}</span>
              </td>
              <td class="num">
                <button type="button" class="del-btn" @click="removeRule(r._uid)">删除</button>
              </td>
            </tr>
            <tr v-if="filteredRules.length === 0">
              <td colspan="8" class="table-state">没有匹配的定价规则</td>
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

.head-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.btn-outline {
  height: 36px;
  padding: 0 14px;
  border-radius: 9px;
  border: 1px solid var(--border);
  background: var(--surface);
  color: var(--text);
  font-size: 12.5px;
  font-weight: 500;
}

.btn-primary {
  height: 36px;
  padding: 0 15px;
  border-radius: 9px;
  border: 0;
  background: var(--brand);
  color: #ffffff;
  font-size: 12.5px;
  font-weight: 600;
}

.btn-primary:hover:not(:disabled) {
  background: var(--brand-hover);
}

.btn-primary:disabled {
  opacity: 0.6;
  cursor: not-allowed;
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

.unpriced-card {
  padding: 16px 20px;
  border-color: var(--badge-amber-fg);
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.unpriced-title {
  margin: 0;
  font-size: 14.5px;
  font-weight: 650;
  color: var(--badge-amber-fg);
}

.unpriced-sub {
  margin: 3px 0 0;
  font-size: 12px;
  color: var(--text3);
}

.unpriced-pills {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.unpriced-pill {
  border: 1px solid var(--border);
  background: var(--badge-amber-bg);
  color: var(--badge-amber-fg);
  border-radius: 8px;
  padding: 5px 10px;
  font-size: 12px;
  font-weight: 600;
}

.unpriced-pill:hover {
  border-color: var(--badge-amber-fg);
}

.table-card {
  overflow: hidden;
}

.table-toolbar {
  padding: 12px 16px;
  border-bottom: 1px solid var(--divider);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.search-box {
  width: min(320px, 100%);
  height: 34px;
  padding: 0 11px;
  border-radius: 8px;
  border: 1px solid var(--border);
  background: var(--subtle);
  color: var(--text);
  font-size: 12.5px;
}

.rule-count {
  font-size: 12px;
  color: var(--text3);
}

.dirty-dot {
  color: var(--badge-amber-fg);
  margin-left: 4px;
}

.table-wrap {
  overflow-x: auto;
  max-height: 580px;
  overflow-y: auto;
}

.price-table {
  width: 100%;
  border-collapse: collapse;
  min-width: 880px;
}

.price-table th {
  position: sticky;
  top: 0;
  z-index: 2;
  text-align: left;
  font-size: 11.5px;
  font-weight: 600;
  color: var(--text3);
  padding: 10px 12px;
  background: var(--subtle);
  border-bottom: 1px solid var(--divider);
}

.price-table td {
  padding: 7px 12px;
  border-bottom: 1px solid var(--divider);
}

.price-table tr.is-new td {
  background: var(--brand-soft);
}

.cell-input {
  height: 30px;
  padding: 0 8px;
  border-radius: 6px;
  border: 1px solid var(--border);
  background: var(--surface);
  color: var(--text);
  font-size: 12px;
}

.match-input {
  width: 100%;
  min-width: 190px;
}

.num-input {
  width: 92px;
  text-align: right;
}

.src-tag {
  font-size: 11px;
  padding: 2px 7px;
  border-radius: 5px;
  background: var(--subtle);
  border: 1px solid var(--border);
  color: var(--text3);
}

.num {
  text-align: right;
}

.del-btn {
  border: 0;
  background: transparent;
  color: var(--crit);
  font-size: 12px;
  font-weight: 500;
  padding: 3px 6px;
}

.table-state {
  padding: 40px 16px;
  text-align: center;
  color: var(--text3);
}
</style>

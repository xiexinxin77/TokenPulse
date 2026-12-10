<script setup>
import { computed, ref, watch } from 'vue'
import { useFiltersStore } from '../stores/filters'

const props = defineProps({
  open: { type: Boolean, default: false },
  meta: {
    type: Object,
    default: () => ({ modules: [], models: [], projects: [] })
  }
})

const emit = defineEmits(['close'])
const filters = useFiltersStore()

const modelSearch = ref('')
const projectSearch = ref('')
const budgetInput = ref(filters.dailyBudgetM ? String(filters.dailyBudgetM) : '')

watch(
  () => filters.dailyBudgetM,
  (val) => {
    budgetInput.value = val ? String(val) : ''
  }
)

const availableModules = computed(() => {
  const fromMeta = props.meta && Array.isArray(props.meta.modules) ? props.meta.modules : []
  const merged = new Set(fromMeta.concat(filters.modules))
  return Array.from(merged)
})

const filteredModels = computed(() => {
  const fromMeta = props.meta && Array.isArray(props.meta.models) ? props.meta.models : []
  const merged = Array.from(new Set(fromMeta.concat(filters.models)))
  const kw = modelSearch.value.trim().toLowerCase()
  if (!kw) {
    return merged
  }
  return merged.filter((m) => m.toLowerCase().indexOf(kw) !== -1)
})

const filteredProjects = computed(() => {
  const fromMeta = props.meta && Array.isArray(props.meta.projects) ? props.meta.projects : []
  const merged = Array.from(new Set(['未归属'].concat(fromMeta, filters.projects)))
  const kw = projectSearch.value.trim().toLowerCase()
  if (!kw) {
    return merged
  }
  return merged.filter((p) => p.toLowerCase().indexOf(kw) !== -1)
})

const hasActiveChips = computed(() => {
  return filters.activeFilterCount > 0 || filters.compare || filters.dailyBudgetM !== null
})

function applyBudget() {
  const trimmed = budgetInput.value.trim()
  if (!trimmed) {
    filters.setDailyBudgetM(null)
    return
  }
  const parsed = Number(trimmed)
  if (Number.isFinite(parsed) && parsed > 0) {
    filters.setDailyBudgetM(parsed)
  }
}

function clearBudget() {
  budgetInput.value = ''
  filters.setDailyBudgetM(null)
}
</script>

<template>
  <div class="filter-region">
    <!-- Custom Date Picker Strip -->
    <div v-if="filters.range === 'custom'" class="custom-range-bar card">
      <span class="bar-label">自定义统计区间（北京时间）</span>
      <div class="date-inputs">
        <label class="date-field">
          <span>开始</span>
          <input
            type="date"
            :value="filters.customFrom"
            :max="filters.customTo"
            @change="filters.setCustomRange($event.target.value, filters.customTo)"
          />
        </label>
        <span class="date-sep">至</span>
        <label class="date-field">
          <span>结束</span>
          <input
            type="date"
            :value="filters.customTo"
            :min="filters.customFrom"
            @change="filters.setCustomRange(filters.customFrom, $event.target.value)"
          />
        </label>
      </div>
      <span class="bar-hint">跨度 ≤ 7 天按小时分桶，否则按天分桶</span>
    </div>

    <!-- Expanded Multi-Dimension Filter Drawer -->
    <div v-if="open" class="filter-panel card">
      <div class="filter-panel-head">
        <span class="panel-heading">多维筛选与对比设置</span>
        <div class="panel-head-actions">
          <button
            v-if="filters.activeFilterCount > 0"
            type="button"
            class="ghost-link"
            @click="filters.resetDimensionFilters()"
          >
            重置筛选
          </button>
          <button type="button" class="close-btn" @click="emit('close')">收起</button>
        </div>
      </div>

      <div class="filter-grid">
        <!-- Modules -->
        <div class="filter-group">
          <div class="group-title">
            <span>数据源模块</span>
            <span class="group-count">{{ filters.modules.length || '全部' }}</span>
          </div>
          <div class="pill-wrap">
            <button
              v-for="mod in availableModules"
              :key="mod"
              type="button"
              class="check-pill mono"
              :class="{ active: filters.modules.includes(mod) }"
              @click="filters.toggleModule(mod)"
            >
              {{ mod }}
            </button>
            <span v-if="availableModules.length === 0" class="empty-tip">暂无模块数据</span>
          </div>
        </div>

        <!-- Subagent & Compare & Budget -->
        <div class="filter-group">
          <div class="group-title"><span>会话层级与对比</span></div>
          <div class="sub-row">
            <div class="mini-seg" role="group" aria-label="子代理筛选">
              <button
                type="button"
                class="mini-seg-btn"
                :class="{ active: filters.subagent === 'all' }"
                @click="filters.subagent = 'all'"
              >
                全部
              </button>
              <button
                type="button"
                class="mini-seg-btn"
                :class="{ active: filters.subagent === 'main' }"
                @click="filters.subagent = 'main'"
              >
                仅主线
              </button>
              <button
                type="button"
                class="mini-seg-btn"
                :class="{ active: filters.subagent === 'subagent' }"
                @click="filters.subagent = 'subagent'"
              >
                仅子代理
              </button>
            </div>

            <label class="toggle-item">
              <input
                type="checkbox"
                :checked="filters.compare"
                @change="filters.compare = $event.target.checked"
              />
              <span>趋势图叠加“上一周期”虚线</span>
            </label>
          </div>

          <div class="budget-row">
            <span class="budget-label">日预算上限（M Token，可选）：</span>
            <input
              v-model="budgetInput"
              type="number"
              min="0.1"
              step="0.5"
              placeholder="如 6.0"
              class="budget-input mono"
              @keyup.enter="applyBudget"
              @blur="applyBudget"
            />
            <button v-if="filters.dailyBudgetM" type="button" class="ghost-link" @click="clearBudget">
              清除
            </button>
          </div>
        </div>

        <!-- Models -->
        <div class="filter-group">
          <div class="group-title">
            <span>模型（{{ filters.models.length ? `已选 ${filters.models.length}` : '全部' }}）</span>
            <input
              v-model="modelSearch"
              type="search"
              class="mini-search"
              placeholder="筛选模型名..."
            />
          </div>
          <div class="pill-wrap scrollable">
            <button
              v-for="m in filteredModels"
              :key="m"
              type="button"
              class="check-pill mono"
              :class="{ active: filters.models.includes(m) }"
              @click="filters.toggleModel(m)"
            >
              {{ m }}
            </button>
            <span v-if="filteredModels.length === 0" class="empty-tip">无匹配模型</span>
          </div>
        </div>

        <!-- Projects -->
        <div class="filter-group">
          <div class="group-title">
            <span>项目（{{ filters.projects.length ? `已选 ${filters.projects.length}` : '全部' }}）</span>
            <input
              v-model="projectSearch"
              type="search"
              class="mini-search"
              placeholder="筛选项目..."
            />
          </div>
          <div class="pill-wrap scrollable">
            <button
              v-for="p in filteredProjects"
              :key="p"
              type="button"
              class="check-pill"
              :class="{ active: filters.projects.includes(p) }"
              @click="filters.toggleProject(p)"
            >
              {{ p }}
            </button>
            <span v-if="filteredProjects.length === 0" class="empty-tip">无匹配项目</span>
          </div>
        </div>
      </div>
    </div>

    <!-- Active Filter Chips Strip -->
    <div v-if="hasActiveChips" class="active-chips">
      <span class="chips-label">当前筛选：</span>
      <button
        v-for="mod in filters.modules"
        :key="`mod-${mod}`"
        type="button"
        class="active-chip mono"
        @click="filters.toggleModule(mod)"
      >
        模块: {{ mod }} <span aria-hidden="true">×</span>
      </button>
      <button
        v-for="m in filters.models"
        :key="`model-${m}`"
        type="button"
        class="active-chip mono"
        @click="filters.toggleModel(m)"
      >
        模型: {{ m }} <span aria-hidden="true">×</span>
      </button>
      <button
        v-for="p in filters.projects"
        :key="`proj-${p}`"
        type="button"
        class="active-chip"
        @click="filters.toggleProject(p)"
      >
        项目: {{ p }} <span aria-hidden="true">×</span>
      </button>
      <button
        v-if="filters.subagent !== 'all'"
        type="button"
        class="active-chip"
        @click="filters.subagent = 'all'"
      >
        层级: {{ filters.subagent === 'main' ? '仅主线' : '仅子代理' }} <span aria-hidden="true">×</span>
      </button>
      <button
        v-if="filters.compare"
        type="button"
        class="active-chip"
        @click="filters.compare = false"
      >
        对比上一周期 <span aria-hidden="true">×</span>
      </button>
      <button
        v-if="filters.dailyBudgetM"
        type="button"
        class="active-chip mono"
        @click="clearBudget"
      >
        日预算: {{ filters.dailyBudgetM }}M <span aria-hidden="true">×</span>
      </button>
      <button
        v-if="filters.activeFilterCount > 0"
        type="button"
        class="clear-all-btn"
        @click="filters.resetDimensionFilters()"
      >
        清空维度筛选
      </button>
    </div>
  </div>
</template>

<style scoped>
.filter-region {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.card {
  background: var(--surface);
  border: 1px solid var(--border);
  border-radius: 13px;
  box-shadow: var(--shadow);
}

.custom-range-bar {
  padding: 12px 18px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  flex-wrap: wrap;
}

.bar-label {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--text);
}

.date-inputs {
  display: flex;
  align-items: center;
  gap: 10px;
}

.date-field {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--text2);
}

.date-field input {
  height: 30px;
  padding: 0 8px;
  border-radius: 7px;
  border: 1px solid var(--border2);
  background: var(--subtle);
  color: var(--text);
  font-family: var(--font-mono);
  font-size: 12px;
}

.date-sep {
  color: var(--text3);
  font-size: 12px;
}

.bar-hint {
  font-size: 11.5px;
  color: var(--text3);
}

.filter-panel {
  padding: 16px 20px;
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.filter-panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--divider);
}

.panel-heading {
  font-size: 13.5px;
  font-weight: 650;
}

.panel-head-actions {
  display: flex;
  align-items: center;
  gap: 12px;
}

.ghost-link {
  border: 0;
  background: transparent;
  color: var(--brand-text);
  font-size: 12px;
  font-weight: 500;
  padding: 0;
}

.close-btn {
  border: 1px solid var(--border);
  background: var(--subtle);
  color: var(--text2);
  border-radius: 6px;
  padding: 3px 10px;
  font-size: 12px;
}

.filter-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px 22px;
}

@media (max-width: 900px) {
  .filter-grid {
    grid-template-columns: 1fr;
  }
}

.filter-group {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.group-title {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  font-size: 12px;
  font-weight: 600;
  color: var(--text2);
}

.group-count {
  font-size: 11.5px;
  font-weight: 500;
  color: var(--text3);
}

.mini-search {
  height: 26px;
  width: 150px;
  padding: 0 8px;
  border-radius: 6px;
  border: 1px solid var(--border);
  background: var(--subtle);
  color: var(--text);
  font-size: 11.5px;
}

.pill-wrap {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.pill-wrap.scrollable {
  max-height: 92px;
  overflow-y: auto;
  padding-right: 4px;
}

.check-pill {
  padding: 4px 10px;
  border-radius: 7px;
  border: 1px solid var(--border);
  background: var(--subtle);
  color: var(--text2);
  font-size: 11.5px;
  transition: background-color 0.12s ease, border-color 0.12s ease, color 0.12s ease;
}

.check-pill:hover {
  background: var(--hover);
  color: var(--text);
}

.check-pill.active {
  background: var(--brand-soft);
  border-color: var(--brand);
  color: var(--brand-text);
  font-weight: 600;
}

.sub-row {
  display: flex;
  align-items: center;
  gap: 14px;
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
  padding: 4px 10px;
  border-radius: 5px;
  font-size: 12px;
}

.mini-seg-btn.active {
  background: var(--surface);
  color: var(--brand-text);
  font-weight: 600;
  box-shadow: 0 1px 2px rgba(15, 23, 42, 0.08);
}

.toggle-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--text2);
  cursor: pointer;
}

.budget-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.budget-label {
  font-size: 12px;
  color: var(--text3);
}

.budget-input {
  width: 92px;
  height: 28px;
  padding: 0 8px;
  border-radius: 6px;
  border: 1px solid var(--border2);
  background: var(--subtle);
  color: var(--text);
  font-size: 12px;
}

.empty-tip {
  font-size: 12px;
  color: var(--text3);
}

.active-chips {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 7px;
}

.chips-label {
  font-size: 12px;
  color: var(--text3);
}

.active-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 3px 9px;
  border-radius: 999px;
  border: 1px solid var(--border2);
  background: var(--brand-soft);
  color: var(--brand-text);
  font-size: 11.5px;
  font-weight: 500;
}

.clear-all-btn {
  border: 0;
  background: transparent;
  color: var(--text3);
  font-size: 12px;
  padding: 2px 6px;
}

.clear-all-btn:hover {
  color: var(--text);
}
</style>

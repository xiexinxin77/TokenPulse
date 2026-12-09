import { defineStore } from 'pinia'
import { ref } from 'vue'

const STORAGE_KEY = 'tokenpulse-theme'

export const THEME_OPTIONS = [
  { id: 'light', label: '白色', swatch: '#ffffff' },
  { id: 'warm', label: '暖白', swatch: '#f6f4ee' },
  { id: 'dark', label: '深色', swatch: '#151b23' }
]

const VALID_THEMES = new Set(THEME_OPTIONS.map((t) => t.id))

export const useThemeStore = defineStore('theme', () => {
  const saved = typeof localStorage !== 'undefined' ? localStorage.getItem(STORAGE_KEY) : null
  const mode = ref(VALID_THEMES.has(saved) ? saved : 'light')

  function apply(nextMode) {
    mode.value = VALID_THEMES.has(nextMode) ? nextMode : 'light'
    if (typeof document !== 'undefined') {
      document.documentElement.setAttribute('data-theme', mode.value)
    }
    if (typeof localStorage !== 'undefined') {
      localStorage.setItem(STORAGE_KEY, mode.value)
    }
  }

  function toggle() {
    const idx = THEME_OPTIONS.findIndex((t) => t.id === mode.value)
    const next = THEME_OPTIONS[(idx + 1) % THEME_OPTIONS.length]
    apply(next.id)
  }

  apply(mode.value)

  return { mode, options: THEME_OPTIONS, apply, toggle }
})

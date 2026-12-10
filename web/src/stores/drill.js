import { defineStore } from 'pinia'
import { computed, ref } from 'vue'

export const useDrillStore = defineStore('drill', () => {
  const stack = ref([])

  const isOpen = computed(() => stack.value.length > 0)
  const current = computed(() => (stack.value.length > 0 ? stack.value[stack.value.length - 1] : null))
  const canGoBack = computed(() => stack.value.length > 1)

  function openRequestsList(title, params, clientFilter) {
    stack.value = [{
      mode: 'requests',
      title: title || '请求列表',
      params: Object.assign({}, params || {}),
      clientFilter: clientFilter || null
    }]
  }

  function openRequestDetail(eventId, pushToStack = false) {
    if (!eventId) {
      return
    }
    const entry = {
      mode: 'request',
      title: '请求详情',
      eventId
    }
    if (pushToStack && stack.value.length > 0) {
      stack.value = stack.value.concat([entry])
    } else {
      stack.value = [entry]
    }
  }

  function openSessionTimeline(module, sessionId, pushToStack = false) {
    if (!module || !sessionId) {
      return
    }
    const entry = {
      mode: 'session',
      title: '会话时间线',
      module,
      sessionId
    }
    if (pushToStack && stack.value.length > 0) {
      stack.value = stack.value.concat([entry])
    } else {
      stack.value = [entry]
    }
  }

  function goBack() {
    if (stack.value.length > 1) {
      stack.value = stack.value.slice(0, stack.value.length - 1)
    } else {
      close()
    }
  }

  function close() {
    stack.value = []
  }

  return {
    stack,
    isOpen,
    current,
    canGoBack,
    openRequestsList,
    openRequestDetail,
    openSessionTimeline,
    goBack,
    close
  }
})

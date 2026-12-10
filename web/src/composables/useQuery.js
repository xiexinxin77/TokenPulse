import { onBeforeUnmount, ref } from 'vue'

export function useQuery(fetcher) {
  const data = ref(null)
  const loading = ref(false)
  const error = ref('')
  let controller = null
  let seq = 0

  function abort() {
    if (controller) {
      controller.abort()
      controller = null
    }
  }

  async function execute(...args) {
    abort()
    const currentSeq = ++seq
    controller = new AbortController()
    const signal = controller.signal
    loading.value = true
    error.value = ''
    try {
      const result = await fetcher(...args, { signal })
      if (currentSeq === seq) {
        data.value = result
        loading.value = false
      }
      return result
    } catch (err) {
      if (err && err.name === 'AbortError') {
        return null
      }
      if (currentSeq === seq) {
        error.value = err && err.message ? err.message : '请求失败'
        loading.value = false
      }
      return null
    }
  }

  onBeforeUnmount(() => {
    abort()
  })

  return { data, loading, error, execute, abort }
}

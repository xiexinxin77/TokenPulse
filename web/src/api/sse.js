export function connectEventStream(handlers, options) {
  if (typeof EventSource === 'undefined') {
    return { close() {} }
  }
  const opts = options || {}
  const params = new URLSearchParams()
  if (Array.isArray(opts.modules) && opts.modules.length > 0) {
    params.set('modules', opts.modules.join(','))
  }
  const qs = params.toString()
  const url = qs ? `/api/v1/stream?${qs}` : '/api/v1/stream'
  const es = new EventSource(url)

  const parseData = (evt) => {
    try {
      return JSON.parse(evt.data)
    } catch {
      return null
    }
  }

  es.onopen = () => {
    if (handlers && typeof handlers.onOpen === 'function') {
      handlers.onOpen()
    }
  }

  es.onerror = () => {
    if (handlers && typeof handlers.onError === 'function') {
      handlers.onError(es.readyState)
    }
  }

  es.addEventListener('usage', (evt) => {
    const data = parseData(evt)
    if (data && handlers && typeof handlers.onUsage === 'function') {
      handlers.onUsage(data)
    }
  })

  es.addEventListener('aggregates-updated', (evt) => {
    const data = parseData(evt)
    if (data && handlers && typeof handlers.onAggregatesUpdated === 'function') {
      handlers.onAggregatesUpdated(data)
    }
  })

  es.addEventListener('source-status', (evt) => {
    const data = parseData(evt)
    if (data && handlers && typeof handlers.onSourceStatus === 'function') {
      handlers.onSourceStatus(data)
    }
  })

  es.addEventListener('anomaly', (evt) => {
    const data = parseData(evt)
    if (data && handlers && typeof handlers.onAnomaly === 'function') {
      handlers.onAnomaly(data)
    }
  })

  return {
    close() {
      es.close()
    }
  }
}

import { defineStore } from 'pinia'
import { ref } from 'vue'
import { connectEventStream } from '../api/sse'

export const MAX_LIVE_EVENTS = 500
const REFRESH_THROTTLE_MS = 1000

export function mergeLiveEvents(existing, incoming, maxItems = MAX_LIVE_EVENTS) {
  const prev = Array.isArray(existing) ? existing : []
  const next = Array.isArray(incoming) ? incoming : []
  if (next.length === 0) {
    return prev
  }

  // Incoming items arrive newest-last or newest-first; sort descending by ts so newest sits at top.
  const combined = next.slice().concat(prev)
  const deduped = []
  const seen = new Set()
  for (let i = 0; i < combined.length; i++) {
    const item = combined[i]
    if (!item || !item.eventId) {
      continue
    }
    if (seen.has(item.eventId)) {
      continue
    }
    seen.add(item.eventId)
    deduped.push(item)
  }
  deduped.sort((a, b) => {
    const ta = Date.parse(a.ts || '') || 0
    const tb = Date.parse(b.ts || '') || 0
    if (tb !== ta) {
      return tb - ta
    }
    return String(b.eventId).localeCompare(String(a.eventId))
  })
  return deduped.slice(0, maxItems)
}

export const useLiveStore = defineStore('live', () => {
  const status = ref('connecting')
  const paused = ref(false)
  const events = ref([])
  const totalReceived = ref(0)
  const aggregateVersion = ref(0)
  const lastAggregateEvent = ref(null)
  const sourceStatus = ref(null)
  const lastAnomaly = ref(null)

  let streamHandle = null
  let throttleTimer = null
  let pendingAggPayload = null

  function scheduleAggregateBump(payload) {
    pendingAggPayload = payload
    if (throttleTimer !== null) {
      return
    }
    throttleTimer = setTimeout(() => {
      throttleTimer = null
      lastAggregateEvent.value = pendingAggPayload
      pendingAggPayload = null
      aggregateVersion.value += 1
    }, REFRESH_THROTTLE_MS)
  }

  function start() {
    if (streamHandle) {
      return
    }
    status.value = 'connecting'
    streamHandle = connectEventStream({
      onOpen() {
        status.value = paused.value ? 'paused' : 'connected'
      },
      onError() {
        status.value = 'reconnecting'
      },
      onUsage(payload) {
        const items = Array.isArray(payload.items) ? payload.items : []
        const count = Number(payload.totalCount || items.length || 0)
        totalReceived.value += count
        if (!paused.value && items.length > 0) {
          events.value = mergeLiveEvents(events.value, items, MAX_LIVE_EVENTS)
        }
      },
      onAggregatesUpdated(payload) {
        scheduleAggregateBump(payload)
      },
      onSourceStatus(payload) {
        sourceStatus.value = payload
      },
      onAnomaly(payload) {
        lastAnomaly.value = payload
      }
    })
  }

  function stop() {
    if (throttleTimer !== null) {
      clearTimeout(throttleTimer)
      throttleTimer = null
    }
    if (streamHandle) {
      streamHandle.close()
      streamHandle = null
    }
    status.value = 'disconnected'
  }

  function togglePause() {
    paused.value = !paused.value
    if (streamHandle && status.value !== 'reconnecting') {
      status.value = paused.value ? 'paused' : 'connected'
    }
  }

  function seedEvents(initialItems) {
    if (events.value.length === 0 && Array.isArray(initialItems) && initialItems.length > 0) {
      events.value = mergeLiveEvents([], initialItems, MAX_LIVE_EVENTS)
    }
  }

  function clearEvents() {
    events.value = []
  }

  return {
    status,
    paused,
    events,
    totalReceived,
    aggregateVersion,
    lastAggregateEvent,
    sourceStatus,
    lastAnomaly,
    start,
    stop,
    togglePause,
    seedEvents,
    clearEvents
  }
})

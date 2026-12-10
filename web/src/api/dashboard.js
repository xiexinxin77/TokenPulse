import { apiGet, apiWrite } from './client'

export function buildQueryString(params) {
  if (!params) {
    return ''
  }
  const search = new URLSearchParams()
  const keys = Object.keys(params)
  for (let i = 0; i < keys.length; i++) {
    const key = keys[i]
    const val = params[key]
    if (val === undefined || val === null || val === '') {
      continue
    }
    if (Array.isArray(val)) {
      if (val.length > 0) {
        search.set(key, val.join(','))
      }
    } else {
      search.set(key, String(val))
    }
  }
  const qs = search.toString()
  return qs ? `?${qs}` : ''
}

export function fetchHealth(options) {
  return apiGet('/health', options)
}

export function fetchMeta(options) {
  return apiGet('/meta', options)
}

export function fetchOverview(params, options) {
  return apiGet(`/overview${buildQueryString(params)}`, options)
}

export function fetchTimeseries(params, options) {
  return apiGet(`/timeseries${buildQueryString(params)}`, options)
}

export function fetchBreakdown(params, options) {
  return apiGet(`/breakdown${buildQueryString(params)}`, options)
}

export function fetchHeatmap(params, options) {
  return apiGet(`/heatmap${buildQueryString(params)}`, options)
}

export function fetchRequests(params, options) {
  return apiGet(`/requests${buildQueryString(params)}`, options)
}

export function fetchRequestDetail(eventId, options) {
  return apiGet(`/requests/${encodeURIComponent(eventId)}`, options)
}

export function fetchRequestRaw(eventId, reveal = false, options) {
  const qs = reveal ? '?reveal=true' : '?reveal=false'
  return apiGet(`/requests/${encodeURIComponent(eventId)}/raw${qs}`, options)
}

export function fetchSessions(params, options) {
  return apiGet(`/sessions${buildQueryString(params)}`, options)
}

export function fetchSessionTimeline(module, sessionId, options) {
  return apiGet(`/sessions/${encodeURIComponent(module)}/${encodeURIComponent(sessionId)}`, options)
}

export function fetchSources(options) {
  return apiGet('/sources', options)
}

export function fetchSourceErrors(module, limit = 100, options) {
  return apiGet(`/sources/${encodeURIComponent(module)}/errors${buildQueryString({ limit })}`, options)
}

export function rescanSource(module, options) {
  return apiWrite('POST', `/sources/${encodeURIComponent(module)}/rescan`, undefined, options)
}

export function fetchPricing(options) {
  return apiGet('/pricing', options)
}

export function updatePricing(pricingTable, options) {
  return apiWrite('PUT', '/pricing', pricingTable, options)
}

export function searchGlobal(q, limit = 12, options) {
  return apiGet(`/search${buildQueryString({ q, limit })}`, options)
}

export function fetchAnomalies(params, options) {
  return apiGet(`/anomalies${buildQueryString(params)}`, options)
}

export function dismissAnomaly(anomalyId, options) {
  return apiWrite('POST', `/anomalies/${encodeURIComponent(anomalyId)}/dismiss`, undefined, options)
}

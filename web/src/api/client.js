const BASE = '/api/v1'

export async function apiGet(path, options) {
  const opts = options || {}
  const response = await fetch(`${BASE}${path}`, {
    method: 'GET',
    signal: opts.signal
  })
  return parseJson(response)
}

export async function apiWrite(method, path, body, options) {
  const opts = options || {}
  const headers = {
    'X-TokenPulse': '1'
  }
  const init = {
    method,
    headers,
    signal: opts.signal
  }
  if (body !== undefined) {
    headers['Content-Type'] = 'application/json'
    init.body = JSON.stringify(body)
  }
  const response = await fetch(`${BASE}${path}`, init)
  return parseJson(response)
}

async function parseJson(response) {
  const data = await response.json().catch(() => null)
  if (!response.ok) {
    const message = data && data.error && data.error.message
      ? data.error.message
      : `HTTP ${response.status}`
    throw new Error(message)
  }
  return data
}

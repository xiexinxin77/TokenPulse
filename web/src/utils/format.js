const BEIJING_OFFSET_MS = 8 * 60 * 60 * 1000
const DAY_MS = 24 * 60 * 60 * 1000
const HOUR_MS = 60 * 60 * 1000

function pad2(n) {
  return String(n).padStart(2, '0')
}

export function formatCompactTokens(value) {
  if (value === null || value === undefined || Number.isNaN(Number(value))) {
    return '—'
  }
  const n = Number(value)
  if (Math.abs(n) >= 1_000_000_000) {
    return `${(n / 1_000_000_000).toFixed(1)}B`
  }
  if (Math.abs(n) >= 1_000_000) {
    return `${(n / 1_000_000).toFixed(1)}M`
  }
  if (Math.abs(n) >= 1_000) {
    return `${(n / 1_000).toFixed(1)}K`
  }
  return String(Math.round(n))
}

export function formatInteger(value) {
  if (value === null || value === undefined || Number.isNaN(Number(value))) {
    return '—'
  }
  return Math.round(Number(value)).toLocaleString('en-US')
}

export function formatUsd(value) {
  if (value === null || value === undefined || Number.isNaN(Number(value))) {
    return '—'
  }
  const n = Number(value)
  if (Math.abs(n) > 0 && Math.abs(n) < 0.01) {
    return `$${n.toFixed(4)}`
  }
  return `$${n.toLocaleString('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`
}

export function formatPercent(ratio, digits = 1) {
  if (ratio === null || ratio === undefined || Number.isNaN(Number(ratio))) {
    return '—'
  }
  return `${(Number(ratio) * 100).toFixed(digits)}%`
}

export function formatSignedPercent(changeRate) {
  if (changeRate === null || changeRate === undefined || Number.isNaN(Number(changeRate))) {
    return '—'
  }
  const pct = Number(changeRate) * 100
  if (Math.abs(pct) < 0.05) {
    return '0.0%'
  }
  const arrow = pct > 0 ? '↑ +' : '↓ '
  return `${arrow}${pct.toFixed(1)}%`
}

export function toBeijingParts(input) {
  const date = input instanceof Date ? input : new Date(input)
  if (Number.isNaN(date.getTime())) {
    return null
  }
  const shifted = new Date(date.getTime() + BEIJING_OFFSET_MS)
  return {
    year: shifted.getUTCFullYear(),
    month: shifted.getUTCMonth() + 1,
    day: shifted.getUTCDate(),
    hour: shifted.getUTCHours(),
    minute: shifted.getUTCMinutes(),
    second: shifted.getUTCSeconds()
  }
}

export function formatBeijingIso(input) {
  const p = toBeijingParts(input)
  if (!p) {
    return ''
  }
  return `${p.year}-${pad2(p.month)}-${pad2(p.day)}T${pad2(p.hour)}:${pad2(p.minute)}:${pad2(p.second)}+08:00`
}

export function formatBeijingDate(input) {
  const p = toBeijingParts(input)
  if (!p) {
    return '—'
  }
  return `${p.year}-${pad2(p.month)}-${pad2(p.day)}`
}

export function formatBeijingDateTime(input) {
  const p = toBeijingParts(input)
  if (!p) {
    return '—'
  }
  return `${p.year}-${pad2(p.month)}-${pad2(p.day)} ${pad2(p.hour)}:${pad2(p.minute)}`
}

export function formatBucketLabel(iso, bucket) {
  const p = toBeijingParts(iso)
  if (!p) {
    return ''
  }
  if (bucket === 'hour') {
    return `${pad2(p.month)}/${pad2(p.day)} ${pad2(p.hour)}:00`
  }
  return `${pad2(p.month)}/${pad2(p.day)}`
}

export function beijingDateStartMs(dateStr) {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(String(dateStr || '').trim())
  if (!match) {
    return null
  }
  const y = Number(match[1])
  const m = Number(match[2])
  const d = Number(match[3])
  return Date.UTC(y, m - 1, d, 0, 0, 0) - BEIJING_OFFSET_MS
}

export function resolveDateRange(range, customFrom, customTo, nowInput) {
  const now = nowInput instanceof Date ? nowInput : new Date()
  const nowMs = now.getTime()
  const todayStr = formatBeijingDate(now)
  const todayStartMs = beijingDateStartMs(todayStr)

  if (range === 'today' || range === '1d') {
    const endMs = Math.max(nowMs, todayStartMs + 60_000)
    return {
      from: formatBeijingIso(new Date(todayStartMs)),
      to: formatBeijingIso(new Date(endMs)),
      bucket: 'hour',
      days: 1,
      subtitle: `${todayStr} 00:00 至当前`
    }
  }

  if (range === '24h') {
    const startMs = Math.floor((nowMs - DAY_MS) / HOUR_MS) * HOUR_MS
    return {
      from: formatBeijingIso(new Date(startMs)),
      to: formatBeijingIso(new Date(nowMs)),
      bucket: 'hour',
      days: 1,
      subtitle: `${formatBeijingDateTime(new Date(startMs))} 至当前（近 24 小时）`
    }
  }

  if (range === '7d') {
    const startMs = todayStartMs - 6 * DAY_MS
    const startStr = formatBeijingDate(new Date(startMs))
    return {
      from: formatBeijingIso(new Date(startMs)),
      to: formatBeijingIso(new Date(nowMs)),
      bucket: 'hour',
      days: 7,
      subtitle: `${startStr} 至 ${todayStr}（7 天）`
    }
  }

  if (range === '90d') {
    const startMs = todayStartMs - 89 * DAY_MS
    const startStr = formatBeijingDate(new Date(startMs))
    return {
      from: formatBeijingIso(new Date(startMs)),
      to: formatBeijingIso(new Date(nowMs)),
      bucket: 'day',
      days: 90,
      subtitle: `${startStr} 至 ${todayStr}（90 天）`
    }
  }

  if (range === 'custom') {
    const parsedFrom = beijingDateStartMs(customFrom)
    const parsedTo = beijingDateStartMs(customTo)
    if (parsedFrom !== null && parsedTo !== null && parsedFrom <= parsedTo) {
      const endExclusiveMs = parsedTo + DAY_MS
      const days = Math.max(1, Math.round((endExclusiveMs - parsedFrom) / DAY_MS))
      const bucket = days <= 7 ? 'hour' : 'day'
      return {
        from: formatBeijingIso(new Date(parsedFrom)),
        to: formatBeijingIso(new Date(endExclusiveMs)),
        bucket,
        days,
        subtitle: `${customFrom} 至 ${customTo}（${days} 天）`
      }
    }
  }

  // Default: 30d
  const startMs = todayStartMs - 29 * DAY_MS
  const startStr = formatBeijingDate(new Date(startMs))
  return {
    from: formatBeijingIso(new Date(startMs)),
    to: formatBeijingIso(new Date(nowMs)),
    bucket: 'day',
    days: 30,
    subtitle: `${startStr} 至 ${todayStr}（30 天）`
  }
}

export function escapeCsvCell(value) {
  const text = value === null || value === undefined ? '' : String(value)
  if (/[",\n\r]/.test(text)) {
    return `"${text.replace(/"/g, '""')}"`
  }
  return text
}

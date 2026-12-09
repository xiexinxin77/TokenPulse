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

export function formatUsd(value) {
  if (value === null || value === undefined || Number.isNaN(Number(value))) {
    return '—'
  }
  const n = Number(value)
  if (n > 0 && n < 0.01) {
    return `$${n.toFixed(4)}`
  }
  return `$${n.toFixed(2)}`
}

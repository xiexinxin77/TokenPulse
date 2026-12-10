import { describe, expect, it } from 'vitest'
import {
  escapeCsvCell,
  formatBeijingDate,
  formatBucketLabel,
  formatCompactTokens,
  formatPercent,
  formatSignedPercent,
  formatUsd,
  resolveDateRange
} from './format'

describe('format helpers', () => {
  it('formats token counts compactly', () => {
    expect(formatCompactTokens(0)).toBe('0')
    expect(formatCompactTokens(950)).toBe('950')
    expect(formatCompactTokens(1540)).toBe('1.5K')
    expect(formatCompactTokens(67_700_000)).toBe('67.7M')
    expect(formatCompactTokens(1_250_000_000)).toBe('1.3B')
    expect(formatCompactTokens(null)).toBe('—')
  })

  it('formats USD values and percentages', () => {
    expect(formatUsd(0)).toBe('$0.00')
    expect(formatUsd(436.46)).toBe('$436.46')
    expect(formatUsd(1234.5)).toBe('$1,234.50')
    expect(formatUsd(0.0033)).toBe('$0.0033')
    expect(formatUsd(undefined)).toBe('—')

    expect(formatPercent(0.5194)).toBe('51.9%')
    expect(formatSignedPercent(0.239)).toBe('↑ +23.9%')
    expect(formatSignedPercent(-0.125)).toBe('↓ -12.5%')
    expect(formatSignedPercent(0)).toBe('0.0%')
    expect(formatSignedPercent(null)).toBe('—')
  })

  it('resolves Beijing Time date ranges and bucket granularity', () => {
    // 2026-04-10 15:30:00+08:00 == 2026-04-10T07:30:00Z
    const fixedNow = new Date('2026-04-10T07:30:00Z')
    expect(formatBeijingDate(fixedNow)).toBe('2026-04-10')

    const today = resolveDateRange('today', '', '', fixedNow)
    expect(today.from).toBe('2026-04-10T00:00:00+08:00')
    expect(today.to).toBe('2026-04-10T15:30:00+08:00')
    expect(today.bucket).toBe('hour')

    const d7 = resolveDateRange('7d', '', '', fixedNow)
    expect(d7.from).toBe('2026-04-04T00:00:00+08:00')
    expect(d7.bucket).toBe('hour')
    expect(d7.days).toBe(7)

    const d30 = resolveDateRange('30d', '', '', fixedNow)
    expect(d30.from).toBe('2026-03-12T00:00:00+08:00')
    expect(d30.bucket).toBe('day')
    expect(d30.days).toBe(30)

    const customShort = resolveDateRange('custom', '2026-04-01', '2026-04-03', fixedNow)
    expect(customShort.from).toBe('2026-04-01T00:00:00+08:00')
    expect(customShort.to).toBe('2026-04-04T00:00:00+08:00')
    expect(customShort.bucket).toBe('hour')
    expect(customShort.days).toBe(3)

    const customLong = resolveDateRange('custom', '2026-03-01', '2026-03-20', fixedNow)
    expect(customLong.bucket).toBe('day')
    expect(customLong.days).toBe(20)
  })

  it('formats bucket labels and escapes CSV values safely', () => {
    expect(formatBucketLabel('2026-04-10T14:00:00+08:00', 'hour')).toBe('04/10 14:00')
    expect(formatBucketLabel('2026-04-10T00:00:00+08:00', 'day')).toBe('04/10')
    expect(escapeCsvCell('a,b')).toBe('"a,b"')
    expect(escapeCsvCell('say "hi"')).toBe('"say ""hi"""')
  })
})

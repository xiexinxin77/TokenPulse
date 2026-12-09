import { describe, expect, it } from 'vitest'
import { formatCompactTokens, formatUsd } from './format'

describe('format helpers', () => {
  it('formats token counts compactly', () => {
    expect(formatCompactTokens(0)).toBe('0')
    expect(formatCompactTokens(950)).toBe('950')
    expect(formatCompactTokens(1540)).toBe('1.5K')
    expect(formatCompactTokens(67_700_000)).toBe('67.7M')
    expect(formatCompactTokens(null)).toBe('—')
  })

  it('formats USD values with precision for small costs', () => {
    expect(formatUsd(0)).toBe('$0.00')
    expect(formatUsd(436.46)).toBe('$436.46')
    expect(formatUsd(0.0033)).toBe('$0.0033')
    expect(formatUsd(undefined)).toBe('—')
  })
})

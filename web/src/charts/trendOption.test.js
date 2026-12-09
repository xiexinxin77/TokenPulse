import { describe, expect, it } from 'vitest'
import { buildTrendOption } from './trendOption'

describe('buildTrendOption', () => {
  it('highlights bars exceeding the daily budget threshold in alert colors', () => {
    const option = buildTrendOption(
      [
        { label: '12/03', input: 3.0, output: 1.5 },
        { label: '12/04', input: 4.1, output: 2.1 }
      ],
      { in: '#1a73e8', out: '#34a853', alert: '#ea4335', alertSoft: '#f28b82' },
      6.0
    )

    expect(option.xAxis.data).toEqual(['12/03', '12/04'])
    expect(option.series[0].data[0].itemStyle.color).toBe('#1a73e8')
    expect(option.series[1].data[0].itemStyle.color).toBe('#34a853')
    expect(option.series[0].data[1].itemStyle.color).toBe('#f28b82')
    expect(option.series[1].data[1].itemStyle.color).toBe('#ea4335')
    expect(option.series[1].markLine.data[0].yAxis).toBe(6.0)
  })

  it('handles empty data gracefully', () => {
    const option = buildTrendOption([], {}, 6.0)
    expect(option.xAxis.data).toEqual([])
    expect(option.series[0].data).toEqual([])
  })
})

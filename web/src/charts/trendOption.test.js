import { describe, expect, it } from 'vitest'
import { buildTrendOption, fillTimeBuckets } from './trendOption'

describe('trendOption', () => {
  it('fills sparse daily points across Beijing Time range', () => {
    const filled = fillTimeBuckets(
      [
        { ts: '2026-04-01T00:00:00+08:00', totalTokens: 1000, inputUncached: 600, output: 400 },
        { ts: '2026-04-03T00:00:00+08:00', totalTokens: 2000, inputUncached: 1200, output: 800 }
      ],
      '2026-04-01T00:00:00+08:00',
      '2026-04-04T00:00:00+08:00',
      'day'
    )

    expect(filled).toHaveLength(3)
    expect(filled[0].totalTokens).toBe(1000)
    expect(filled[1].totalTokens).toBe(0)
    expect(filled[2].totalTokens).toBe(2000)
  })

  it('builds 4-layer token stack with optional budget markLine and alert highlight', () => {
    const option = buildTrendOption({
      points: [
        {
          ts: '2026-04-01T00:00:00+08:00',
          requests: 10,
          totalTokens: 4_000_000,
          inputUncached: 1_500_000,
          cacheRead: 1_000_000,
          cacheWrite: 500_000,
          output: 1_000_000
        },
        {
          ts: '2026-04-02T00:00:00+08:00',
          requests: 20,
          totalTokens: 7_000_000,
          inputUncached: 3_000_000,
          cacheRead: 1_500_000,
          cacheWrite: 500_000,
          output: 2_000_000
        }
      ],
      from: '2026-04-01T00:00:00+08:00',
      to: '2026-04-03T00:00:00+08:00',
      bucket: 'day',
      metric: 'tokens',
      stackBy: 'tokenType',
      dailyBudgetTokens: 6_000_000,
      palette: {
        in: '#1a73e8',
        out: '#34a853',
        cr: '#0d9488',
        cw: '#d97706',
        alert: '#ea4335',
        alertSoft: '#f28b82'
      }
    })

    expect(option.xAxis.data).toEqual(['04/01', '04/02'])
    expect(option.series).toHaveLength(4)
    expect(option.series[0].data[0].itemStyle.color).toBe('#1a73e8')
    expect(option.series[3].data[0].itemStyle.color).toBe('#34a853')
    expect(option.series[0].data[1].itemStyle.color).toBe('#f28b82')
    expect(option.series[3].data[1].itemStyle.color).toBe('#ea4335')
    expect(option.series[3].markLine.data[0].yAxis).toBe(6_000_000)
  })

  it('adds dashed previous-period comparison line when compare is enabled', () => {
    const option = buildTrendOption({
      points: [
        { ts: '2026-04-02T00:00:00+08:00', requests: 2, totalTokens: 500, costUsd: 1.5 }
      ],
      previousPoints: [
        { ts: '2026-04-01T00:00:00+08:00', requests: 1, totalTokens: 300, costUsd: 0.8 }
      ],
      from: '2026-04-02T00:00:00+08:00',
      to: '2026-04-03T00:00:00+08:00',
      previousFrom: '2026-04-01T00:00:00+08:00',
      previousTo: '2026-04-02T00:00:00+08:00',
      bucket: 'day',
      metric: 'cost',
      stackBy: 'tokenType',
      compare: true
    })

    expect(option.series).toHaveLength(2)
    expect(option.series[0].type).toBe('bar')
    expect(option.series[1].type).toBe('line')
    expect(option.series[1].lineStyle.type).toBe('dashed')
    expect(option.series[1].data).toEqual([0.8])
  })

  it('handles empty input without throwing', () => {
    const option = buildTrendOption({ points: [], bucket: 'day', metric: 'tokens' })
    expect(option.xAxis.data).toEqual([])
    expect(option.series[0].data).toEqual([])
  })
})

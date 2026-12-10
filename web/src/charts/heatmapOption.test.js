import { describe, expect, it } from 'vitest'
import { buildHeatmapOption, findHeatmapPeak } from './heatmapOption'
import { buildSparklineGeometry } from './sparklineOption'

describe('heatmapOption and sparkline', () => {
  it('maps ISO dayOfWeek 1..7 from top to bottom and locates peak cell', () => {
    const heatmapData = {
      metric: 'tokens',
      agg: 'sum',
      max: 12000,
      cells: [
        { dayOfWeek: 1, hour: 9, value: 4000 },
        { dayOfWeek: 3, hour: 15, value: 12000 },
        { dayOfWeek: 7, hour: 22, value: 0 }
      ]
    }

    const peak = findHeatmapPeak(heatmapData)
    expect(peak).toEqual({
      dayOfWeek: 3,
      dayLabel: '周三',
      hour: 15,
      value: 12000
    })

    const option = buildHeatmapOption(heatmapData, { h0: '#eee', h5: '#111' }, 'tokens')
    expect(option.yAxis.data[6]).toBe('周一')
    expect(option.yAxis.data[0]).toBe('周日')
    expect(option.series[0].data).toEqual([
      [9, 6, 4000],
      [15, 4, 12000],
      [22, 0, 0]
    ])
    expect(option.visualMap.pieces).toHaveLength(6)
  })

  it('generates SVG paths for sparklines and handles flat/short arrays', () => {
    const geo = buildSparklineGeometry([10, 40, 20, 80], 88, 26)
    expect(geo.hasData).toBe(true)
    expect(geo.linePath.startsWith('M0 ')).toBe(true)
    expect(geo.areaPath.endsWith('Z')).toBe(true)

    expect(buildSparklineGeometry([5]).hasData).toBe(false)
    expect(buildSparklineGeometry([0, 0, 0]).hasData).toBe(false)
  })
})

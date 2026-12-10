import { describe, expect, it } from 'vitest'
import { parseFiltersFromQuery, queryKey, serializeFiltersToQuery } from './filters'

describe('filters URL synchronization', () => {
  it('parses defaults cleanly from an empty query', () => {
    const fixedNow = new Date('2026-04-10T07:30:00Z')
    const state = parseFiltersFromQuery({}, fixedNow)
    expect(state.range).toBe('30d')
    expect(state.modules).toEqual([])
    expect(state.models).toEqual([])
    expect(state.projects).toEqual([])
    expect(state.subagent).toBe('all')
    expect(state.metric).toBe('tokens')
    expect(state.stackBy).toBe('tokenType')
    expect(state.compare).toBe(false)
    expect(state.dailyBudgetM).toBeNull()
    expect(serializeFiltersToQuery(state)).toEqual({})
  })

  it('round-trips multi-dimension filters, custom dates, compare and budget', () => {
    const incoming = {
      range: 'custom',
      from: '2026-04-01',
      to: '2026-04-07',
      modules: 'claude-code,codex,claude-code',
      models: 'claude-sonnet-4-6,gpt-5',
      projects: 'TokenPulse,未归属',
      subagent: 'main',
      metric: 'cost',
      stackBy: 'module',
      compare: '1',
      hmAgg: 'avg',
      hmMetric: 'cost',
      bdMetric: 'cost',
      budget: '6.5'
    }

    const parsed = parseFiltersFromQuery(incoming)
    expect(parsed.range).toBe('custom')
    expect(parsed.customFrom).toBe('2026-04-01')
    expect(parsed.customTo).toBe('2026-04-07')
    expect(parsed.modules).toEqual(['claude-code', 'codex'])
    expect(parsed.models).toEqual(['claude-sonnet-4-6', 'gpt-5'])
    expect(parsed.projects).toEqual(['TokenPulse', '未归属'])
    expect(parsed.subagent).toBe('main')
    expect(parsed.metric).toBe('cost')
    expect(parsed.stackBy).toBe('module')
    expect(parsed.compare).toBe(true)
    expect(parsed.heatmapAgg).toBe('avg')
    expect(parsed.heatmapMetric).toBe('cost')
    expect(parsed.breakdownMetric).toBe('cost')
    expect(parsed.dailyBudgetM).toBe(6.5)

    const serialized = serializeFiltersToQuery(parsed)
    expect(serialized).toEqual({
      range: 'custom',
      from: '2026-04-01',
      to: '2026-04-07',
      modules: 'claude-code,codex',
      models: 'claude-sonnet-4-6,gpt-5',
      projects: 'TokenPulse,未归属',
      subagent: 'main',
      metric: 'cost',
      stackBy: 'module',
      compare: '1',
      hmAgg: 'avg',
      hmMetric: 'cost',
      bdMetric: 'cost',
      budget: '6.5'
    })
  })

  it('ignores invalid query values and normalizes query keys deterministically', () => {
    const parsed = parseFiltersFromQuery({
      range: 'bogus',
      subagent: 'unknown',
      metric: 'hack',
      budget: '-5'
    })
    expect(parsed.range).toBe('30d')
    expect(parsed.subagent).toBe('all')
    expect(parsed.metric).toBe('tokens')
    expect(parsed.dailyBudgetM).toBeNull()

    expect(queryKey({ b: '2', a: '1' })).toBe(queryKey({ a: '1', b: '2' }))
  })
})

import { describe, expect, it } from 'vitest'
import { MAX_LIVE_EVENTS, mergeLiveEvents } from './live'

describe('live store ring buffer', () => {
  it('deduplicates by eventId, sorts newest-first, and caps at 500 items', () => {
    const existing = [
      { eventId: 'e-1', ts: '2026-04-10T10:00:00+08:00', totalTokens: 100 },
      { eventId: 'e-2', ts: '2026-04-10T10:01:00+08:00', totalTokens: 200 }
    ]
    const incoming = [
      { eventId: 'e-2', ts: '2026-04-10T10:01:00+08:00', totalTokens: 350 },
      { eventId: 'e-3', ts: '2026-04-10T10:02:00+08:00', totalTokens: 500 }
    ]

    const merged = mergeLiveEvents(existing, incoming)
    expect(merged.map((e) => e.eventId)).toEqual(['e-3', 'e-2', 'e-1'])
    expect(merged[1].totalTokens).toBe(350)

    const overflow = []
    for (let i = 0; i < 620; i++) {
      overflow.push({
        eventId: `bulk-${i}`,
        ts: new Date(Date.UTC(2026, 3, 10, 0, 0, i)).toISOString(),
        totalTokens: i
      })
    }
    const capped = mergeLiveEvents([], overflow)
    expect(capped).toHaveLength(MAX_LIVE_EVENTS)
    expect(capped[0].eventId).toBe('bulk-619')
  })
})

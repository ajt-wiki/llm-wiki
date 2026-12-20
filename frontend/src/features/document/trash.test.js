import { describe, expect, it } from 'vitest'
import { daysUntilPurge } from './trash'

describe('daysUntilPurge', () => {
  const now = new Date('2026-12-20T09:00:00Z')

  it('남은 날을 올려 센다', () => {
    expect(daysUntilPurge('2027-01-19T09:00:00Z', now)).toBe(30)
    expect(daysUntilPurge('2026-12-21T08:00:00Z', now)).toBe(1)
  })

  it('지울 때가 지났어도 아직 목록에 있으면 1일로 보인다', () => {
    expect(daysUntilPurge('2026-12-19T09:00:00Z', now)).toBe(1)
  })
})

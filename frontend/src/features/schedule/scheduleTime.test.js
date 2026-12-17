import { describe, expect, it } from 'vitest'
import { endFollowing } from './scheduleTime'

describe('시작을 옮겼을 때의 종료', () => {
  it('걸리는 시간은 그대로 두고 함께 옮긴다', () => {
    expect(
      endFollowing({ previousStart: '2026-12-17T09:00', start: '2026-12-20T14:30', end: '2026-12-17T10:00' }),
    ).toBe('2026-12-20T15:30')
  })

  it('종료가 시작보다 빨랐으면 한 시간 뒤로 맞춘다', () => {
    expect(
      endFollowing({ previousStart: '2026-12-17T09:00', start: '2026-12-20T14:00', end: '2026-12-17T08:00' }),
    ).toBe('2026-12-20T15:00')
  })

  it('아직 다 적지 않았으면 건드리지 않는다', () => {
    expect(endFollowing({ previousStart: '2026-12-17T09:00', start: '', end: '2026-12-17T10:00' })).toBe('2026-12-17T10:00')
    expect(endFollowing({ previousStart: '', start: '2026-12-20T14:00', end: '' })).toBe('')
  })
})

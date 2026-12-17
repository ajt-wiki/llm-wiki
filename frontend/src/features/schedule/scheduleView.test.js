import { describe, expect, it } from 'vitest'
import { SCHEDULE_VISIBILITY } from '@/shared/constants/enums'
import { audienceLabel, occursOn, timeLabel } from './scheduleView'

const at = (text) => new Date(text)
const event = (start, end, changes) => ({ start: at(start), end: at(end), scopeKeys: [], ...changes })

describe('timeLabel', () => {
  it('하루 안에 끝나는 일정은 시각만 적는다', () => {
    expect(timeLabel(event('2026-12-17T16:00:00', '2026-12-17T17:30:00'))).toBe('16:00~17:30')
  })

  it('며칠 이어지는 일정은 날짜까지 적는다', () => {
    expect(timeLabel(event('2026-12-30T09:00:00', '2027-01-02T18:00:00'))).toBe('12월 30일 09:00 ~ 1월 2일 18:00')
  })

  it('시작과 끝이 같으면 시작만 적고, 그것이 자정이면 시각을 정하지 않은 일정이다', () => {
    expect(timeLabel(event('2026-12-17T16:00:00', '2026-12-17T16:00:00'))).toBe('16:00')
    expect(timeLabel(event('2026-12-17T00:00:00', '2026-12-17T00:00:00'))).toBe('시간 미정')
  })
})

describe('occursOn', () => {
  it('며칠 이어지는 일정은 사이에 낀 날에도 있다', () => {
    const trip = event('2026-12-16T09:00:00', '2026-12-18T10:00:00')
    expect(occursOn(trip, at('2026-12-17T00:00:00'))).toBe(true)
    expect(occursOn(trip, at('2026-12-18T23:00:00'))).toBe(true)
    expect(occursOn(trip, at('2026-12-19T00:00:00'))).toBe(false)
  })
})

describe('audienceLabel', () => {
  const spaces = [{ scopeKey: 'S-hr', name: '인사 규정' }, { scopeKey: 'S-dev', name: '개발팀' }]

  it('누구의 달력에 보이는지 이름으로 적는다', () => {
    expect(audienceLabel({ visibilityType: SCHEDULE_VISIBILITY.ALL, scopeKeys: [] }, spaces)).toBe('모든 직원')
    expect(audienceLabel({ visibilityType: SCHEDULE_VISIBILITY.PERSONAL, scopeKeys: [] }, spaces)).toBe('나만')
    expect(audienceLabel({ visibilityType: SCHEDULE_VISIBILITY.SPACE, scopeKeys: ['S-hr', 'S-dev'] }, spaces)).toBe('인사 규정, 개발팀')
  })

  it('내가 볼 수 없는 공간은 이름 대신 몇 곳인지만 적는다', () => {
    const shared = { visibilityType: SCHEDULE_VISIBILITY.SPACE, scopeKeys: ['S-hr', 'S-x', 'S-y'] }
    expect(audienceLabel(shared, spaces)).toBe('인사 규정 외 2곳')
    expect(audienceLabel({ ...shared, scopeKeys: ['S-x'] }, spaces)).toBe('공간 1곳')
  })
})

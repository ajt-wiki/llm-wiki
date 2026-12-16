import { describe, expect, it } from 'vitest'
import { restOfWeek, upcomingSchedules } from './thisWeek'

// 2026-12-17 은 목요일이다.
const now = new Date(2026, 11, 17, 14, 0)
const event = (title, start, end = start) => ({ id: title, title, start, end })

describe('restOfWeek', () => {
  it('오늘부터 이번 주 일요일까지를 준다', () => {
    expect(restOfWeek(now)).toEqual({ startDate: '2026-12-17', endDate: '2026-12-20' })
  })

  it('일요일에는 오늘 하루만 준다', () => {
    expect(restOfWeek(new Date(2026, 11, 20, 9))).toEqual({ startDate: '2026-12-20', endDate: '2026-12-20' })
  })
})

describe('upcomingSchedules', () => {
  it('가까운 일정부터 요일과 시각을 붙여 준다', () => {
    const rows = upcomingSchedules(
      [event('교육', new Date(2026, 11, 18, 10, 30)), event('전사 회의', new Date(2026, 11, 17, 15, 0))],
      now,
    )
    expect(rows.map((row) => [row.day, row.time, row.title])).toEqual([
      ['17일 목', '15:00', '전사 회의'],
      ['18일 금', '10:30', '교육'],
    ])
  })

  it('이미 끝난 일정은 뺀다', () => {
    expect(upcomingSchedules([event('아침 회의', new Date(2026, 11, 17, 9), new Date(2026, 11, 17, 10))], now)).toEqual([])
  })

  it('며칠째 이어지는 일정은 오늘 자리에 시각 없이 보여 준다', () => {
    const [row] = upcomingSchedules([event('점검 기간', new Date(2026, 11, 14, 9), new Date(2026, 11, 18, 18))], now)
    expect([row.day, row.time, row.date]).toEqual(['17일 목', '', '2026-12-17'])
  })

  it('자정에 시작하는 하루 일정에는 시각을 적지 않는다', () => {
    const [row] = upcomingSchedules([event('마감', new Date(2026, 11, 18), new Date(2026, 11, 18, 23, 59))], now)
    expect(row.time).toBe('')
  })
})

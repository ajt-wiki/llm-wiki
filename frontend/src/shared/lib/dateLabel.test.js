import { describe, expect, it } from 'vitest'
import { dayLabel, dayTimeLabel } from './dateLabel'

const now = new Date(2026, 11, 17)

describe('dayLabel', () => {
  it('올해 날짜는 월과 일만 적는다', () => {
    expect(dayLabel(new Date(2026, 11, 14).toISOString(), now)).toBe('12월 14일')
  })

  it('다른 해의 날짜에는 연도를 붙인다', () => {
    expect(dayLabel(new Date(2025, 2, 3).toISOString(), now)).toBe('2025년 3월 3일')
  })

  it('날짜가 없거나 읽을 수 없으면 빈 글자를 준다', () => {
    expect(dayLabel(null, now)).toBe('')
    expect(dayLabel('모름', now)).toBe('')
  })
})

describe('dayTimeLabel', () => {
  it('기록에는 몇 시 몇 분인지까지 적는다', () => {
    expect(dayTimeLabel('2026-12-14T15:05:00', now)).toBe('12월 14일 오후 3:05')
    expect(dayTimeLabel('2026-12-14T00:30:00', now)).toBe('12월 14일 오전 12:30')
    expect(dayTimeLabel('2025-12-14T12:00:00', now)).toBe('2025년 12월 14일 오후 12:00')
  })

  it('날짜가 없으면 비워 둔다', () => {
    expect(dayTimeLabel(null, now)).toBe('')
  })
})

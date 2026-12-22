import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it } from 'vitest'
import { SCHEDULE_VISIBILITY } from '@/shared/constants/enums'
import CalendarGrid from './CalendarGrid'

const event = (id, day, title) => ({
  id,
  title,
  start: new Date(2026, 11, day, 9, 0),
  end: new Date(2026, 11, day, 10, 0),
  visibilityType: SCHEDULE_VISIBILITY.ALL,
  scopeKeys: [],
})
const render = (events) =>
  renderToStaticMarkup(
    <CalendarGrid monthDate={new Date(2026, 11, 1)} events={events} selectedDate={new Date(2026, 11, 14)} />,
  )
// 휴대폰 폭에서만 보이는 표시(sm:hidden)
const phoneOnly = (html) => html.match(/<span class="[^"]*(?<![\w:-])sm:hidden[^"]*"[^>]*>.*?<\/span><\/span>/g) ?? []

describe('CalendarGrid 휴대폰 폭', () => {
  const html = render([
    event('1', 14, '주간 회의'),
    event('2', 14, '주간 보고'),
    event('3', 14, '팀 점심'),
    event('4', 14, '소방 점검'),
    event('5', 16, '월간 결산'),
  ])

  it('잘린 일정 이름 띠는 휴대폰에서 숨기고 넓은 화면에만 그린다', () => {
    expect(html).toMatch(/<div class="[^"]*max-sm:hidden[^"]*"[^>]*aria-hidden="true">.*주간 회의/)
  })

  it('휴대폰에서는 날마다 일정이 있다는 점만 작게 찍고, 많으면 수를 적는다', () => {
    const marks = phoneOnly(html)
    expect(marks).toHaveLength(2)
    // 14일: 점 세 개와 「+1」, 16일: 점 하나
    expect(marks[0].match(/rounded-full/g)).toHaveLength(3)
    expect(marks[0]).toContain('+1')
    expect(marks[1].match(/rounded-full/g)).toHaveLength(1)
    // 일정 이름은 적지 않는다. 이름은 달력 아래 고른 날 목록에서 읽는다.
    for (const mark of marks) expect(mark).not.toContain('주간')
  })

  it('휴대폰에서는 주마다 높이를 줄이고 넓은 화면은 지금 높이를 지킨다', () => {
    const weeks = html.match(/<div class="relative [^"]*"[^>]*>/g)
    expect(weeks.length).toBeGreaterThan(3)
    for (const week of weeks) {
      expect(week).toMatch(/(?<![\w:-])min-h-1[0-9]\b|(?<![\w:-])min-h-\[3/)
      expect(week).toContain('sm:min-h-(--week-min-h)')
      expect(week).toContain('--week-min-h:127px')
    }
  })
})

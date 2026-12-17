import { endOfDay, format, isSameDay, isWithinInterval, startOfDay } from 'date-fns'
import { SCHEDULE_VISIBILITY } from '@/shared/constants/enums'
import { dayLabel } from '@/shared/lib/dateLabel'
import { spaceColor } from '@/shared/lib/spaceColor'

/** 그날에 있는 일정인지. 며칠 이어지는 일정은 사이에 낀 날에도 있다. */
export function occursOn(event, date) {
  return isWithinInterval(date, { start: startOfDay(event.start), end: endOfDay(event.end) })
}

/** 하루 안의 일정은 시각만, 며칠 이어지면 날짜까지. 시작과 끝이 모두 자정이면 시각을 정하지 않은 일정이다. */
export function timeLabel({ start, end }) {
  const from = format(start, 'HH:mm')
  if (!isSameDay(start, end)) return `${format(start, 'M월 d일')} ${from} ~ ${format(end, 'M월 d일 HH:mm')}`
  if (end > start) return `${from}~${format(end, 'HH:mm')}`
  return from === '00:00' ? '시간 미정' : from
}

export function whenLabel(event) {
  return isSameDay(event.start, event.end) ? `${dayLabel(event.start)} ${timeLabel(event)}` : timeLabel(event)
}

/** 누구의 달력에 보이는 일정인지. 이름을 알 수 없는 공간(내가 못 보는 공간)은 몇 곳인지만 적는다. */
export function audienceLabel(event, spaces = []) {
  if (event.visibilityType === SCHEDULE_VISIBILITY.ALL) return '모든 직원'
  if (event.visibilityType === SCHEDULE_VISIBILITY.PERSONAL) return '나만'
  const names = event.scopeKeys
    .map((key) => spaces.find((space) => space.scopeKey === key)?.name)
    .filter(Boolean)
  const unknown = event.scopeKeys.length - names.length
  if (!names.length) return `공간 ${unknown}곳`
  return names.join(', ') + (unknown ? ` 외 ${unknown}곳` : '')
}

/** 달력에서 일정 앞에 붙는 색. 공간 일정은 다른 화면의 색인 탭과 같은 색을 쓴다. */
export function scheduleColor(event) {
  if (event.visibilityType === SCHEDULE_VISIBILITY.ALL) return 'var(--color-primary-600)'
  if (event.visibilityType === SCHEDULE_VISIBILITY.PERSONAL) return 'var(--color-slate-500)'
  return spaceColor(event.scopeKeys[0])
}

export const scheduleTint = (event) => `color-mix(in srgb, ${scheduleColor(event)} 14%, white)`

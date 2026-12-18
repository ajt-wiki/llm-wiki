import { endOfDay, endOfWeek, format, isBefore, isSameDay, startOfDay } from 'date-fns'
import { ko } from 'date-fns/locale'

/** 오늘부터 이번 주 일요일까지. 지난 요일은 홈에서 다시 볼 일이 없다. */
export function restOfWeek(now = new Date()) {
  return {
    startDate: format(now, 'yyyy-MM-dd'),
    endDate: format(endOfWeek(now, { weekStartsOn: 1 }), 'yyyy-MM-dd'),
  }
}

/**
 * 아직 끝나지 않은 일정을 가까운 순서로 돌려준다. 며칠째 이어지는 일정은 오늘 자리에 놓는다.
 * @returns {Array<{id: string, title: string, day: string, time: string, date: string}>}
 */
export function upcomingSchedules(events, now = new Date(), limit = 5) {
  const today = startOfDay(now)
  return events
    .filter((event) => !isBefore(lastMomentOf(event), now))
    .map((event) => {
      const started = isBefore(event.start, today)
      return { event, at: started ? today : event.start, started }
    })
    .sort((left, right) => left.at - right.at)
    .slice(0, limit)
    .map(({ event, at, started }) => ({
      id: event.id,
      title: event.title,
      date: format(at, 'yyyy-MM-dd'),
      day: format(at, 'd일 EEE', { locale: ko }),
      time: started || isMidnight(event.start) ? '' : format(event.start, 'HH:mm'),
    }))
}

// 끝 시각이 시작과 같으면(시각을 정하지 않은 일정) 그날이 끝날 때까지 남아 있는 것으로 본다.
function lastMomentOf(event) {
  if (event.end > event.start) return event.end
  return isSameDay(event.start, event.end) ? endOfDay(event.start) : event.end
}

const isMidnight = (date) => date.getHours() === 0 && date.getMinutes() === 0

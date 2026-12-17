import { addMilliseconds, differenceInMilliseconds, format } from 'date-fns'

const HOUR = 60 * 60 * 1000

/** 날짜와 시각을 적는 칸(datetime-local)의 글자. */
export const toLocalInput = (date) => format(new Date(date), "yyyy-MM-dd'T'HH:mm")

/** 시작을 옮기면 종료도 걸리는 시간만큼 뒤에 둔다. 안 그러면 종료가 시작보다 앞서 저장이 막힌다. */
export function endFollowing({ previousStart, start, end }) {
  if (!previousStart || !start || !end) return end
  const length = differenceInMilliseconds(new Date(end), new Date(previousStart))
  return toLocalInput(addMilliseconds(new Date(start), length > 0 ? length : HOUR))
}

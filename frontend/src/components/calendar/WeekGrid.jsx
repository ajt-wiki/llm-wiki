import { endOfDay, format, startOfDay } from 'date-fns'
import { ko } from 'date-fns/locale'
import { occursOn, scheduleColor, scheduleTint, timeLabel } from '@/features/schedule/scheduleView'
import { cn } from '@/shared/lib/cn'

// 주 뷰 시간 그리드 표시 범위(09:00~18:00)와 1시간당 높이(px).
const WEEK_START_HOUR = 9
const WEEK_END_HOUR = 18
const HOUR_PX = 56

// 이벤트가 해당 날짜 열에서 차지하는 상단 위치(px)와 높이(px). 표시 범위 밖이면 null.
function blockGeometry(event, date) {
  const dayStart = startOfDay(date).getTime()
  const dayEnd = endOfDay(date).getTime()
  const from = Math.max(event.start.getTime(), dayStart)
  const to = Math.min(event.end.getTime(), dayEnd)
  const gridTop = WEEK_START_HOUR * 60
  const gridBottom = WEEK_END_HOUR * 60
  const startMin = Math.max((from - dayStart) / 60000, gridTop)
  const endMin = Math.min((to - dayStart) / 60000, gridBottom)
  if (endMin <= gridTop || startMin >= gridBottom) return null
  return {
    top: ((startMin - gridTop) / 60) * HOUR_PX,
    height: Math.max(((endMin - startMin) / 60) * HOUR_PX, 22),
  }
}

// 하루치 일정을 시간 겹침에 따라 열로 나눈다.
// 서로(간접적으로) 겹치는 일정들을 한 묶음으로 보고, 묶음 안에서 열을 최소 개수로 배정해
// 각 블록에 열 인덱스(col)와 묶음의 총 열 수(colCount)를 매긴다. 겹치면 좌우로 나란히 표시된다.
function layoutDayEvents(events, date) {
  const items = events
    .map((event) => {
      const geo = blockGeometry(event, date)
      return geo ? { event, top: geo.top, height: geo.height, bottom: geo.top + geo.height } : null
    })
    .filter(Boolean)
    .sort((a, b) => a.top - b.top || a.bottom - b.bottom)

  const positioned = []
  let cluster = []
  let clusterEnd = -Infinity

  const flush = () => {
    if (cluster.length === 0) return
    // 각 열이 마지막으로 채운 bottom을 들고, 겹치지 않는 첫 열에 배정한다.
    const columnEnds = []
    cluster.forEach((item) => {
      let col = columnEnds.findIndex((end) => item.top >= end)
      if (col === -1) {
        col = columnEnds.length
        columnEnds.push(item.bottom)
      } else {
        columnEnds[col] = item.bottom
      }
      item.col = col
    })
    cluster.forEach((item) => {
      item.colCount = columnEnds.length
      positioned.push(item)
    })
    cluster = []
    clusterEnd = -Infinity
  }

  items.forEach((item) => {
    // 현재 묶음의 어떤 일정과도 겹치지 않으면(시작이 묶음의 끝 이상) 묶음을 마감한다.
    if (item.top >= clusterEnd) flush()
    cluster.push(item)
    clusterEnd = Math.max(clusterEnd, item.bottom)
  })
  flush()

  return positioned
}

// 한 주 달력. 요일마다 시간 자리에 일정을 놓는다.
export default function WeekGrid({ weekDays, events, selectedDate, onSelectDate }) {
  const now = new Date()
  const nowKey = format(now, 'yyyy-MM-dd')
  const gridHeight = (WEEK_END_HOUR - WEEK_START_HOUR) * HOUR_PX
  const hourLines = Array.from({ length: WEEK_END_HOUR - WEEK_START_HOUR + 1 }, (_, i) => i)
  const nowMin = now.getHours() * 60 + now.getMinutes()
  const nowTop = ((nowMin - WEEK_START_HOUR * 60) / 60) * HOUR_PX
  const nowVisible = nowMin >= WEEK_START_HOUR * 60 && nowMin <= WEEK_END_HOUR * 60

  return (
    <div className="overflow-hidden rounded-lg border border-slate-200 bg-white">
      {/* 요일 헤더 */}
      <div className="flex border-b border-slate-200 px-3 py-1.5">
        <div className="w-14 shrink-0" />
        {weekDays.map((date) => {
          const selected = format(date, 'yyyy-MM-dd') === format(selectedDate, 'yyyy-MM-dd')
          const sunday = date.getDay() === 0
          return (
            <button
              key={date.toISOString()}
              type="button"
              onClick={() => onSelectDate(date)}
              className="focus-ring flex flex-1 flex-col items-center gap-1 rounded-lg py-1"
            >
              <span className={cn('text-xs', sunday ? 'text-rose-600' : 'text-slate-600')}>
                {format(date, 'EEE', { locale: ko })}
              </span>
              <span
                className={cn(
                  'flex size-7 items-center justify-center rounded-full text-sm font-semibold',
                  selected
                    ? 'bg-primary-600 text-white'
                    : sunday
                      ? 'text-rose-600'
                      : 'text-slate-900',
                )}
              >
                {format(date, 'd')}
              </span>
            </button>
          )
        })}
      </div>

      {/* 시간 그리드 */}
      <div className="flex px-3 py-3">
        {/* 시간 눈금 */}
        <div className="relative w-14 shrink-0" style={{ height: gridHeight }}>
          {hourLines.map((i) => (
            <span
              key={i}
              className="absolute right-2 -translate-y-1/2 text-xs text-slate-600 tabular-nums"
              style={{ top: i * HOUR_PX }}
            >
              {String(WEEK_START_HOUR + i).padStart(2, '0')}:00
            </span>
          ))}
        </div>

        {/* 날짜별 열 */}
        {weekDays.map((date) => {
          const selected = format(date, 'yyyy-MM-dd') === format(selectedDate, 'yyyy-MM-dd')
          const isNowColumn = format(date, 'yyyy-MM-dd') === nowKey
          const dayEvents = events.filter((e) => occursOn(e, date))
          return (
            <div
              key={date.toISOString()}
              role="button"
              tabIndex={0}
              onClick={() => onSelectDate(date)}
              onKeyDown={(event) => {
                if (event.key === 'Enter' || event.key === ' ') {
                  event.preventDefault()
                  onSelectDate(date)
                }
              }}
              className={cn(
                'focus-ring relative flex-1 cursor-pointer border-l border-slate-200',
                selected && 'bg-primary-50',
              )}
              style={{ height: gridHeight }}
            >
              {/* 시간별 가로줄 */}
              {hourLines.map((i) => (
                <div
                  key={i}
                  className="pointer-events-none absolute inset-x-0 border-t border-slate-200"
                  style={{ top: i * HOUR_PX }}
                />
              ))}

              {/* 현재 시각 표시 */}
              {nowVisible && isNowColumn && (
                <div className="pointer-events-none absolute inset-x-0" style={{ top: nowTop }}>
                  <div className="absolute inset-x-0 z-20 border-t-2 border-rose-500" />
                  <span className="absolute -left-1 z-20 size-2 -translate-y-[3px] rounded-full bg-rose-500" />
                </div>
              )}

              {/* 일정 블록. 겹치는 일정은 좌우 열로 나눠 나란히 표시한다. */}
              {layoutDayEvents(dayEvents, date).map(({ event, top, height, col, colCount }) => {
                return (
                  <div
                    key={event.id}
                    style={{
                      top,
                      height,
                      left: `calc(${(col / colCount) * 100}% + 2px)`,
                      width: `calc(${100 / colCount}% - 4px)`,
                      backgroundColor: scheduleTint(event),
                      boxShadow: `inset 3px 0 0 ${scheduleColor(event)}`,
                    }}
                    className="pointer-events-none absolute z-10 overflow-hidden rounded-[3px] px-2 py-1 text-xs leading-tight text-slate-900"
                  >
                    <p className="truncate font-semibold">{event.title}</p>
                    <p className="truncate text-slate-600 tabular-nums">{timeLabel(event)}</p>
                  </div>
                )
              })}
            </div>
          )
        })}
      </div>
    </div>
  )
}

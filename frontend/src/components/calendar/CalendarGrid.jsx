import { useMemo } from 'react'
import { format } from 'date-fns'
import { cn } from '@/shared/lib/cn'
import { layoutMonth, WEEKDAY_LABELS } from '@/features/schedule/calendarMatrix'
import { occursOn, scheduleColor, scheduleTint } from '@/features/schedule/scheduleView'

// 밴드 레이아웃 상수(px).
// 날짜 줄. 오늘 동그라미(위 4px + 24px)와 첫 일정 띠 사이를 6px 띄운다.
const DAY_NUM_H = 34
const LANE_H = 22
const LANE_GAP = 3
const MAX_LANES = 3
// 휴대폰 폭에서 하루에 찍는 점 수. 넘으면 「+n」으로 적는다.
const PHONE_DOTS = 3

function pct(n) {
  return `${(n / 7) * 100}%`
}

// 한 달 달력. 달력 화면과 일정 관리가 함께 쓴다. 날을 누르면 옆 목록이 그날 일정으로 바뀐다.
// 휴대폰 폭에서는 잘린 일정 이름 대신 날마다 작은 점(많으면 수)만 찍고 주 높이를 줄인다.
// 일정 이름은 달력 아래 고른 날 목록에서 읽는다.
// fillHeight=true면 남는 높이를 주마다 똑같이 나눈다. 높이가 모자라면 줄이지 않고 화면이 굴러간다 —
// 달력 안에 스크롤을 또 두면 마지막 주가 잘린 것처럼 보인다.
export default function CalendarGrid({ monthDate, events = [], selectedDate, onSelectDate, fillHeight = false }) {
  const { weeks } = useMemo(
    () => layoutMonth(monthDate, events, { maxLanes: MAX_LANES }),
    [monthDate, events],
  )

  const weekMinHeight = DAY_NUM_H + MAX_LANES * (LANE_H + LANE_GAP) + 18

  return (
    <div className={cn(
      // clip 은 hidden 과 달리 안쪽 요일 줄이 화면 위에 붙어 있게 둔다.
      'overflow-clip rounded-lg border border-slate-200 bg-white',
      fillHeight && 'flex flex-col',
    )}>
      <div className="sticky top-0 z-30 grid shrink-0 grid-cols-7 border-b border-slate-200 bg-white">
        {WEEKDAY_LABELS.map((label, i) => (
          <div
            key={label}
            className={cn(
              'px-2.5 py-2 text-xs font-semibold',
              i === 0 ? 'text-rose-600' : i === 6 ? 'text-sky-700' : 'text-slate-600',
            )}
          >
            {label}
          </div>
        ))}
      </div>

      {weeks.map((week, wi) => (
        <div
          key={wi}
          className={cn(
            'relative min-h-13 border-b border-slate-200 last:border-b-0 sm:min-h-(--week-min-h)',
            fillHeight && 'flex-1',
          )}
          style={{ '--week-min-h': `${weekMinHeight}px` }}
        >
          {/* 배경: 날짜 셀 7칸 */}
          <div className="absolute inset-0 grid grid-cols-7">
            {week.days.map(({ date, isCurrentMonth, isToday }) => {
              const selected = selectedDate && format(selectedDate, 'yyyy-MM-dd') === format(date, 'yyyy-MM-dd')
              const dow = date.getDay()
              const dayEvents = events.filter((event) => occursOn(event, date))
              return (
                <button
                  key={date.toISOString()}
                  type="button"
                  onClick={() => onSelectDate?.(date)}
                  aria-pressed={Boolean(selected)}
                  aria-label={`${format(date, 'M월 d일')}, 일정 ${dayEvents.length}개`}
                  className={cn(
                    'focus-ring relative cursor-pointer border-r border-slate-200 text-left last:border-r-0',
                    !selected && 'hover:bg-slate-50',
                    !isCurrentMonth && 'bg-slate-50',
                    selected && 'z-10 bg-primary-50 ring-2 ring-inset ring-primary-600',
                  )}
                  style={{ height: '100%' }}
                >
                  <span
                    className={cn(
                      'absolute left-1.5 top-1 inline-flex size-6 items-center justify-center rounded-full text-xs',
                      isToday && 'bg-primary-600 font-semibold text-white',
                      !isToday && !isCurrentMonth && 'text-slate-500',
                      !isToday && isCurrentMonth && dow === 0 && 'text-rose-600',
                      !isToday && isCurrentMonth && dow === 6 && 'text-sky-700',
                      !isToday && isCurrentMonth && dow !== 0 && dow !== 6 && 'text-slate-900',
                    )}
                  >
                    {format(date, 'd')}
                  </span>
                  {dayEvents.length > 0 && (
                    <span className="absolute bottom-1.5 left-2 flex items-center gap-0.5 sm:hidden" aria-hidden="true">
                      {dayEvents.slice(0, PHONE_DOTS).map((event) => (
                        <span
                          key={event.id}
                          className="size-1.5 rounded-full"
                          style={{ backgroundColor: scheduleColor(event) }}
                        />
                      ))}
                      {dayEvents.length > PHONE_DOTS && (
                        <span className="text-[0.625rem] leading-none text-slate-600">{`+${dayEvents.length - PHONE_DOTS}`}</span>
                      )}
                    </span>
                  )}
                </button>
              )
            })}
          </div>

          {/* 오버레이: 일정 띠. 누르는 것은 아래의 날짜 칸이 받는다. */}
          <div className="pointer-events-none absolute inset-x-0 z-20 max-sm:hidden" style={{ top: DAY_NUM_H }} aria-hidden="true">
            {week.segments.map((seg) => (
              <div
                key={`${seg.event.id}-${seg.colStart}`}
                className={cn(
                  'absolute flex h-5 items-center overflow-hidden pr-1 pl-2 text-xs font-medium text-slate-900',
                  seg.isStart && 'rounded-l-[3px]',
                  seg.isEnd && 'rounded-r-[3px]',
                )}
                style={{
                  left: `calc(${pct(seg.colStart)} + 5px)`,
                  width: `calc(${pct(seg.colSpan)} - 10px)`,
                  top: seg.lane * (LANE_H + LANE_GAP),
                  backgroundColor: scheduleTint(seg.event),
                  boxShadow: seg.isStart ? `inset 3px 0 0 ${scheduleColor(seg.event)}` : undefined,
                }}
              >
                {(seg.isStart || seg.colStart === 0) && <span className="truncate">{seg.event.title}</span>}
              </div>
            ))}

            {week.overflowByCol.map((count, ci) =>
              count > 0 ? (
                <span
                  key={ci}
                  className="absolute text-xs font-medium text-slate-600"
                  style={{ left: `calc(${pct(ci)} + 11px)`, top: MAX_LANES * (LANE_H + LANE_GAP) }}
                >
                  {count}개 더
                </span>
              ) : null,
            )}
          </div>
        </div>
      ))}
    </div>
  )
}

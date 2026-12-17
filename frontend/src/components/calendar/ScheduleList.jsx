import { format } from 'date-fns'
import { ko } from 'date-fns/locale'
import { audienceLabel, scheduleColor, timeLabel } from '@/features/schedule/scheduleView'

/** 일정 목록. 한 줄을 누르면 연다. 여러 날의 일정을 모아 보일 때는 withDay 로 날짜를 함께 적는다. */
export default function ScheduleList({ title, schedules, spaces, loading = false, withDay = false, emptyText, onOpen }) {
  return (
    <section>
      <h2 className="mb-2 text-sm font-bold text-slate-900">{title}</h2>
      {loading ? (
        <p className="text-sm text-slate-600">불러오는 중</p>
      ) : schedules.length === 0 ? (
        <p className="text-sm text-slate-600">{emptyText}</p>
      ) : (
        <ul className="divide-y divide-slate-200 border-y border-slate-200">
          {schedules.map((event) => (
            <li key={event.id}>
              <button
                type="button"
                onClick={() => onOpen(event)}
                className="focus-ring group flex w-full gap-2.5 rounded-sm py-2.5 text-left"
              >
                <span
                  aria-hidden="true"
                  className="mt-1 h-3.5 w-[9px] shrink-0 rounded-l-[2px]"
                  style={{ backgroundColor: scheduleColor(event) }}
                />
                <span className="min-w-0 flex-1">
                  <span className="block text-sm font-semibold break-words text-slate-900 group-hover:text-primary-700 group-hover:underline">
                    {event.title}
                  </span>
                  <span className="block text-[0.8125rem] text-slate-600 tabular-nums">
                    {withDay && `${format(event.start, 'd일 EEE', { locale: ko })} `}
                    {timeLabel(event)}
                    {event.location && `, ${event.location}`}
                  </span>
                  <span className="block text-[0.8125rem] text-slate-600">{audienceLabel(event, spaces)}</span>
                </span>
              </button>
            </li>
          ))}
        </ul>
      )}
    </section>
  )
}

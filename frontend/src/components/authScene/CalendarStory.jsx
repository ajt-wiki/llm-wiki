import { FileText } from 'lucide-react'
import { cn } from '@/shared/lib/cn'
import { WEEKDAY_LABELS } from '@/features/schedule/calendarMatrix'
import ScenePaper from './ScenePaper'

// 일정이 적힌 파일들. x, y, tilt 는 첫 일정이 놓일 날짜 칸에서 얼마나 떨어져 흩어져 있는지다.
const FILES = [
  { name: '워크숍 안내(수정).pdf', x: '-39cqw', y: '-112px', tilt: '-5deg' },
  { name: '교육일정_최종.docx', x: '35cqw', y: '-136px', tilt: '4deg' },
  { name: '건강검진 공지.pdf', x: '-9cqw', y: '-112px', tilt: '3deg' },
  { name: '예산 마감일 정리.txt', x: '22cqw', y: '-104px', tilt: '-4deg' },
]

// 11월 1일이 일요일인 달이라 첫 줄이 1일부터 시작한다. week 와 day 는 0부터 세고, day 0 이 일요일이다.
// source 는 그 일정을 찾은 파일의 번호(위 목록 순서)다. 파일 하나에서 일정이 여럿 나오기도 한다.
const EVENTS = [
  { title: '전사 워크숍', week: 0, day: 3, days: 2, source: 1, color: 'var(--color-primary-600)' },
  { title: '신규 입사자 교육', week: 1, day: 1, days: 2, source: 2, color: '#2b8a94' },
  { title: '정보보안 교육', week: 1, day: 4, days: 2, source: 2, color: '#2b8a94', later: true },
  { title: '직원 건강검진', week: 2, day: 1, days: 5, source: 3, color: 'var(--color-primary-600)' },
  { title: '예산안 제출', week: 3, day: 2, days: 2, source: 4, color: '#9a5b34' },
]

const DAYS_IN_MONTH = 30
const CELLS = Array.from({ length: 35 }, (_, index) => ({
  day: index < DAYS_IN_MONTH ? index + 1 : index + 1 - DAYS_IN_MONTH,
  inMonth: index < DAYS_IN_MONTH,
  weekday: index % 7,
}))

const placeOf = ({ week, day }) => ({ left: `${(day / 7) * 100}%`, top: `calc(var(--week) * ${week} + 30px)` })
const weekdayColor = (weekday) => (weekday === 0 ? 'text-rose-600' : weekday === 6 ? 'text-sky-700' : undefined)

// 공지 파일이 날짜 칸으로 날아가 달력의 일정이 된다. 일정 관리에서 AI가 파일의 일정을 찾아 주는 일이다.
export default function CalendarStory() {
  return (
    <>
      <ScenePaper tab="일정" tabClassName="left-28" />

      <div className="relative [--week:4.25rem] short:[--week:3.75rem] tall:[--week:6.25rem]">
        <div className="scene-paper">
          <p className="flex h-[4.5rem] items-center px-6 text-2xl font-extrabold tracking-tight text-slate-900 short:h-16 xl:px-8">
            11월
          </p>
          <div className="grid h-8 grid-cols-7 items-center border-b border-slate-200 text-xs font-semibold text-slate-600">
            {WEEKDAY_LABELS.map((label, weekday) => (
              <span key={label} className={cn('px-2.5', weekdayColor(weekday))}>
                {label}
              </span>
            ))}
          </div>
          <div className="relative grid auto-rows-(--week) grid-cols-7">
            {CELLS.map(({ day, inMonth, weekday }, index) => (
              <span
                key={index}
                className={cn(
                  'border-b border-slate-200 px-2.5 pt-1.5 text-xs text-slate-900 not-nth-[7n]:border-r',
                  weekdayColor(weekday),
                  !inMonth && 'bg-slate-50 text-slate-500',
                )}
              >
                {day}
              </span>
            ))}
            {EVENTS.map(({ title, week, day, days, source, color, later }) => (
              <span
                key={title}
                data-cites={source}
                data-columns={`${day}-${day + days - 1}`}
                className="scene-write absolute flex h-5 items-center overflow-hidden rounded-[3px] pr-1 pl-2 text-xs font-medium text-slate-900"
                style={{
                  '--i': source - 1,
                  '--later': later ? '450ms' : undefined,
                  ...placeOf({ week, day }),
                  marginLeft: 5,
                  width: `calc(${(days / 7) * 100}% - 10px)`,
                  backgroundColor: `color-mix(in srgb, ${color} 14%, white)`,
                  boxShadow: `inset 3px 0 0 ${color}`,
                }}
              >
                <span className="truncate">{title}</span>
              </span>
            ))}
          </div>
        </div>

        {/* 파일은 일정이 되면서 사라진다. 움직임이 없을 때는 다 된 달력만 보인다. */}
        <ul className="absolute inset-x-0 top-[6.5rem] short:top-24">
          {FILES.map(({ name, x, y, tilt }, index) => (
            <li
              key={name}
              data-source={index + 1}
              className="scene-file scene-melt absolute flex h-10 w-max origin-left items-center gap-2 rounded-lg border border-slate-300 bg-white px-3 text-sm font-semibold text-slate-900 opacity-0"
              style={{
                '--i': index,
                '--x': x,
                '--y': y,
                '--tilt': tilt,
                ...placeOf(EVENTS.find((event) => event.source === index + 1)),
                marginTop: -10,
              }}
            >
              <FileText className="size-[18px] shrink-0 text-slate-500" />
              {name}
            </li>
          ))}
        </ul>
      </div>
    </>
  )
}

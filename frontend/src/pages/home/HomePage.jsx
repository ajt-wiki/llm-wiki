import { useMemo } from 'react'
import { Link } from 'react-router-dom'
import { ChevronRight } from 'lucide-react'
import { useWaitingWork } from '@/components/layout/useWaitingCounts'
import LoadError from '@/components/ui/LoadError'
import { cn } from '@/shared/lib/cn'
import BigSearch from '@/features/search/components/BigSearch'
import { useSchedules } from '@/features/schedule/useSchedules'
import { useWikiSpaces, useWikis } from '@/features/wiki/queries'
import { dayLabel } from '@/shared/lib/dateLabel'
import { loadErrorOf } from '@/shared/lib/loadError'
import { restOfWeek, upcomingSchedules } from './thisWeek'

const ROW = 'focus-ring flex items-baseline gap-3 border-b border-slate-200 py-2.5 text-sm'

// 홈. 이 제품에 들어오는 이유는 대부분 찾기라서 찾기 칸을 화면 가운데 조금 위에 둔다(위 여백이
// 화면 높이를 따라간다). 제목·찾기 칸·목록은 왼쪽 끝을 맞춘다.
// 달력은 따로 화면이 있고(/calendar) 여기에는 이번 주에 남은 일정만 보여 준다.
// 관리자에게 처리할 일이 있으면 찾기 칸 바로 아래에 종류마다 한 줄로 알린다.
export default function HomePage() {
  return (
    <div className="mx-auto w-full max-w-[720px] pt-[6vh] lg:pt-[15vh]">
      <h1 className="mb-5 text-[1.75rem] leading-tight font-bold tracking-tight text-slate-900 sm:text-[2rem]">
        무엇이 궁금하세요?
      </h1>
      <BigSearch />
      <WaitingWork />
      <div className="mt-14 grid gap-x-11 gap-y-10 md:grid-cols-[1.25fr_1fr]">
        <RecentWikis />
        <ThisWeek />
      </div>
    </div>
  )
}

function Section({ title, to, linkLabel, children }) {
  return (
    <section className="min-w-0">
      <div className="mb-1.5 flex items-baseline justify-between">
        <h2 className="text-[0.9375rem] font-bold text-slate-900">{title}</h2>
        <Link to={to} className="focus-ring rounded-sm text-xs text-slate-500 hover:text-primary-700 hover:underline">
          {linkLabel}
        </Link>
      </div>
      {children}
    </section>
  )
}

// 메뉴 숫자와 같은 조회다. 0건은 적지 않고, 개수를 받지 못한 일은 0건 대신 받지 못했다고 알린다.
function WaitingWork() {
  const work = useWaitingWork()
  const waiting = work.filter((item) => !item.error && item.count > 0)
  const failed = work.filter((item) => item.error)
  if (waiting.length === 0 && failed.length === 0) return null

  return (
    <section className="mt-10">
      <h2 className="mb-1.5 text-[0.9375rem] font-bold text-slate-900">처리할 일</h2>
      {waiting.map((item) => (
        <Link key={item.key} to={item.to} className={cn(ROW, 'group items-center')}>
          <span className="min-w-0 truncate font-semibold text-slate-900 group-hover:text-primary-700 group-hover:underline">
            {item.label} <span className="tabular-nums">{item.count}건{item.more && ' 이상'}</span>
          </span>
          <ChevronRight className="ml-auto size-4 shrink-0 text-slate-400 group-hover:text-primary-700" />
        </Link>
      ))}
      {failed.map((item) => (
        <LoadError
          key={item.key}
          compact
          error={item.error}
          onRetry={item.refetch}
          title={`${item.label} 개수를 불러오지 못했습니다.`}
          className="border-b border-slate-200 py-2.5"
        />
      ))}
    </section>
  )
}

function RecentWikis() {
  const query = useWikis({ size: 5, sort: 'updatedAt,desc' })
  const { data, isLoading } = query
  const error = loadErrorOf(query)
  const { data: spaces = [] } = useWikiSpaces()
  const wikis = data?.items ?? []
  const nameOf = (scopeKey) => spaces.find((space) => space.scopeKey === scopeKey)?.name

  return (
    <Section title="최근에 바뀐 위키" to="/wiki" linkLabel="모두 보기">
      {isLoading ? (
        <Loading />
      ) : error ? (
        <LoadError compact error={error} onRetry={query.refetch} title="위키를 불러오지 못했습니다." className="py-2.5" />
      ) : wikis.length === 0 ? (
        <p className="py-2.5 text-sm leading-6 text-slate-500">
          아직 위키가 없습니다.{' '}
          <Link to="/my-documents" className="font-semibold text-primary-700 hover:underline">
            자료를 올리면
          </Link>{' '}
          AI가 읽고 위키로 정리합니다.
        </p>
      ) : (
        wikis.map((wiki) => (
          <Link key={wiki.wikiId} to={`/wiki/${wiki.wikiId}`} className={`${ROW} group`}>
            <span className="min-w-0 truncate font-semibold text-slate-900 group-hover:text-primary-700 group-hover:underline">
              {wiki.title}
            </span>
            {/* 공간 이름이 길면 위키 제목이 아니라 공간 이름을 줄인다. */}
            <span className="ml-auto flex max-w-[45%] shrink-0 text-xs text-slate-500">
              {nameOf(wiki.scopeKey) && (
                <>
                  <span className="truncate" title={nameOf(wiki.scopeKey)}>
                    {nameOf(wiki.scopeKey)}
                  </span>
                  <span className="shrink-0 whitespace-pre">, </span>
                </>
              )}
              <span className="shrink-0">{dayLabel(wiki.updatedAt)}</span>
            </span>
          </Link>
        ))
      )}
    </Section>
  )
}

function ThisWeek() {
  const range = useMemo(() => restOfWeek(), [])
  const query = useSchedules(range)
  const { data = [], isLoading } = query
  const error = loadErrorOf(query)
  const schedules = upcomingSchedules(data)

  return (
    <Section title="이번 주 일정" to="/calendar" linkLabel="달력 보기">
      {isLoading ? (
        <Loading />
      ) : error ? (
        <LoadError compact error={error} onRetry={query.refetch} title="일정을 불러오지 못했습니다." className="py-2.5" />
      ) : schedules.length === 0 ? (
        <p className="py-2.5 text-sm text-slate-500">이번 주에 남은 일정이 없습니다.</p>
      ) : (
        schedules.map((schedule) => (
          <Link key={schedule.id} to={`/calendar?date=${schedule.date}`} className={`${ROW} group`}>
            <span className="w-16 shrink-0 text-slate-500 tabular-nums">{schedule.day}</span>
            <span className="min-w-0 truncate font-semibold text-slate-900 group-hover:text-primary-700 group-hover:underline">
              {schedule.title}
            </span>
            {schedule.time && (
              <span className="ml-auto shrink-0 text-xs text-slate-500 tabular-nums">{schedule.time}</span>
            )}
          </Link>
        ))
      )}
    </Section>
  )
}

function Loading() {
  return (
    <div className="animate-pulse" aria-label="불러오는 중">
      {[70, 55, 62].map((width) => (
        <div key={width} className="border-b border-slate-200 py-3">
          <div className="h-4 rounded bg-slate-100" style={{ width: `${width}%` }} />
        </div>
      ))}
    </div>
  )
}

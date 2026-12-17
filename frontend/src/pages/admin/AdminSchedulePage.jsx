import { useMemo, useState } from 'react'
import { useSearchParams } from 'react-router-dom'
import {
  startOfMonth,
  endOfMonth,
  startOfWeek,
  endOfWeek,
  eachDayOfInterval,
  addMonths,
  addDays,
  format,
  getDate,
  getDaysInMonth,
  setDate,
} from 'date-fns'
import { ko } from 'date-fns/locale'
import { Plus } from 'lucide-react'
import AdminScheduleFormModal from '@/components/calendar/AdminScheduleFormModal'
import CalendarGrid from '@/components/calendar/CalendarGrid'
import PeriodNav from '@/components/calendar/PeriodNav'
import ScheduleDetailModal from '@/components/calendar/ScheduleDetailModal'
import ScheduleDraftDetailModal from '@/components/calendar/ScheduleDraftDetailModal'
import ScheduleDraftTable from '@/components/calendar/ScheduleDraftTable'
import ScheduleList from '@/components/calendar/ScheduleList'
import ScheduleLoadError from '@/components/calendar/ScheduleLoadError'
import WeekGrid from '@/components/calendar/WeekGrid'
import { SectionTabs } from '@/components/layout/SectionBar'
import { Button, EmptyState, Select, Spinner } from '@/components/ui'
import { cn } from '@/shared/lib/cn'
import { useSchedules } from '@/features/schedule/useSchedules'
import { occursOn } from '@/features/schedule/scheduleView'
import { useAiJobQueue } from '@/features/document/useAiJobQueue'
import { useReadableSpaces } from '@/features/space/queries'
import { canManageSchedule, filterBySpaceTab } from '@/features/schedule/scheduleSpaces'
import { useAuth } from '@/hooks/useAuth'
import { ALL_SCOPE_KEY } from '@/shared/constants/enums'

const ALL_TAB = 'all'
const VIEW_MODES = [
  { value: 'month', label: '월' },
  { value: 'week', label: '주' },
]

// 일정 관리. 달력에는 승인된 일정을, 「승인 대기」에는 AI가 파일에서 찾은 일정을 보여 준다.
// 주소의 ?tab=drafts 로 승인 대기를 바로 연다(일정 파일을 올린 뒤 이 주소로 온다).
export default function AdminSchedulePage() {
  const [params, setParams] = useSearchParams()
  const tab = params.get('tab') === 'drafts' ? 'drafts' : 'calendar'
  const [month, setMonth] = useState(() => startOfMonth(new Date()))
  const [selectedDate, setSelectedDate] = useState(() => new Date())
  const [viewMode, setViewMode] = useState('month')
  const access = useAuth()
  const [spaceTab, setSpaceTab] = useState(ALL_TAB)
  const [formOpen, setFormOpen] = useState(false)
  const [editing, setEditing] = useState(null)
  const [viewing, setViewing] = useState(null)
  const [draftDetail, setDraftDetail] = useState(null)

  const range = useMemo(
    () => ({
      startDate: format(startOfWeek(startOfMonth(month), { weekStartsOn: 0 }), 'yyyy-MM-dd'),
      endDate: format(endOfWeek(endOfMonth(month), { weekStartsOn: 0 }), 'yyyy-MM-dd'),
    }),
    [month],
  )

  const { data: spaces } = useReadableSpaces()
  // 문서 관리에서 시작한 일정 추출이 아직 돌고 있으면 여기서도 알려준다(S15P11B106-287).
  // 셸이 들고 있는 값이라 화면을 옮겨도 유지된다 — 추출은 브라우저가 붙잡은 요청이라 서버에
  // 물어볼 진행 상태가 없다.
  const { extractingSchedules } = useAiJobQueue()
  const approvedQuery = useSchedules({ ...range, status: 'approved' })
  // 승인 대기 목록은 달 범위를 걸지 않는다.
  //
  // 검수할 초안이 어느 달에 있는지 관리자가 미리 알 수 없다. 문서에서 추출된 일정은 과거·미래
  // 어디로든 흩어지므로, 보고 있는 달로 걸면 「추출 완료」가 떴는데 목록이 비어 실패로 보이고
  // (S15P11B106-276 확인) 검수를 놓친 초안이 다른 달에 묻힌다. 캘린더만 달 단위로 둔다.
  const draftQuery = useSchedules({ status: 'draft' })

  const scopeKey = spaceTab === ALL_TAB ? null : spaceTab
  const approvedEvents = useMemo(
    () => filterBySpaceTab(approvedQuery.data ?? [], scopeKey),
    [approvedQuery.data, scopeKey],
  )
  const draftEvents = useMemo(
    () =>
      // 전체 탭에서는 filterBySpaceTab이 입력 배열을 그대로 돌려주므로,
      // 쿼리 캐시 배열을 제자리 정렬하지 않도록 복사한 뒤 정렬한다.
      [...filterBySpaceTab(draftQuery.data ?? [], scopeKey)].sort((a, b) => a.start - b.start),
    [draftQuery.data, scopeKey],
  )

  // 선택 날짜에 걸치는 승인 일정(우측 상세 패널용).
  const daySchedules = useMemo(
    () => approvedEvents.filter((e) => occursOn(e, selectedDate)).sort((a, b) => a.start - b.start),
    [approvedEvents, selectedDate],
  )

  // 주 뷰는 선택 날짜가 속한 한 주(일~토)를 본다.
  const weekDays = useMemo(
    () =>
      eachDayOfInterval({
        start: startOfWeek(selectedDate, { weekStartsOn: 0 }),
        end: endOfWeek(selectedDate, { weekStartsOn: 0 }),
      }),
    [selectedDate],
  )

  // 헤더 제목: 월 뷰는 "yyyy년 M월", 주 뷰는 선택 주의 기간("yyyy년 M월 d일 – d일").
  const periodLabel =
    viewMode === 'week'
      ? `${format(startOfWeek(selectedDate, { weekStartsOn: 0 }), 'yyyy년 M월 d일')} – ${format(endOfWeek(selectedDate, { weekStartsOn: 0 }), 'd일')}`
      : format(month, 'yyyy년 M월')

  // 월 이동 시 선택 날짜도 새 달의 같은 일(길이 초과 시 말일로 보정)로 옮긴다.
  const moveMonth = (delta) => {
    const next = addMonths(month, delta)
    const day = Math.min(getDate(selectedDate), getDaysInMonth(next))
    setMonth(next)
    setSelectedDate(setDate(next, day))
  }

  // 이전/다음 이동. 주 뷰는 주 단위로 옮기고, 조회 범위(month)도 새 주가 포함되도록 따라간다.
  const movePeriod = (delta) => {
    if (viewMode === 'week') {
      const next = addDays(selectedDate, delta * 7)
      setSelectedDate(next)
      setMonth(startOfMonth(next))
    } else {
      moveMonth(delta)
    }
  }

  const openCreate = () => {
    setEditing(null)
    setFormOpen(true)
  }

  // 구성원으로만 들어간 공간의 일정도 달력에 보인다. 그런 일정은 읽기만 한다.
  const openSchedule = (event) => {
    if (!canManageSchedule(event, access)) {
      setViewing(event)
      return
    }
    setEditing(event)
    setFormOpen(true)
  }

  return (
    <>
      <SectionTabs
        label="일정 관리 화면"
        tabs={[
          { value: 'calendar', label: '달력' },
          { value: 'drafts', label: '승인 대기', count: draftQuery.data && draftEvents.length },
        ]}
        value={tab}
        onChange={(next) => setParams(next === 'drafts' ? { tab: 'drafts' } : {}, { replace: true })}
      >
        {/* 무엇을 볼지 고르는 것이지 일정의 공개 범위가 아니다. 「전체 공개」와 헷갈리지 않게 적는다(S15P11B106-204). */}
        <div className="w-44">
          <Select
            aria-label="어느 공간의 일정을 볼지 고르기"
            value={spaceTab}
            onChange={(event) => setSpaceTab(event.target.value)}
            options={[
              { value: ALL_TAB, label: '모든 공간의 일정' },
              ...spaces
                .filter((space) => space.scopeKey !== ALL_SCOPE_KEY)
                .map((space) => ({ value: space.scopeKey, label: space.name })),
            ]}
            className="h-8 py-0"
          />
        </div>
        <Button size="sm" className="font-semibold" onClick={openCreate}>
          <Plus className="size-4" /> 일정 추가
        </Button>
      </SectionTabs>

      {tab === 'drafts' ? (
        <section>
          <p className="mb-3 text-sm text-slate-600">AI가 파일에서 찾은 일정입니다. 승인하면 달력에 보입니다.</p>
          {extractingSchedules.length > 0 && (
            <p className="mb-3 flex items-center gap-2 text-sm font-semibold text-slate-900">
              <Spinner size="sm" /> 일정 파일 {extractingSchedules.length}개를 읽는 중입니다. 끝나면 여기에 나타납니다.
            </p>
          )}
          {draftQuery.isError ? (
            <ScheduleLoadError onRetry={draftQuery.refetch} retrying={draftQuery.isFetching} />
          ) : (
            <ScheduleDraftTable
              drafts={draftEvents}
              spaces={spaces}
              loading={draftQuery.isLoading}
              onOpen={setDraftDetail}
              emptyState={
                <EmptyState
                  title="승인할 일정이 없습니다"
                  description="문서 관리에서 일정 파일을 올리면 AI가 찾은 일정이 여기에 모입니다."
                />
              }
            />
          )}
        </section>
      ) : approvedQuery.isError ? (
        <ScheduleLoadError onRetry={approvedQuery.refetch} retrying={approvedQuery.isFetching} />
      ) : (
        <>
          <div className="mb-3 flex flex-wrap items-center justify-between gap-3">
            <PeriodNav
              label={periodLabel}
              unit={viewMode === 'week' ? '주' : '달'}
              onMove={movePeriod}
              onToday={() => {
                setMonth(startOfMonth(new Date()))
                setSelectedDate(new Date())
              }}
            />
            <div className="flex rounded-lg border border-slate-300 bg-white p-0.5">
              {VIEW_MODES.map((mode) => (
                <button
                  key={mode.value}
                  type="button"
                  onClick={() => setViewMode(mode.value)}
                  aria-pressed={viewMode === mode.value}
                  className={cn(
                    'focus-ring h-7 rounded-md px-3 text-sm',
                    viewMode === mode.value
                      ? 'bg-primary-100 font-bold text-primary-800'
                      : 'text-slate-600 hover:text-slate-900',
                  )}
                >
                  {mode.label}
                </button>
              ))}
            </div>
          </div>
          <div className="grid items-start gap-6 lg:grid-cols-[minmax(0,1fr)_17rem]">
            {viewMode === 'month' ? (
              <CalendarGrid
                monthDate={month}
                events={approvedEvents}
                selectedDate={selectedDate}
                onSelectDate={setSelectedDate}
              />
            ) : (
              <WeekGrid
                weekDays={weekDays}
                events={approvedEvents}
                selectedDate={selectedDate}
                onSelectDate={setSelectedDate}
              />
            )}
            <ScheduleList
              title={format(selectedDate, 'M월 d일 EEEE', { locale: ko })}
              schedules={daySchedules}
              spaces={spaces}
              loading={approvedQuery.isLoading}
              emptyText="이날은 일정이 없습니다."
              onOpen={openSchedule}
            />
          </div>
        </>
      )}

      <AdminScheduleFormModal
        open={formOpen}
        onClose={() => setFormOpen(false)}
        initial={editing}
        defaultDate={selectedDate}
      />
      <ScheduleDetailModal open={Boolean(viewing)} onClose={() => setViewing(null)} event={viewing} spaces={spaces} />
      <ScheduleDraftDetailModal
        open={Boolean(draftDetail)}
        onClose={() => setDraftDetail(null)}
        draft={draftDetail}
      />
    </>
  )
}

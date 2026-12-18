import { useMemo, useState } from 'react'
import { useSearchParams } from 'react-router-dom'
import {
  startOfMonth,
  endOfMonth,
  startOfWeek,
  endOfWeek,
  addMonths,
  format,
  getDate,
  getDaysInMonth,
  isValid,
  parseISO,
  setDate,
} from 'date-fns'
import { ko } from 'date-fns/locale'
import { Plus } from 'lucide-react'
import CalendarGrid from '@/components/calendar/CalendarGrid'
import PeriodNav from '@/components/calendar/PeriodNav'
import ScheduleDetailModal from '@/components/calendar/ScheduleDetailModal'
import ScheduleFormModal from '@/components/calendar/ScheduleFormModal'
import ScheduleList from '@/components/calendar/ScheduleList'
import ScheduleLoadError from '@/components/calendar/ScheduleLoadError'
import SectionBar from '@/components/layout/SectionBar'
import { Button } from '@/components/ui'
import { occursOn } from '@/features/schedule/scheduleView'
import { useSchedules } from '@/features/schedule/useSchedules'
import { useSpaces } from '@/features/space/queries'
import { SCHEDULE_VISIBILITY } from '@/shared/constants/enums'

// 주소의 ?date=2026-12-17 로 처음 고를 날을 받는다. 홈의 일정 목록이 이 주소로 온다.
function initialDate(params) {
  const date = parseISO(params.get('date') ?? '')
  return isValid(date) ? date : new Date()
}

// 통합 달력. 전체·내 공간 일정 + 본인 개인 일정을 한 달력에서 본다.
export default function CalendarPage() {
  const [params] = useSearchParams()
  const [selectedDate, setSelectedDate] = useState(() => initialDate(params))
  const [month, setMonth] = useState(() => startOfMonth(selectedDate))
  const [modalOpen, setModalOpen] = useState(false)
  const [editing, setEditing] = useState(null)
  const [detailOpen, setDetailOpen] = useState(false)
  const [detailEvent, setDetailEvent] = useState(null)

  // 보이는 그리드 전체 범위로 조회(앞뒤 달 걸침 포함).
  const range = useMemo(
    () => ({
      startDate: format(startOfWeek(startOfMonth(month), { weekStartsOn: 0 }), 'yyyy-MM-dd'),
      endDate: format(endOfWeek(endOfMonth(month), { weekStartsOn: 0 }), 'yyyy-MM-dd'),
    }),
    [month],
  )

  const { data: events = [], isLoading, isError, refetch, isFetching } = useSchedules(range)
  const { data: spaces } = useSpaces()

  const daySchedules = useMemo(
    () => events.filter((e) => occursOn(e, selectedDate)).sort((a, b) => a.start - b.start),
    [events, selectedDate],
  )

  const myMonthSchedules = useMemo(() => {
    const monthStart = startOfMonth(month)
    const monthEnd = endOfMonth(month)
    // 일정 기간이 이번 달과 겹치면 포함(월 경계에 걸친 일정 누락 방지).
    return events
      .filter((e) => e.visibilityType === SCHEDULE_VISIBILITY.PERSONAL)
      .filter((e) => e.end >= monthStart && e.start <= monthEnd)
      .sort((a, b) => a.start - b.start)
  }, [events, month])

  // 월 이동 시 선택 날짜도 새 달의 같은 일(길이 초과 시 말일로 보정)로 옮긴다.
  const moveMonth = (delta) => {
    const next = addMonths(month, delta)
    const day = Math.min(getDate(selectedDate), getDaysInMonth(next))
    setMonth(next)
    setSelectedDate(setDate(next, day))
  }

  const openCreate = () => {
    setEditing(null)
    setModalOpen(true)
  }

  // 일정 클릭 시 먼저 읽기 전용 상세를 연다. 수정은 상세의 '수정하기'로만 진입한다.
  const handleEventClick = (event) => {
    setDetailEvent(event)
    setDetailOpen(true)
  }

  // 상세의 '수정하기' → 상세를 닫고 개인 일정 편집 모달로 전환한다.
  const handleEditFromDetail = (event) => {
    setDetailOpen(false)
    setEditing(event)
    setModalOpen(true)
  }

  return (
    <>
      <SectionBar>
        <PeriodNav
          label={format(month, 'yyyy년 M월')}
          onMove={moveMonth}
          onToday={() => {
            setMonth(startOfMonth(new Date()))
            setSelectedDate(new Date())
          }}
        />
        <Button size="sm" className="ml-auto shrink-0 font-semibold" onClick={openCreate} aria-label="일정 추가">
          <Plus className="size-4" /> <span className="max-sm:hidden">일정 추가</span>
        </Button>
      </SectionBar>

      {isError ? (
        <ScheduleLoadError onRetry={refetch} retrying={isFetching} />
      ) : (
        // 넓은 화면에서는 달력이 남은 높이를 채운다. 달력이 더 길면 화면이 굴러가고 옆 목록은 따라온다.
        <div className="-mb-6 grid gap-6 lg:min-h-[calc(100vh-153px)] lg:grid-cols-[minmax(0,1fr)_17rem]">
          <CalendarGrid
            monthDate={month}
            events={events}
            selectedDate={selectedDate}
            onSelectDate={setSelectedDate}
            fillHeight
          />
          <div className="space-y-7 lg:sticky lg:top-6 lg:max-h-[calc(100vh-153px)] lg:self-start lg:overflow-y-auto">
            <ScheduleList
              title={format(selectedDate, 'M월 d일 EEEE', { locale: ko })}
              schedules={daySchedules}
              spaces={spaces}
              loading={isLoading}
              emptyText="이날은 일정이 없습니다."
              onOpen={handleEventClick}
            />
            <ScheduleList
              title="이번 달 내 일정"
              schedules={myMonthSchedules}
              spaces={spaces}
              loading={isLoading}
              withDay
              emptyText="나만 보는 일정이 없습니다."
              onOpen={handleEventClick}
            />
          </div>
        </div>
      )}

      <ScheduleDetailModal
        open={detailOpen}
        onClose={() => setDetailOpen(false)}
        event={detailEvent}
        spaces={spaces}
        onEdit={handleEditFromDetail}
      />
      <ScheduleFormModal
        open={modalOpen}
        onClose={() => setModalOpen(false)}
        initial={editing}
        defaultDate={selectedDate}
      />
    </>
  )
}

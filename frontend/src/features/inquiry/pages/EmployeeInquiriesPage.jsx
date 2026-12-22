import { useEffect, useState } from 'react'
import { useQuery, useQueryClient } from '@tanstack/react-query'
import { PenLine } from 'lucide-react'
import { useLocation, useNavigate } from 'react-router-dom'
import { Button, EmptyState, Pagination, Spinner } from '@/components/ui'
import LoadError from '@/components/ui/LoadError'
import { SectionTabs } from '@/components/layout/SectionBar'
import SplitView, { SplitList } from '@/components/layout/SplitView'
import { INQUIRY_STATUS_LABELS } from '@/shared/constants/enums'
import { qk } from '@/shared/api/queryKeys'
import { dayLabel } from '@/shared/lib/dateLabel'
import { loadErrorOf } from '@/shared/lib/loadError'
import { useAuth } from '@/hooks/useAuth'
import { fetchInquiries, fetchInquiry } from '../api'
import { resolveSelectedInquiryId } from '../inquirySelection'
import { INQUIRY_STATUS_FILTER, toInquiryStatusParam } from '../statusFilter'
import { useInquiryTabs } from '../useInquiryTabs'
import MyInquiryArticle from '../components/MyInquiryArticle'

const NO_ITEMS = []

// 내가 보낸 문의. 왼쪽에서 고르고 오른쪽에서 답변을 읽는다.
export default function EmployeeInquiriesPage() {
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const { user } = useAuth()
  // 문의 작성 완료 후 넘어온 경우, 방금 작성한 문의를 선택 상태로 연다.
  const location = useLocation()
  const [filter, setFilter] = useState(INQUIRY_STATUS_FILTER.ALL)
  const [page, setPage] = useState(1)
  const [selectedId, setSelectedId] = useState(location.state?.selectedInquiryId ?? null)
  // 공간 관리자에게는 맡은 문의도 함께 내려오므로 내가 쓴 것만 고른다.
  const mine = { memberId: user?.userId }
  const params = { ...mine, page, size: 20, status: toInquiryStatusParam(filter), sort: 'createdAt,desc' }
  const tabs = useInquiryTabs(mine)
  const listQuery = useQuery({ queryKey: qk.inquiries.list(params), queryFn: () => fetchInquiries(params) })
  const inquiries = listQuery.data?.items ?? NO_ITEMS
  const listError = loadErrorOf(listQuery)

  useEffect(() => {
    const next = resolveSelectedInquiryId(inquiries, selectedId, listQuery.isFetching)
    if (next !== selectedId) setSelectedId(next)
  }, [inquiries, selectedId, listQuery.isFetching])

  const detailQuery = useQuery({
    queryKey: qk.inquiries.detail(selectedId),
    queryFn: () => fetchInquiry(selectedId),
    enabled: Boolean(selectedId),
  })

  // 새 답을 열어 보면 서버가 읽음으로 적는다. 목록의 「새 답변」과 메뉴 숫자를 다시 받아 지운다.
  const openedUnread = Boolean(detailQuery.data) && inquiries.some(
    (item) => item.inquiryId === detailQuery.data.inquiryId && item.unreadAnswer,
  )
  useEffect(() => {
    if (!openedUnread) return
    queryClient.invalidateQueries({ queryKey: qk.notices })
    queryClient.invalidateQueries({ queryKey: qk.inquiries.all, refetchType: 'active' })
  }, [openedUnread, queryClient])

  return (
    <section>
      <SectionTabs
        label="문의 거르기"
        tabs={tabs}
        value={filter}
        onChange={(value) => {
          setFilter(value)
          setPage(1)
        }}
      >
        <Button size="sm" onClick={() => navigate('/inquiries/new')} aria-label="문의 쓰기">
          <PenLine className="size-4" /> <span className="max-sm:hidden">문의 쓰기</span>
        </Button>
      </SectionTabs>
      {listQuery.isLoading ? (
        <div className="flex justify-center py-24">
          <Spinner />
        </div>
      ) : listError ? (
        <LoadError error={listError} onRetry={listQuery.refetch} className="py-24" />
      ) : inquiries.length === 0 ? (
        <EmptyState
          title={filter === INQUIRY_STATUS_FILTER.ALL ? '아직 보낸 문의가 없습니다' : '여기에 해당하는 문의가 없습니다'}
          description="위키에서 찾지 못한 것은 담당자에게 물어보세요."
          className="py-24"
        />
      ) : (
        <SplitView
          belowBar
          list={
            <>
              <SplitList
                items={inquiries}
                itemKey="inquiryId"
                selectedKey={selectedId}
                onSelect={setSelectedId}
                render={(inquiry) => ({
                  title: inquiry.title,
                  detail: (
                    <>
                      <span className="min-w-0 truncate">
                        {inquiry.unreadAnswer ? (
                          <strong className="font-bold text-primary-700">새 답변</strong>
                        ) : (
                          INQUIRY_STATUS_LABELS[inquiry.status]
                        )}
                        {inquiry.assignee?.name && `, 담당 ${inquiry.assignee.name}`}
                      </span>
                      <span className="ml-auto shrink-0 tabular-nums">{dayLabel(inquiry.createdAt)}</span>
                    </>
                  ),
                })}
              />
              <Pagination page={page} totalPages={listQuery.data?.totalPages} onChange={setPage} className="pt-4" />
            </>
          }
        >
          {detailQuery.data ? (
            <MyInquiryArticle inquiry={detailQuery.data} onWithdrawn={() => setSelectedId(null)} />
          ) : detailQuery.isError ? (
            <LoadError
              error={detailQuery.error}
              onRetry={detailQuery.refetch}
              title="문의를 불러오지 못했습니다."
              missingTitle="없거나 볼 수 없는 문의입니다."
              className="py-24"
            />
          ) : (
            <div className="flex justify-center py-24">
              <Spinner />
            </div>
          )}
        </SplitView>
      )}
    </section>
  )
}

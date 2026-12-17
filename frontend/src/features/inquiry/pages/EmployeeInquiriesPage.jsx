import { useEffect, useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { PenLine } from 'lucide-react'
import { useLocation, useNavigate } from 'react-router-dom'
import { Button, EmptyState, Pagination, Spinner } from '@/components/ui'
import { SectionTabs } from '@/components/layout/SectionBar'
import SplitView, { SplitList } from '@/components/layout/SplitView'
import { INQUIRY_PRIORITY, INQUIRY_STATUS_LABELS } from '@/shared/constants/enums'
import { qk } from '@/shared/api/queryKeys'
import { dayLabel } from '@/shared/lib/dateLabel'
import { useAuth } from '@/hooks/useAuth'
import { fetchInquiries, fetchInquiry } from '../api'
import { resolveSelectedInquiryId } from '../inquirySelection'
import { INQUIRY_STATUS_FILTER, toInquiryStatusParam } from '../statusFilter'
import { useInquiryTabs } from '../useInquiryTabs'
import InquiryAttachments from '../components/InquiryAttachments'
import { InquiryPriority, InquiryStatus } from '../components/InquiryLabels'
import { personLabel } from '../personLabel'

const NO_ITEMS = []

// 내가 보낸 문의. 왼쪽에서 고르고 오른쪽에서 답변을 읽는다.
export default function EmployeeInquiriesPage() {
  const navigate = useNavigate()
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

  useEffect(() => {
    const next = resolveSelectedInquiryId(inquiries, selectedId, listQuery.isFetching)
    if (next !== selectedId) setSelectedId(next)
  }, [inquiries, selectedId, listQuery.isFetching])

  const detailQuery = useQuery({
    queryKey: qk.inquiries.detail(selectedId),
    queryFn: () => fetchInquiry(selectedId),
    enabled: Boolean(selectedId),
  })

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
                        {INQUIRY_STATUS_LABELS[inquiry.status]}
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
            <InquiryArticle inquiry={detailQuery.data} />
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

function InquiryArticle({ inquiry }) {
  const { answer } = inquiry
  const assignee = personLabel(inquiry.assignee)
  return (
    <article className="max-w-3xl px-6 py-6">
      <h2 className="text-xl font-bold tracking-tight text-slate-900">{inquiry.title}</h2>
      <div className="mt-1.5 flex flex-wrap items-center gap-x-4 gap-y-1 text-sm text-slate-600">
        <InquiryStatus status={inquiry.status} />
        {inquiry.priority === INQUIRY_PRIORITY.HIGH && (
          <span>
            중요도 <InquiryPriority priority={inquiry.priority} />
          </span>
        )}
        <span>{dayLabel(inquiry.createdAt)}에 보냄</span>
        {assignee && <span>담당 {assignee}</span>}
      </div>
      <p className="mt-6 text-[0.9375rem] leading-7 break-words whitespace-pre-line text-slate-900">{inquiry.content}</p>
      <InquiryAttachments attachments={inquiry.attachments} />

      <section className="mt-8 border-t border-slate-200 pt-6">
        {answer?.content ? (
          <>
            <h3 className="text-sm font-bold text-slate-900">
              {answer.adminName ?? inquiry.assignee?.name ?? '담당자'} 님의 답변
              <span className="ml-2.5 font-normal text-slate-600">
                {dayLabel(answer.createdAt)}
                {answer.updatedAt && answer.updatedAt !== answer.createdAt && ', 고침'}
              </span>
            </h3>
            <p className="mt-2.5 text-[0.9375rem] leading-7 break-words whitespace-pre-line text-slate-900">
              {answer.content}
            </p>
          </>
        ) : (
          <p className="text-sm text-slate-600">아직 답변이 없습니다. 담당자가 답하면 여기에 나타납니다.</p>
        )}
      </section>
    </article>
  )
}

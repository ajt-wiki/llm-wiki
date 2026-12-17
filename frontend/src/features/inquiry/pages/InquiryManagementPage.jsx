import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { EmptyState, Pagination, Select } from '@/components/ui'
import SearchField from '@/components/ui/SearchField'
import { SectionTabs } from '@/components/layout/SectionBar'
import { INQUIRY_PRIORITY } from '@/shared/constants/enums'
import { qk } from '@/shared/api/queryKeys'
import { useAuth } from '@/hooks/useAuth'
import { fetchDepartments } from '@/api/departments'
import { fetchInquiries } from '../api'
import { INQUIRY_STATUS_FILTER, toInquiryStatusParam } from '../statusFilter'
import { useInquiryTabs } from '../useInquiryTabs'
import InquiryTable from '../components/InquiryTable'

const NO_ITEMS = []
const SORT_BY_PRIORITY = 'priority,desc'
const PRIORITY_ORDER = {
  [INQUIRY_PRIORITY.HIGH]: 3,
  [INQUIRY_PRIORITY.NORMAL]: 2,
  [INQUIRY_PRIORITY.LOW]: 1,
}

// 담당 문의. 최고관리자는 회사의 모든 문의를, 공간 관리자는 자기가 맡은 문의를 본다.
export default function InquiryManagementPage() {
  const { user, isSuperAdmin } = useAuth()
  const [page, setPage] = useState(1)
  const [keyword, setKeyword] = useState('')
  const [sort, setSort] = useState(SORT_BY_PRIORITY)
  const [departmentId, setDepartmentId] = useState('')
  const [filter, setFilter] = useState(INQUIRY_STATUS_FILTER.ALL)

  // 서버는 내가 쓴 문의도 함께 주므로 맡은 것만 고른다 — 내가 쓴 문의는 「문의하기」에서 본다.
  const scope = { keyword: keyword || undefined, assigneeId: isSuperAdmin ? undefined : user?.userId }
  const tabs = useInquiryTabs(scope)
  const params = {
    ...scope,
    page,
    size: 20,
    status: toInquiryStatusParam(filter),
    // 백엔드는 createdAt/updatedAt 정렬만 허용한다. 중요도 정렬은 현재 페이지에서 처리한다.
    sort: sort === SORT_BY_PRIORITY ? 'createdAt,desc' : sort,
  }
  const query = useQuery({ queryKey: qk.inquiries.list(params), queryFn: () => fetchInquiries(params) })
  const { data: departments = NO_ITEMS } = useQuery({
    queryKey: qk.departments.list,
    queryFn: fetchDepartments,
    enabled: isSuperAdmin,
  })

  // 조건을 바꾸면 첫 쪽부터 다시 본다.
  function change(setter) {
    return (value) => {
      setter(value)
      setPage(1)
    }
  }

  // 문의 목록 API에 부서 파라미터가 없어 현재 페이지에서 담당자의 부서로 걸러낸다.
  const inquiries = (query.data?.items ?? NO_ITEMS).filter(
    (item) => !departmentId || String(item.assignee?.department?.departmentId) === departmentId,
  )
  if (sort === SORT_BY_PRIORITY) {
    inquiries.sort((left, right) => (PRIORITY_ORDER[right.priority] ?? 0) - (PRIORITY_ORDER[left.priority] ?? 0))
  }

  return (
    <section>
      <SectionTabs label="문의 거르기" tabs={tabs} value={filter} onChange={change(setFilter)} />
      <div className="mb-3 flex flex-wrap items-center gap-2.5">
        <SearchField label="제목이나 보낸 사람으로 찾기" value={keyword} onSearch={change(setKeyword)} />
        {isSuperAdmin && (
          <div className="w-44 shrink-0">
            <Select
              aria-label="담당자의 부서 고르기"
              className="h-9"
              value={departmentId}
              onChange={(event) => change(setDepartmentId)(event.target.value)}
              options={[
                { value: '', label: '모든 담당 부서' },
                ...departments.map((department) => ({
                  value: String(department.departmentId),
                  label: department.name,
                })),
              ]}
            />
          </div>
        )}
        <div className="w-40 shrink-0">
          <Select
            aria-label="차례 고르기"
            className="h-9"
            value={sort}
            onChange={(event) => setSort(event.target.value)}
            options={[
              { value: SORT_BY_PRIORITY, label: '중요한 순' },
              { value: 'createdAt,desc', label: '최근 순' },
              { value: 'createdAt,asc', label: '오래된 순' },
            ]}
          />
        </div>
      </div>
      <InquiryTable
        inquiries={inquiries}
        loading={query.isLoading}
        emptyState={
          <EmptyState title={keyword || departmentId ? '조건에 맞는 문의가 없습니다' : '맡은 문의가 없습니다'} />
        }
      />
      <Pagination page={page} totalPages={query.data?.totalPages ?? 1} onChange={setPage} className="py-4" />
    </section>
  )
}

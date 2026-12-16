import { useState } from 'react'
import { useQueries, useQuery } from '@tanstack/react-query'
import { useNavigate } from 'react-router-dom'
import Button from '@/components/ui/Button'
import DataTable from '@/components/ui/DataTable'
import EmptyState from '@/components/ui/EmptyState'
import Pagination from '@/components/ui/Pagination'
import SearchBar from '@/components/ui/SearchBar'
import Select from '@/components/ui/Select'
import { ACCOUNT_STATUS, ROLES, SIGNUP_STATUS } from '@/shared/constants/enums'
import { qk } from '@/shared/api/queryKeys'
import { useAuth } from '@/hooks/useAuth'
import { fetchDepartments, fetchSignupRequests, fetchUsers } from '../api'
import { AccountBadge, EmployeeAvatar, RoleBadge, SpaceBadges, StatCard } from '../components/MemberUi'

const PAGE_SIZE = 20

// 상단 통계 카드가 곧 목록 필터다. 각 값은 fetchUsers의 role·status 조건에 매핑된다.
const CARD_FILTERS = {
  all: 'all',
  superAdmin: ROLES.SUPER_ADMIN,
  inactive: ACCOUNT_STATUS.INACTIVE,
}

export default function EmployeeListPage() {
  const navigate = useNavigate()
  // 공간 관리자는 공간에 넣을 사람을 찾으려고 목록만 본다.
  // 가입 승인과 상세·수정, 누가 어느 공간에 있는지는 최고관리자만 본다.
  const { isSuperAdmin } = useAuth()
  const [searchInput, setSearchInput] = useState('')
  const [keyword, setKeyword] = useState('')
  // 상단 카드로 선택하는 역할·상태 필터('all'|super_admin|inactive).
  const [filter, setFilter] = useState('all')
  // 부서 필터(단일 선택, null이면 전체 부서).
  const [departmentId, setDepartmentId] = useState(null)
  const [page, setPage] = useState(1)

  // 검색어·필터를 바꾸면 목록 조건이 달라지므로 첫 페이지부터 다시 본다.
  const handleSearch = (value) => {
    setKeyword(value)
    setPage(1)
  }
  const handleFilter = (value) => {
    setFilter(value)
    setPage(1)
  }
  // 부서 필터는 드롭다운에서 하나만 선택한다. 빈 값('전체 부서')이면 필터를 해제한다.
  const handleDepartment = (value) => {
    setDepartmentId(value || null)
    setPage(1)
  }

  // query.data는 백엔드 JSON 응답입니다.
  // items=직원 배열, totalCount=전체 직원 수, page/totalPages=페이지 정보입니다.
  // 직원 목록은 가입 승인(approved)된 계정만 대상으로 합니다.
  const params = {
    page,
    size: PAGE_SIZE,
    signupStatus: SIGNUP_STATUS.APPROVED,
    keyword: keyword || undefined,
    role: filter === ROLES.SUPER_ADMIN ? filter : undefined,
    status: filter === ACCOUNT_STATUS.INACTIVE ? filter : undefined,
    departmentId: departmentId || undefined,
  }
  const query = useQuery({
    queryKey: qk.users.list(params),
    queryFn: () => fetchUsers(params),
  })
  // 가입 승인 대기 인원은 직원 목록이 아닌 GET /signup-requests 응답에서 받습니다.
  // totalCount가 현재 승인 처리를 기다리는 계정 수이며, '가입 승인' 버튼의 배지로 노출합니다.
  // 가입 신청 API는 최고관리자 전용(나머지는 403)이므로 최고관리자일 때만 조회한다.
  const pendingSignupQuery = useQuery({
    queryKey: qk.signupRequests.list({ status: SIGNUP_STATUS.PENDING, page: 1, size: 1 }),
    queryFn: () =>
      fetchSignupRequests({
        status: SIGNUP_STATUS.PENDING,
        page: 1,
        size: 1,
      }),
    enabled: isSuperAdmin,
  })
  const pendingCount = pendingSignupQuery.data?.totalCount ?? 0

  const departmentsQuery = useQuery({
    queryKey: qk.departments.list,
    queryFn: fetchDepartments,
  })
  const departments = departmentsQuery.data ?? []
  const employees = query.data?.items ?? []

  // 상단 카드의 카운트는 현재 페이지가 아니라 전체 승인 계정 기준이어야 하므로
  // 조건별로 size=1 조회해 totalCount만 받아온다.
  const countQueries = useQueries({
    queries: [
      { page: 1, size: 1, signupStatus: SIGNUP_STATUS.APPROVED },
      { page: 1, size: 1, signupStatus: SIGNUP_STATUS.APPROVED, role: ROLES.SUPER_ADMIN },
      { page: 1, size: 1, signupStatus: SIGNUP_STATUS.APPROVED, status: ACCOUNT_STATUS.INACTIVE },
    ].map((countParams) => ({
      queryKey: qk.users.list(countParams),
      queryFn: () => fetchUsers(countParams),
    })),
  })
  const [totalCount, superAdminCount, inactiveCount] = countQueries.map(
    (countQuery) => countQuery.data?.totalCount ?? 0,
  )

  // width 를 주면 표가 table-fixed 로 그려진다 — 카드 필터를 바꿔도
  // 남은 행의 이메일·부서 길이에 따라 열이 밀리지 않는다.
  // 공간과 '관리' 열이 없는 공간 관리자 화면에서는 남는 폭을 브라우저가 나눠 채운다.
  const columns = [
    {
      key: 'name',
      header: '이름',
      width: '16%',
      render: (employee) => (
        // 긴 이름이 세 줄로 늘어나 행 높이를 밀지 않도록 한 줄로 줄이고 '…'로 끝낸다.
        <div className="flex min-w-0 items-center gap-3">
          <EmployeeAvatar employee={employee} />
          <span className="truncate font-semibold text-slate-800" title={employee.name}>
            {employee.name}
          </span>
        </div>
      ),
    },
    { key: 'employeeNo', header: '사번', width: '12%' },
    { key: 'email', header: '이메일', width: '18%' },
    { key: 'department', header: '부서', width: '12%', render: (employee) => employee.department?.name ?? '-' },
    ...(isSuperAdmin
      ? [{ key: 'spaces', header: '공간', width: '20%', render: (employee) => <SpaceBadges spaces={employee.spaces} /> }]
      : []),
    { key: 'role', header: '역할', width: '10%', render: (employee) => <RoleBadge role={employee.role} /> },
    { key: 'accountStatus', header: '상태', width: '8%', render: (employee) => <AccountBadge status={employee.accountStatus} /> },
    ...(isSuperAdmin
      ? [
          {
            key: 'manage',
            header: '관리',
            width: '12%',
            render: (employee) => (
              <Button
                size="sm"
                variant="outline"
                onClick={(event) => {
                  event.stopPropagation()
                  navigate(`/admin/users/${employee.userId}`)
                }}
              >
                상세보기
              </Button>
            ),
          },
        ]
      : []),
  ]

  return (
    <div className="space-y-5">
      {/* 통계 카드는 클릭하면 해당 조건으로 목록을 필터링한다(카드 = 필터). */}
      <section className="grid gap-4 sm:grid-cols-3">
        <StatCard
          label="전체 직원"
          value={totalCount}
          caption="현재 등록 계정"
          onClick={() => handleFilter(CARD_FILTERS.all)}
          active={filter === CARD_FILTERS.all}
        />
        <StatCard
          label="최고관리자"
          value={superAdminCount}
          tone="blue"
          caption="공간과 계정을 관리"
          onClick={() => handleFilter(CARD_FILTERS.superAdmin)}
          active={filter === CARD_FILTERS.superAdmin}
        />
        <StatCard
          label="비활성"
          value={inactiveCount}
          tone="slate"
          caption="비활성 계정"
          onClick={() => handleFilter(CARD_FILTERS.inactive)}
          active={filter === CARD_FILTERS.inactive}
        />
      </section>

      <section className="overflow-hidden rounded-2xl border border-slate-200 bg-white shadow-sm">
        <div className="flex flex-wrap items-end justify-between gap-4 px-5 py-4">
          <div>
            <div className="flex items-center gap-2">
              <h2 className="text-lg font-bold text-slate-900">직원 현황</h2>
              <span className="rounded-full bg-primary-50 px-2.5 py-1 text-xs font-semibold text-primary-600">
                {totalCount}명
              </span>
            </div>
            <p className="mt-1 text-sm text-slate-400">{isSuperAdmin ? '직원을 누르면 역할과 계정 상태를 바꿀 수 있습니다.' : '공간에 사람을 넣을 때 이 목록에서 고릅니다.'}</p>
          </div>
          {isSuperAdmin && (
            <Button onClick={() => navigate('/admin/signup-requests')}>
              가입 승인
              {pendingCount > 0 && (
                <span className="ml-2 inline-flex min-w-5 items-center justify-center rounded-full bg-white/20 px-1.5 text-xs font-semibold">
                  {pendingCount}
                </span>
              )}
            </Button>
          )}
        </div>
        <div className="flex flex-wrap items-center gap-3 border-t border-slate-100 px-5 py-3">
          <SearchBar
            value={searchInput}
            onChange={setSearchInput}
            onSearch={handleSearch}
            placeholder="이름 또는 부서로 검색"
            className="min-w-64 flex-1"
          />
          {/* 부서별 필터: 하나의 드롭다운에서 선택한다. '전체 부서'는 필터 해제. */}
          <Select
            value={departmentId ?? ''}
            onChange={(event) => handleDepartment(event.target.value)}
            className="min-w-44"
            aria-label="부서 필터"
          >
            <option value="">전체 부서</option>
            {departments.map((department) => (
              <option key={department.departmentId} value={department.departmentId}>
                {department.name}
              </option>
            ))}
          </Select>
        </div>
        <DataTable
          className="rounded-none border-0 shadow-none"
          columns={columns}
          rows={employees}
          rowKey="userId"
          loading={query.isLoading}
          onRowClick={
            isSuperAdmin ? (employee) => navigate(`/admin/users/${employee.userId}`) : undefined
          }
          emptyState={<EmptyState title="조건에 맞는 직원이 없습니다." />}
        />
        {(query.data?.totalPages ?? 1) > 1 && (
          <div className="border-t border-slate-100 px-5 py-4">
            <Pagination page={query.data.page} totalPages={query.data.totalPages} onChange={setPage} />
          </div>
        )}
      </section>
    </div>
  )
}

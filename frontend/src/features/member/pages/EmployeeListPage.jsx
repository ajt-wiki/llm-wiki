import { useQuery } from '@tanstack/react-query'
import { Link } from 'react-router-dom'
import { DataTable, EmptyState, Pagination, Select } from '@/components/ui'
import SearchField from '@/components/ui/SearchField'
import { ACCOUNT_STATUS, ROLES, SIGNUP_STATUS } from '@/shared/constants/enums'
import { qk } from '@/shared/api/queryKeys'
import { useListConditions } from '@/shared/lib/listAddress'
import { useAuth } from '@/hooks/useAuth'
import { fetchDepartments, fetchUsers } from '../api'
import MemberSectionTabs from '../components/MemberSectionTabs'
import { AccountText, MemberSpaces, PersonName, RoleText } from '../components/MemberUi'

const PAGE_SIZE = 20

// 역할과 계정 상태는 서버에서 따로 거르는 조건이지만, 둘을 겹쳐 볼 일이 없어 하나로 고른다.
const ACCOUNT_FILTERS = [
  { value: '', label: '모든 계정', params: {} },
  { value: 'superAdmin', label: '최고관리자만', params: { role: ROLES.SUPER_ADMIN } },
  { value: 'inactive', label: '비활성 계정만', params: { status: ACCOUNT_STATUS.INACTIVE } },
]

const CONDITIONS = { keyword: '', department: '', account: '', page: 1 }

export default function EmployeeListPage() {
  // 공간 관리자는 공간에 넣을 사람을 찾으려고 목록만 본다.
  // 가입 승인과 상세·수정, 누가 어느 공간에 있는지는 최고관리자만 본다.
  const { isSuperAdmin } = useAuth()
  const [{ keyword, account: accountFilter, department: departmentId, page }, change] = useListConditions(CONDITIONS)

  // 직원 목록은 가입 승인(approved)된 계정만 대상으로 한다.
  const params = {
    page,
    size: PAGE_SIZE,
    signupStatus: SIGNUP_STATUS.APPROVED,
    keyword: keyword || undefined,
    departmentId: departmentId || undefined,
    ...ACCOUNT_FILTERS.find((filter) => filter.value === accountFilter)?.params,
  }
  const query = useQuery({ queryKey: qk.users.list(params), queryFn: () => fetchUsers(params) })
  const { data: departments = [] } = useQuery({ queryKey: qk.departments.list, queryFn: fetchDepartments })

  const columns = [
    {
      key: 'name',
      header: '이름',
      className: 'cell-name py-2',
      render: (employee) =>
        isSuperAdmin ? (
          <Link
            to={`/admin/users/${employee.userId}`}
            data-row-link
            className="focus-ring block rounded-sm [&:hover>:first-child]:text-primary-700 [&:hover>:first-child]:underline"
          >
            <PersonName name={employee.name} email={employee.email} />
          </Link>
        ) : (
          <PersonName name={employee.name} email={employee.email} />
        ),
    },
    { key: 'employeeNo', header: '사번', className: 'tabular-nums', render: (employee) => employee.employeeNo ?? '없음' },
    { key: 'department', header: '부서', render: (employee) => employee.department?.name ?? '없음' },
    ...(isSuperAdmin
      ? [
          {
            key: 'spaces',
            header: '들어가 있는 공간',
            className: 'min-w-48 whitespace-normal',
            render: (employee) => <MemberSpaces spaces={employee.spaces} limit={3} />,
          },
        ]
      : []),
    { key: 'role', header: '역할', render: (employee) => <RoleText role={employee.role} /> },
    { key: 'accountStatus', header: '계정', render: (employee) => <AccountText status={employee.accountStatus} /> },
  ]

  return (
    <section>
      {isSuperAdmin ? (
        <MemberSectionTabs />
      ) : (
        <p className="mb-4 text-sm text-slate-600">공간에 사람을 넣을 때 이 목록에서 고릅니다.</p>
      )}
      <div className="mb-3 flex flex-wrap items-center gap-2.5">
        <SearchField label="이름이나 부서로 찾기" value={keyword} onSearch={(next) => change({ keyword: next })} />
        <div className="w-40 shrink-0">
          <Select
            aria-label="부서 고르기"
            className="h-9"
            value={departmentId}
            onChange={(event) => change({ department: event.target.value })}
            options={[
              { value: '', label: '모든 부서' },
              ...departments.map((department) => ({ value: department.departmentId, label: department.name })),
            ]}
          />
        </div>
        <div className="w-40 shrink-0">
          <Select
            aria-label="계정 고르기"
            className="h-9"
            value={accountFilter}
            onChange={(event) => change({ account: event.target.value })}
            options={ACCOUNT_FILTERS}
          />
        </div>
      </div>
      <DataTable
        columns={columns}
        rows={query.data?.items ?? []}
        rowKey="userId"
        loading={query.isLoading}
        tableClassName={isSuperAdmin ? 'min-w-[720px]' : 'min-w-[560px]'}
        emptyState={<EmptyState title="조건에 맞는 직원이 없습니다" />}
      />
      <Pagination page={page} totalPages={query.data?.totalPages ?? 1} onChange={(next) => change({ page: next })} className="py-4" />
    </section>
  )
}

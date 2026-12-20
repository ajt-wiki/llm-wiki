import { useQuery } from '@tanstack/react-query'
import { Pencil } from 'lucide-react'
import { useNavigate, useParams } from 'react-router-dom'
import { Button, EmptyState, Spinner } from '@/components/ui'
import LoadError from '@/components/ui/LoadError'
import FactList from '@/components/ui/FactList'
import SectionBar, { BackLink } from '@/components/layout/SectionBar'
import { qk } from '@/shared/api/queryKeys'
import { dayLabel } from '@/shared/lib/dateLabel'
import { fetchUser } from '../api'
import { AccountText, MemberSpaces, RoleText } from '../components/MemberUi'

export default function EmployeeDetailPage() {
  const { userId } = useParams()
  const navigate = useNavigate()
  const query = useQuery({ queryKey: qk.users.detail(userId), queryFn: () => fetchUser(userId) })

  if (query.isLoading) {
    return (
      <div className="flex justify-center py-24">
        <Spinner />
      </div>
    )
  }
  const employee = query.data
  return (
    <section>
      <SectionBar>
        <BackLink to="/admin/users">직원</BackLink>
      </SectionBar>
      {employee ? (
        <div className="max-w-2xl">
          <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
            <div className="min-w-0">
              <h2 className="truncate text-xl font-bold tracking-tight text-slate-900">{employee.name}</h2>
              <p className="mt-1 truncate text-sm text-slate-600">{employee.email}</p>
            </div>
            <Button variant="outline" className="h-9" onClick={() => navigate(`/admin/users/${userId}/edit`)}>
              <Pencil className="size-4" /> 정보 고치기
            </Button>
          </div>
          <FactList
            items={[
              ['사번', employee.employeeNo],
              ['부서', employee.department?.name],
              ['역할', <RoleText key="role" role={employee.role} />],
              ['들어가 있는 공간', <MemberSpaces key="spaces" spaces={employee.spaces} />],
              ['계정', <AccountText key="status" status={employee.accountStatus} />],
              ['만든 날', dayLabel(employee.createdAt)],
              ['고친 날', dayLabel(employee.updatedAt)],
            ]}
          />
        </div>
      ) : query.isError ? (
        <LoadError
          error={query.error}
          onRetry={query.refetch}
          title="직원 정보를 불러오지 못했습니다."
          missingTitle="없거나 볼 수 없는 직원입니다."
        />
      ) : (
        <EmptyState title="직원 정보를 찾을 수 없습니다" />
      )}
    </section>
  )
}

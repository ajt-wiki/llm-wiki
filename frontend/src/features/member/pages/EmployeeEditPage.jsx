import { useEffect, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useNavigate, useParams } from 'react-router-dom'
import Button from '@/components/ui/Button'
import Input from '@/components/ui/Input'
import Select from '@/components/ui/Select'
import Spinner from '@/components/ui/Spinner'
import { useToast } from '@/components/ui'
import SectionBar, { BackLink } from '@/components/layout/SectionBar'
import { ACCOUNT_STATUS, ROLE_LABELS, ROLES } from '@/shared/constants/enums'
import { qk } from '@/shared/api/queryKeys'
import { sanitizePlainName } from '@/shared/lib/sanitizePlainName'
import { useAuth } from '@/hooks/useAuth'
import { fetchDepartments, fetchUser, updateUser } from '../api'

const MEMBER_NAME_MAX_LENGTH = 50

export default function EmployeeEditPage() {
  const { userId } = useParams()
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const toast = useToast()
  const { user } = useAuth()
  // 최고관리자는 자기 역할을 내리거나 자기 계정을 끌 수 없다(백엔드 409). 마지막 한 명이 사라지지 않게 한다.
  const isSelf = user?.userId === userId
  const userQuery = useQuery({ queryKey: qk.users.detail(userId), queryFn: () => fetchUser(userId) })
  const departmentsQuery = useQuery({ queryKey: qk.departments.list, queryFn: fetchDepartments })
  const [form, setForm] = useState({ name: '', departmentId: '', role: ROLES.MEMBER, accountStatus: ACCOUNT_STATUS.ACTIVE })

  useEffect(() => {
    if (!userQuery.data) return
    // 화면 입력값을 백엔드 JSON 필드와 맞춥니다.
    // department는 객체이므로 수정 요청에는 department.departmentId만 보냅니다.
    setForm({
      name: userQuery.data.name,
      departmentId: userQuery.data.department?.departmentId ?? '',
      role: userQuery.data.role,
      accountStatus: userQuery.data.accountStatus,
    })
  }, [userQuery.data])

  const mutation = useMutation({
    mutationFn: () => updateUser(userId, form),
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: qk.users.all })
      toast.success('직원 정보가 저장되었습니다.')
      navigate(`/admin/users/${userId}`)
    },
    onError: (error) => toast.error(error.message ?? '직원 정보를 저장하지 못했습니다.'),
  })

  if (userQuery.isLoading) return <div className="flex justify-center py-24"><Spinner /></div>
  const employee = userQuery.data

  return (
    <section>
      <SectionBar>
        <BackLink to={`/admin/users/${userId}`}>{employee?.name ?? '직원'}</BackLink>
      </SectionBar>
      <form
        className="grid max-w-2xl gap-x-4 gap-y-5 sm:grid-cols-2"
        onSubmit={(event) => {
          event.preventDefault()
          mutation.mutate()
        }}
      >
        <Input
          label="이름"
          required
          value={form.name}
          maxLength={MEMBER_NAME_MAX_LENGTH}
          error={
            form.name.length >= MEMBER_NAME_MAX_LENGTH
              ? `이름은 최대 ${MEMBER_NAME_MAX_LENGTH}자까지 입력할 수 있습니다.`
              : undefined
          }
          onChange={(event) => setForm({ ...form, name: sanitizePlainName(event.target.value) })}
        />
        <Input label="사번" value={employee?.employeeNo ?? ''} disabled />
        <Select
          label="부서"
          required
          value={form.departmentId}
          onChange={(event) => setForm({ ...form, departmentId: event.target.value })}
          options={(departmentsQuery.data ?? []).map((department) => ({ value: department.departmentId, label: department.name }))}
        />
        <Select
          label="역할"
          value={form.role}
          onChange={(event) => setForm({ ...form, role: event.target.value })}
          options={[ROLES.MEMBER, ROLES.SUPER_ADMIN].map((role) => ({ value: role, label: ROLE_LABELS[role] }))}
          disabled={isSelf}
          hint={isSelf ? '내 계정의 역할은 바꿀 수 없습니다.' : '공간 관리자는 공간 화면에서 정합니다.'}
        />
        <Input label="이메일 (로그인 ID)" value={employee?.email ?? ''} disabled className="sm:col-span-2" />
        <div className="sm:col-span-2">
          <p className="mb-2 text-sm font-medium text-slate-700">계정 상태</p>
          <div className="inline-flex rounded-lg bg-slate-100 p-1">
            {[ACCOUNT_STATUS.ACTIVE, ACCOUNT_STATUS.INACTIVE].map((status) => (
              <button
                key={status}
                type="button"
                disabled={isSelf}
                onClick={() => setForm({ ...form, accountStatus: status })}
                className={`rounded-md px-5 py-2 text-sm font-medium ${form.accountStatus === status ? 'bg-white text-slate-900 shadow-sm' : 'text-slate-400'} ${isSelf ? 'cursor-not-allowed opacity-60' : ''}`}
              >
                {status === ACCOUNT_STATUS.ACTIVE ? '활성' : '비활성'}
              </button>
            ))}
          </div>
          <p className="mt-2 text-xs text-slate-400">
            {isSelf ? '내 계정은 막을 수 없습니다.' : '비활성으로 바꾸면 바로 로그인할 수 없습니다.'}
          </p>
        </div>
        <div className="flex gap-2 border-t border-slate-200 pt-5 sm:col-span-2">
          <Button type="submit" loading={mutation.isPending}>
            저장
          </Button>
          <Button variant="outline" onClick={() => navigate(`/admin/users/${userId}`)}>
            취소
          </Button>
        </div>
      </form>
    </section>
  )
}

import { useEffect, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useNavigate, useParams } from 'react-router-dom'
import Button from '@/components/ui/Button'
import Input from '@/components/ui/Input'
import Select from '@/components/ui/Select'
import LoadError from '@/components/ui/LoadError'
import Spinner from '@/components/ui/Spinner'
import { useToast } from '@/components/ui'
import Segmented from '@/components/ui/Segmented'
import SectionBar, { BackLink } from '@/components/layout/SectionBar'
import { ACCOUNT_STATUS, ROLE_LABELS, ROLES } from '@/shared/constants/enums'
import { qk } from '@/shared/api/queryKeys'
import { sanitizePlainName } from '@/shared/lib/sanitizePlainName'
import { useAuth } from '@/hooks/useAuth'
import HandOverInquiriesDialog from '@/features/inquiry/components/HandOverInquiriesDialog'
import SpacesNeedingManager from '@/features/space/components/SpacesNeedingManager'
import { blockedAssignees } from '@/features/inquiry/handOver'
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
  // 답하지 않은 문의를 맡은 사람은 끄거나 내릴 수 없다. 그 문의를 넘길 사람을 고르게 한다(퇴사자 정리).
  // 서버가 알려 준 막힌 사람들 [{ userId, name, pendingCount }]. 막히지 않았으면 null.
  const [handingOver, setHandingOver] = useState(null)
  // 끄면 승인을 기다리는 자료를 맡을 관리자가 없어지는 공간들. 그 공간에 다른 관리자를 정해야 끌 수 있다.
  const [needsManager, setNeedsManager] = useState([])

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
    onMutate: () => setNeedsManager([]),
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: qk.users.all })
      toast.success('직원 정보가 저장되었습니다.')
      navigate(`/admin/users/${userId}`)
    },
    onError: (error) => {
      const people = blockedAssignees(error, [{ userId, name: userQuery.data?.name ?? '이 직원' }])
      if (people.length > 0) setHandingOver(people)
      else if (error.spacesNeedingManager?.length > 0) setNeedsManager(error.spacesNeedingManager)
      else toast.error(error.message ?? '직원 정보를 저장하지 못했습니다.')
    },
  })

  if (userQuery.isLoading) return <div className="flex justify-center py-24"><Spinner /></div>
  const employee = userQuery.data

  // 직원 정보를 받지 못했는데 빈 칸을 보이면, 그대로 저장해 이름과 역할을 지울 수 있다.
  if (!employee && userQuery.isError) {
    return (
      <section>
        <SectionBar>
          <BackLink to="/admin/users">직원</BackLink>
        </SectionBar>
        <LoadError
          error={userQuery.error}
          onRetry={userQuery.refetch}
          title="직원 정보를 불러오지 못했습니다."
          missingTitle="없거나 볼 수 없는 직원입니다."
        />
      </section>
    )
  }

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
          <Segmented
            label="계정 상태"
            options={[
              { value: ACCOUNT_STATUS.ACTIVE, label: '활성' },
              { value: ACCOUNT_STATUS.INACTIVE, label: '비활성' },
            ]}
            value={form.accountStatus}
            onChange={(accountStatus) => setForm({ ...form, accountStatus })}
            disabled={isSelf}
          />
          <p className="mt-2 text-xs text-slate-600">
            {isSelf ? '내 계정은 막을 수 없습니다.' : '비활성으로 바꾸면 바로 로그인할 수 없습니다.'}
          </p>
        </div>
        <SpacesNeedingManager spaces={needsManager} className="sm:col-span-2" />
        <div className="flex gap-2 border-t border-slate-200 pt-5 sm:col-span-2">
          <Button type="submit" loading={mutation.isPending}>
            저장
          </Button>
          <Button variant="outline" onClick={() => navigate(`/admin/users/${userId}`)}>
            취소
          </Button>
        </div>
      </form>
      {handingOver && (
        <HandOverInquiriesDialog
          people={handingOver}
          onClose={() => setHandingOver(null)}
          onDone={() => {
            setHandingOver(null)
            mutation.mutate()
          }}
        />
      )}
    </section>
  )
}

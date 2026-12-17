import { useQuery } from '@tanstack/react-query'
import { SectionTabs } from '@/components/layout/SectionBar'
import { SIGNUP_STATUS } from '@/shared/constants/enums'
import { qk } from '@/shared/api/queryKeys'
import { fetchSignupRequests, fetchUsers } from '../api'

const EMPLOYEES = { page: 1, size: 1, signupStatus: SIGNUP_STATUS.APPROVED }
const PENDING_SIGNUPS = { status: SIGNUP_STATUS.PENDING, page: 1, size: 1 }

// 직원과 가입 신청을 오가는 탭. 가입 신청은 최고관리자만 볼 수 있어 최고관리자에게만 그린다.
export default function MemberSectionTabs() {
  const employees = useQuery({ queryKey: qk.users.list(EMPLOYEES), queryFn: () => fetchUsers(EMPLOYEES) })
  const signups = useQuery({
    queryKey: qk.signupRequests.list(PENDING_SIGNUPS),
    queryFn: () => fetchSignupRequests(PENDING_SIGNUPS),
  })
  return (
    <SectionTabs
      label="직원 화면"
      tabs={[
        { to: '/admin/users', label: '직원', end: true, count: employees.data?.totalCount },
        { to: '/admin/signup-requests', label: '가입 신청', count: signups.data?.totalCount },
      ]}
    />
  )
}

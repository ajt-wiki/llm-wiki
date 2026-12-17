import { useQuery } from '@tanstack/react-query'
import { useAuth } from '@/hooks/useAuth'
import { INQUIRY_STATUS } from '@/shared/constants/enums'
import { qk } from '@/shared/api/queryKeys'
import { usePendingReviewCount } from '@/features/document/usePendingReviewCount'
import { fetchInquiries } from '@/features/inquiry/api'
import { PENDING_SIGNUPS, fetchSignupRequests } from '@/features/member/api'
import { DRAFT_SCHEDULES, useSchedules } from '@/features/schedule/useSchedules'

/**
 * 메뉴 옆에 적을, 내가 처리하기를 기다리는 일의 개수. { 메뉴 주소: 개수 }
 * 각 화면의 탭과 같은 조건으로 물어 캐시를 함께 쓰므로 숫자가 서로 다르지 않다.
 */
export function useWaitingCounts() {
  const { user, isSuperAdmin, managesAnySpace } = useAuth()
  const reviews = usePendingReviewCount()
  const drafts = useSchedules(DRAFT_SCHEDULES, { enabled: managesAnySpace })
  const inquiryParams = {
    assigneeId: isSuperAdmin ? undefined : user?.userId,
    status: INQUIRY_STATUS.PENDING,
    page: 1,
    size: 1,
  }
  const inquiries = useQuery({
    queryKey: qk.inquiries.list(inquiryParams),
    queryFn: () => fetchInquiries(inquiryParams),
    enabled: managesAnySpace,
  })
  const signups = useQuery({
    queryKey: qk.signupRequests.list(PENDING_SIGNUPS),
    queryFn: () => fetchSignupRequests(PENDING_SIGNUPS),
    enabled: isSuperAdmin,
  })
  return {
    '/admin/reviews': reviews,
    '/admin/schedules': drafts.data?.length ?? 0,
    '/admin/inquiries': inquiries.data?.totalCount ?? 0,
    '/admin/users': signups.data?.totalCount ?? 0,
  }
}

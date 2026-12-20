import { useQuery } from '@tanstack/react-query'
import { useAuth } from '@/hooks/useAuth'
import { INQUIRY_STATUS } from '@/shared/constants/enums'
import { BADGE_REFRESH, pollingQueryFn } from '@/shared/api/queryClient'
import { qk } from '@/shared/api/queryKeys'
import { fetchNotices } from '@/features/notice/api'
import { usePendingReviewCount } from '@/features/document/usePendingReviewCount'
import { fetchInquiries } from '@/features/inquiry/api'
import { PENDING_SIGNUPS, fetchSignupRequests } from '@/features/member/api'
import { DRAFT_SCHEDULES, useSchedules } from '@/features/schedule/useSchedules'

/**
 * 메뉴 옆에 적을 개수. { 메뉴 주소: 개수 }
 * 관리자에게는 처리하기를 기다리는 일, 직원에게는 기다리던 결과(문의에 온 답, 반려된 자료, 들어가기 요청의 답)다.
 * 각 화면의 탭과 같은 조건으로 물어 캐시를 함께 쓰므로 숫자가 서로 다르지 않다.
 * 켜 둔 채로도 맞도록 1분마다, 창으로 돌아올 때 다시 묻는다(BADGE_REFRESH). 다시 묻는 요청은 로그인 시간을
 * 늘리지 않아(pollingQueryFn), 켜 두기만 한 창은 정해진 시간이 지나면 로그아웃된다.
 */
export function useWaitingCounts() {
  const { user, isSuperAdmin, managesAnySpace } = useAuth()
  const reviews = usePendingReviewCount()
  const drafts = useSchedules(DRAFT_SCHEDULES, { enabled: managesAnySpace, polling: true, ...BADGE_REFRESH })
  const inquiryParams = {
    assigneeId: isSuperAdmin ? undefined : user?.userId,
    status: INQUIRY_STATUS.PENDING,
    page: 1,
    size: 1,
  }
  const inquiries = useQuery({
    queryKey: qk.inquiries.list(inquiryParams),
    queryFn: pollingQueryFn((config) => fetchInquiries(inquiryParams, config)),
    enabled: managesAnySpace,
    ...BADGE_REFRESH,
  })
  const signups = useQuery({
    queryKey: qk.signupRequests.list(PENDING_SIGNUPS),
    queryFn: pollingQueryFn((config) => fetchSignupRequests(PENDING_SIGNUPS, config)),
    enabled: isSuperAdmin,
    ...BADGE_REFRESH,
  })
  // useNotices 와 같은 조회다. 이 파일은 메뉴 숫자만 모으므로 직접 묻는다.
  const notices = useQuery({ queryKey: qk.notices, queryFn: pollingQueryFn(fetchNotices), enabled: Boolean(user), ...BADGE_REFRESH })
  return {
    '/inquiries': notices.data?.unreadAnswerCount ?? 0,
    '/my-documents': notices.data?.newRejectionCount ?? 0,
    // 승인할 들어가기 요청과 내 요청의 결과. 둘 다 「공간」에서 시작해 찾아간다.
    '/spaces': (notices.data?.pendingJoinRequestCount ?? 0) + (notices.data?.joinRequestResultCount ?? 0),
    '/admin/reviews': reviews,
    '/admin/schedules': drafts.data?.length ?? 0,
    '/admin/inquiries': inquiries.data?.totalCount ?? 0,
    '/admin/users': signups.data?.totalCount ?? 0,
  }
}

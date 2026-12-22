import { useQuery } from '@tanstack/react-query'
import { useAuth } from '@/hooks/useAuth'
import { INQUIRY_STATUS } from '@/shared/constants/enums'
import { BADGE_REFRESH, pollingQueryFn } from '@/shared/api/queryClient'
import { qk } from '@/shared/api/queryKeys'
import { loadErrorOf } from '@/shared/lib/loadError'
import { fetchNotices } from '@/features/notice/api'
import { usePendingReviews } from '@/features/document/usePendingReviewCount'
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
  const { reviews, drafts, inquiries, signups, notices } = useWaitingQueries()
  return {
    '/inquiries': notices.data?.unreadAnswerCount ?? 0,
    '/my-documents': notices.data?.newRejectionCount ?? 0,
    // 승인할 들어가기 요청과 내 요청의 결과. 둘 다 「공간」에서 시작해 찾아간다.
    '/spaces': (notices.data?.pendingJoinRequestCount ?? 0) + (notices.data?.joinRequestResultCount ?? 0),
    // 다 받지 못했으면 정확한 수처럼 보이지 않게 「+」를 붙인다.
    '/admin/reviews': reviews.more && reviews.count > 0 ? `${reviews.count}+` : (reviews.count ?? 0),
    '/admin/schedules': drafts.data?.length ?? 0,
    '/admin/inquiries': inquiries.data?.totalCount ?? 0,
    '/admin/users': signups.data?.totalCount ?? 0,
  }
}

/**
 * 홈의 「처리할 일」. 관리자가 처리하기를 기다리는 일을 종류마다 [{ key, label, count, more, to, error, refetch }]로 준다.
 * more 는 다 세지 못해 count 보다 더 있을 수 있다는 뜻이다.
 * 메뉴 숫자와 같은 조회라 숫자가 서로 다르지 않다. 아직 받지 못했으면 count 는 undefined, 받지 못했으면 error 가 있다.
 * 공간을 관리하지 않는 직원에게는 빈 목록이다.
 */
export function useWaitingWork() {
  const { isSuperAdmin, managesAnySpace } = useAuth()
  const { reviews, drafts, inquiries, signups, notices } = useWaitingQueries()
  if (!managesAnySpace) return []
  const item = (key, label, to, query, count, more = false) => ({
    key, label, to, count, more, error: loadErrorOf(query), refetch: query.refetch,
  })
  const work = [
    item('reviews', '승인을 기다리는 자료', '/admin/reviews', reviews.query, reviews.count, reviews.more),
    // 내 요청의 결과는 빼고 내가 승인할 요청만 센다.
    item('joinRequests', '들어가기 요청', '/spaces', notices, notices.data?.pendingJoinRequestCount),
    item('inquiries', '답을 기다리는 문의', '/admin/inquiries', inquiries, inquiries.data?.totalCount),
    item('schedules', '승인을 기다리는 일정', '/admin/schedules?tab=drafts', drafts, drafts.data?.length),
  ]
  if (isSuperAdmin) work.push(item('signups', '가입 신청', '/admin/signup-requests', signups, signups.data?.totalCount))
  return work
}

// 메뉴 숫자와 처리할 일이 함께 쓰는 조회. 각 화면의 탭과 같은 조건이라 캐시도 함께 쓴다.
function useWaitingQueries() {
  const { user, isSuperAdmin, managesAnySpace } = useAuth()
  const reviews = usePendingReviews()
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
  return { reviews, drafts, inquiries, signups, notices }
}

import { INQUIRY_STATUS } from '@/shared/constants/enums'

/**
 * 서버 규칙과 같다. 쓴 사람은 답을 받기 전까지 담당자를 바꾸거나 문의를 거두고,
 * 담당자와 최고관리자는 언제든 다른 담당자에게 넘긴다.
 */
export function inquiryActionsFor(inquiry, { userId, isSuperAdmin = false }) {
  const me = String(userId)
  const author = String(inquiry.author?.userId) === me
  const assignee = String(inquiry.assignee?.assigneeId) === me
  const pending = inquiry.status === INQUIRY_STATUS.PENDING
  return {
    canChangeAssignee: isSuperAdmin || assignee || (author && pending),
    canWithdraw: author && pending,
  }
}

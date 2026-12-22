import { INQUIRY_STATUS } from '@/shared/constants/enums'
import { assigneeLabel } from './assignees'

// 서버가 한 번에 주는 가장 많은 건수.
const PAGE_SIZE = 100

/** 답하지 않은 문의를 맡은 사람이라 비활성화·관리자 해제·공간 삭제가 막혔는지. */
export function isPendingAssigneeError(error) {
  return error?.code === 'INQUIRY_ASSIGNEE_HAS_PENDING'
}

/**
 * 넘겨받을 사람 고르기. 넘기는 사람은 뺀다.
 * keepOutIds 는 하려던 일 때문에 문의를 맡지 못하게 될 수 있는 사람(지우는 공간의 관리자)이다.
 * 그 사람에게 넘기면 다시 막히므로 빼되, 최고관리자는 공간이 없어도 문의를 맡으므로 남긴다.
 */
export function handOverOptions(candidates, excludedIds, keepOutIds = []) {
  return candidates
    .filter((candidate) => !excludedIds.includes(candidate.assigneeId))
    .filter((candidate) => candidate.superAdmin || !keepOutIds.includes(candidate.assigneeId))
    .map((candidate) => ({ value: candidate.assigneeId, label: assigneeLabel(candidate) }))
}

/**
 * 맡은 문의 때문에 막혔으면 문의를 넘길 사람들: [{ userId, name, pendingCount }].
 * 서버가 막힌 사람을 모두 알려 주므로 그대로 쓴다. 담당자 후보 목록은 묻는 사람이 볼 수 있는 공간만
 * 알려 주므로, 그것으로 누가 막혔는지 짐작하면 엉뚱한 사람의 문의를 넘긴다.
 * 서버가 사람을 싣지 않았으면 fallback(하려던 일의 대상)을 쓰고, 다른 까닭으로 막혔으면 [] 이다.
 */
export function blockedAssignees(error, fallback = []) {
  if (!isPendingAssigneeError(error)) return []
  const people = (error.pendingAssignees ?? []).map(({ userId, name, pendingCount }) => ({
    userId: String(userId),
    name,
    pendingCount,
  }))
  return people.length > 0 ? people : fallback
}

/**
 * fromIds 가 맡아 아직 답하지 않은 문의를 모두 toId 에게 넘기고 넘긴 건수를 돌려준다.
 * 넘긴 문의는 목록에서 빠지므로 첫 쪽을 다시 읽어 빌 때까지 되풀이한다.
 */
export async function handOverPending({ fromIds, toId, fetchPage, change }) {
  let moved = 0
  for (const fromId of fromIds) {
    let previous = []
    for (;;) {
      const { items } = await fetchPage({ assigneeId: fromId, status: INQUIRY_STATUS.PENDING, page: 1, size: PAGE_SIZE })
      if (items.length === 0) break
      // 넘긴 것이 그대로 남아 있으면 서버가 받지 않은 것이다. 같은 일을 되풀이하지 않는다.
      if (items.some((item) => previous.includes(item.inquiryId))) {
        throw new Error('문의를 넘기지 못한 것이 있습니다. 잠시 뒤 다시 해 주세요.')
      }
      for (const item of items) {
        await change(item.inquiryId, toId)
      }
      moved += items.length
      previous = items.map((item) => item.inquiryId)
    }
  }
  return moved
}

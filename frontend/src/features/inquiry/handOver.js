import { INQUIRY_STATUS } from '@/shared/constants/enums'
import { assigneeLabel } from './assignees'

// 서버가 한 번에 주는 가장 많은 건수.
const PAGE_SIZE = 100

/** 답하지 않은 문의를 맡은 사람이라 비활성화·관리자 해제·공간 삭제가 막혔는지. */
export function isPendingAssigneeError(error) {
  return error?.code === 'INQUIRY_ASSIGNEE_HAS_PENDING'
}

/** 넘겨받을 사람 고르기. 넘기는 사람은 뺀다. */
export function handOverOptions(candidates, excludedIds) {
  return candidates
    .filter((candidate) => !excludedIds.includes(candidate.assigneeId))
    .map((candidate) => ({ value: candidate.assigneeId, label: assigneeLabel(candidate) }))
}

/**
 * 공간을 지우면 맡을 공간이 하나도 남지 않는 관리자. 최고관리자는 공간이 없어도 문의를 맡는다.
 * 이 사람들이 답하지 않은 문의를 맡고 있으면 공간을 지울 수 없다.
 */
export function managersLeftWithoutDuty(candidates, scopeKey) {
  return candidates
    .filter((candidate) => !candidate.superAdmin)
    .filter((candidate) => {
      const spaces = (candidate.managedSpaces ?? []).map((space) => space.scopeKey)
      return spaces.includes(scopeKey) && spaces.every((key) => key === scopeKey)
    })
    .map((candidate) => ({ userId: candidate.assigneeId, name: candidate.name }))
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

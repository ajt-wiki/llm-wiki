import { DOCUMENT_APPROVAL } from '@/shared/constants/enums'
import { useAuth } from '@/hooks/useAuth'
import { BADGE_REFRESH } from '@/shared/api/queryClient'
import { useDocuments } from './queries'

// 자료 승인 화면(DocumentReviewPage)과 같은 조회라 캐시를 함께 쓴다.
export const PENDING_REVIEWS = { approvalStatus: DOCUMENT_APPROVAL.PENDING, size: 100, sort: 'createdAt,asc' }

/**
 * 내가 승인할 수 있는 자료가 몇 개 기다리는지와 그 조회. 아직 받지 못했으면 count 는 undefined 다.
 * 한 번에 100건만 받으므로, 서버에 더 있으면 more 가 true 다. 이때 count 는 받은 것 가운데 승인할 수 있는 수라
 * 「적어도 이만큼」이다. 서버의 전체 수에는 내가 올린 승인 전 자료처럼 내가 승인하지 못하는 것도 섞여 그대로 쓰지 않는다.
 * 관리하는 공간이 없으면 묻지 않는다.
 */
export function usePendingReviews() {
  const { managesAnySpace, canManageSpace } = useAuth()
  const query = useDocuments(PENDING_REVIEWS, { enabled: managesAnySpace, polling: true, ...BADGE_REFRESH })
  const count = query.data && query.data.items.filter((document) => canManageSpace(document.scopeKey)).length
  const more = Boolean(query.data && query.data.totalCount > query.data.items.length)
  return { query, count, more }
}

/** 내가 승인할 수 있는 자료가 몇 개 기다리는지. 관리하는 공간이 없으면 묻지 않고 0이다. */
export function usePendingReviewCount() {
  return usePendingReviews().count ?? 0
}

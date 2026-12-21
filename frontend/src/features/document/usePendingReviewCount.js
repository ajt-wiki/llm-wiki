import { DOCUMENT_APPROVAL } from '@/shared/constants/enums'
import { useAuth } from '@/hooks/useAuth'
import { BADGE_REFRESH } from '@/shared/api/queryClient'
import { useDocuments } from './queries'

// 자료 승인 화면(DocumentReviewPage)과 같은 조회라 캐시를 함께 쓴다.
export const PENDING_REVIEWS = { approvalStatus: DOCUMENT_APPROVAL.PENDING, size: 100, sort: 'createdAt,asc' }

/**
 * 내가 승인할 수 있는 자료가 몇 개 기다리는지와 그 조회. 아직 받지 못했으면 count 는 undefined 다.
 * 관리하는 공간이 없으면 묻지 않는다.
 */
export function usePendingReviews() {
  const { managesAnySpace, canManageSpace } = useAuth()
  const query = useDocuments(PENDING_REVIEWS, { enabled: managesAnySpace, polling: true, ...BADGE_REFRESH })
  const count = query.data && query.data.items.filter((document) => canManageSpace(document.scopeKey)).length
  return { query, count }
}

/** 내가 승인할 수 있는 자료가 몇 개 기다리는지. 관리하는 공간이 없으면 묻지 않고 0이다. */
export function usePendingReviewCount() {
  return usePendingReviews().count ?? 0
}

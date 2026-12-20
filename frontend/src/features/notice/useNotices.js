import { useEffect } from 'react'
import { useQuery, useQueryClient } from '@tanstack/react-query'
import { useAuth } from '@/hooks/useAuth'
import { BADGE_REFRESH, pollingQueryFn } from '@/shared/api/queryClient'
import { qk } from '@/shared/api/queryKeys'
import { fetchNotices, markRejectionsSeen } from './api'

/** 직원이 기다리는 결과: 문의에 온 답, 반려된 내 자료. 메뉴 숫자로 쓴다. */
export function useNotices() {
  const { user } = useAuth()
  return useQuery({ queryKey: qk.notices, queryFn: pollingQueryFn(fetchNotices), enabled: Boolean(user), ...BADGE_REFRESH })
}

/** 「내 자료」를 열면 반려 알림을 지운다. 새 반려가 있을 때만 서버에 적는다. */
export function useSeeRejections() {
  const queryClient = useQueryClient()
  const { data } = useNotices()
  const unseen = data?.newRejectionCount ?? 0
  useEffect(() => {
    if (unseen === 0) return
    markRejectionsSeen()
      .then(() => queryClient.invalidateQueries({ queryKey: qk.notices }))
      .catch(() => {})
  }, [unseen, queryClient])
}

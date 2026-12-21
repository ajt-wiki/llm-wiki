import { useEffect } from 'react'
import { useQuery, useQueryClient } from '@tanstack/react-query'
import { useAuth } from '@/hooks/useAuth'
import { BADGE_REFRESH, pollingQueryFn } from '@/shared/api/queryClient'
import { qk } from '@/shared/api/queryKeys'
import { fetchNotices, markJoinRequestResultsSeen, markRejectionsSeen } from './api'

/** 직원이 기다리는 결과: 문의에 온 답, 반려된 내 자료, 들어가기 요청. 메뉴 숫자로 쓴다. */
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

/**
 * 「공간 찾기」에서 들어가기 요청의 결과를 본 것으로 적는다. 보고 있는 줄이 사라지지 않게 적은 뒤 목록은 다시 읽지 않는다.
 *
 * 숨긴 공간의 결과는 아직 보지 않았을 때만 목록에 나온다. 그래서 결과를 안 뒤에 받은 목록({@code list}, 공간 찾기의
 * 조회)이 화면에 나온 다음에만 적는다. 목록을 받는 중이거나 받지 못했으면 기다리고, 결과보다 먼저 받은 목록이면 다시 받는다.
 */
export function useSeeJoinRequestResults(list) {
  const queryClient = useQueryClient()
  const { data, dataUpdatedAt: noticesAt } = useNotices()
  const unseen = data?.joinRequestResultCount ?? 0
  const step = joinResultsStep({ unseen, noticesAt, list })
  useEffect(() => {
    if (step === 'refresh') {
      queryClient.invalidateQueries({ queryKey: qk.spaces.directory })
      return
    }
    if (step !== 'mark') return
    markJoinRequestResultsSeen()
      .then(() => queryClient.invalidateQueries({ queryKey: qk.notices }))
      .catch(() => {})
  }, [step, noticesAt, queryClient])
}

/** 'wait': 아직 적지 않음, 'refresh': 결과를 담은 목록부터 받음, 'mark': 본 것으로 적음 */
export function joinResultsStep({ unseen, noticesAt, list }) {
  if (unseen === 0 || !list?.isSuccess || list.isFetching) return 'wait'
  return list.dataUpdatedAt < noticesAt ? 'refresh' : 'mark'
}

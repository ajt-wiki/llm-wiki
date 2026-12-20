import { useEffect } from 'react'
import { useMutation, useQueries, useQuery, useQueryClient } from '@tanstack/react-query'
import { qk } from '@/shared/api/queryKeys'
import { pollingQueryFn } from '@/shared/api/queryClient'
import { isMissing, loadErrorOf } from '@/shared/lib/loadError'
import { invalidateAfterAiJob, LIVE_QUERY_OPTIONS } from '../queries'
import { fetchAiJob, cancelAiJob } from '../api'

const POLL_INTERVAL_MS = 2000
const TERMINAL_STATUSES = new Set(['completed', 'failed', 'cancelled'])
const TERMINAL_DOCUMENT_STATUSES = new Set(['completed', 'failed', 'cancelled'])

function isSettled(job) {
  return Boolean(
    job &&
      TERMINAL_STATUSES.has(job.status) &&
      (job.documentResults ?? []).every((result) => TERMINAL_DOCUMENT_STATUSES.has(result.status)),
  )
}

// 전역 쿼리 기본값은 탭 복귀 갱신이 꺼져 있다. 진행 모달은 백그라운드에서도
// 종료 상태를 받아야 하므로 단건·다중 작업이 같은 실시간 정책을 쓴다.
export function createAiJobPollingQuery(jobId) {
  return {
    queryKey: qk.aiJobs.detail(jobId),
    // 진행 확인은 저절로 다시 묻는 것이라 로그인 시간을 늘리지 않는다.
    queryFn: pollingQueryFn((config) => fetchAiJob(jobId, config)),
    // 없거나 볼 수 없는 작업은 다시 물어도 같다. 잠깐 실패한 것은 계속 물어 되살아나면 바로 보인다.
    refetchInterval: (query) => {
      return isSettled(query.state.data) || isMissing(query.state.error) ? false : POLL_INTERVAL_MS
    },
    // 단건·다중 진행 화면 모두 탭을 떠나 있어도 최신 종료 상태를 받는다.
    ...LIVE_QUERY_OPTIONS,
  }
}

// 폴링하던 작업이 끝나는 순간 문서·위키 캐시를 걷어낸다.
// 이게 없으면 「갱신된 위키 보기」로 넘어간 화면이 편집 전 위키를 그대로 보여준다 —
// 위키 화면은 작업을 지켜보지 않으므로 스스로 다시 읽을 계기가 없다.
// 인자는 끝난 작업(들)을 가리키는 문자열 키. 작업이 바뀌면 키도 바뀌어 다시 무효화된다.
function useInvalidateOnFinish(finishedKey) {
  const queryClient = useQueryClient()
  useEffect(() => {
    if (finishedKey) invalidateAfterAiJob(queryClient)
  }, [finishedKey, queryClient])
}

// jobId가 있는 동안 GET /ai-jobs/:jobId 를 2초 간격으로 폴링하고,
// 작업이 종료 상태(completed/failed/cancelled)에 도달하면 자동으로 멈춘다.
export function useAiJobPolling(jobId) {
  const queryClient = useQueryClient()

  const query = useQuery({
    ...createAiJobPollingQuery(jobId),
    enabled: Boolean(jobId),
  })

  const cancelMutation = useMutation({
    mutationFn: () => cancelAiJob(jobId),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: qk.aiJobs.detail(jobId) })
    },
  })

  const job = query.data ?? null
  const isFinished = isSettled(job)
  useInvalidateOnFinish(isFinished ? String(jobId) : null)
  const documentResults = [...(job?.documentResults ?? [])].sort((a, b) => a.order - b.order)

  const progress = documentResults.reduce(
    (acc, result) => {
      acc.total += 1
      if (result.status === 'completed') acc.completed += 1
      else if (result.status === 'failed') acc.failed += 1
      else if (result.status === 'cancelled') acc.cancelled += 1
      else acc.processing += 1
      return acc
    },
    { total: 0, completed: 0, failed: 0, cancelled: 0, processing: 0 },
  )

  return {
    job,
    isPolling: Boolean(jobId) && !isFinished,
    isFinished,
    documentResults,
    progress,
    cancel: cancelMutation.mutate,
    // 받아 둔 작업이 없을 때만 실패를 알린다. 받아 둔 것이 있으면 그것을 계속 보인다.
    error: loadErrorOf(query),
    refetch: query.refetch,
  }
}

// 여러 job을 동시에 폴링하고 진행 상황을 하나로 합친다.
// 업로드가 공개 범위별로 여러 작업으로 쪼개져도 한 화면에서 전체 진행을 보여주기 위한 것이다.
// 모든 job이 종료 상태에 도달하면 isFinished가 true가 된다.
export function useAiJobsPolling(jobIds) {
  const ids = jobIds ?? []

  const results = useQueries({
    queries: ids.map(createAiJobPollingQuery),
  })

  const jobs = results.map((result) => result.data).filter(Boolean)
  const allLoaded = ids.length > 0 && jobs.length === ids.length
  const isFinished = allLoaded && jobs.every(isSettled)
  useInvalidateOnFinish(isFinished ? ids.join(',') : null)

  const documentResults = jobs
    .flatMap((job) => job.documentResults ?? [])
    .sort((a, b) => a.order - b.order)

  const progress = documentResults.reduce(
    (acc, result) => {
      acc.total += 1
      if (result.status === 'completed') acc.completed += 1
      else if (result.status === 'failed') acc.failed += 1
      else if (result.status === 'cancelled') acc.cancelled += 1
      else acc.processing += 1
      return acc
    },
    { total: 0, completed: 0, failed: 0, cancelled: 0, processing: 0 },
  )

  // 받아 둔 것이 없는 작업이 실패하면 알린다. 잠깐 실패한 것은 계속 물어 되살아나면 사라진다.
  const failed = results.find((result) => result.isError && result.data === undefined)
  const refetch = () => Promise.all(results.map((result) => result.refetch()))

  return { jobs, isFinished, documentResults, progress, error: failed?.error ?? null, refetch }
}

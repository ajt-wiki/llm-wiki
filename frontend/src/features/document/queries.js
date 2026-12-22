import { useEffect, useRef } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { qk } from '@/shared/api/queryKeys'
import { pollingQueryFn } from '@/shared/api/queryClient'
import {
  uploadDocuments,
  uploadScheduleSource,
  fetchDocuments,
  fetchDocument,
  updateDocument,
  replaceDocumentFile,
  fetchDocumentVersions,
  restoreDocumentVersion,
  changeKeepAllVersions,
  fetchVersionRetention,
  fetchVersionRetentionPreview,
  changeVersionRetention,
  fetchSimilarDocuments,
  mergeDocumentAsVersion,
  approveDocument,
  rejectDocument,
  deleteDocument,
  eraseDeletedDocument,
  fetchDeletedDocuments,
  restoreDeletedDocument,
  retryDocument,
  fetchDocumentCategories,
  createDocumentCategory,
  updateDocumentCategory,
  deleteDocumentCategory,
  fetchAiJob,
  fetchAiJobs,
  startAiJob,
  cancelAiJob,
  createAiJob,
} from './api'
import { trackAiJobsFromResponse } from './aiJobNotifications'
import { approveEach, needsOneByOne } from './bulkApprove'

// AI 작업이 끝나면 그 작업이 바꿔놓은 캐시를 모두 무효화한다.
//
// 위키 화면(features/wiki)은 작업을 폴링하지 않으므로, 작업을 지켜보는 쪽에서 위키 캐시를
// 걷어내지 않으면 편집이 끝난 위키가 새로고침 전까지 옛 내용으로 남는다 — spaces·categories는
// `wikis` 접두 밖이라 따로 지운다(카테고리가 새로 생기거나 비는 경우가 있다).
export function invalidateAfterAiJob(queryClient) {
  queryClient.invalidateQueries({ queryKey: qk.documents.all })
  queryClient.invalidateQueries({ queryKey: qk.wikis.all })
  queryClient.invalidateQueries({ queryKey: qk.wikis.spaces })
  queryClient.invalidateQueries({ queryKey: qk.wikis.categoriesAll })
}

const READING_STATUSES = new Set(['parsing', 'processing'])
const READING_POLL_MS = 5000

// 목록에 AI가 읽는 중인 자료가 있으면 5초마다 다시 읽고, 없으면 멈춘다.
// 다시 읽지 않으면 다 읽은 뒤에도 새로고침 전까지 「AI가 읽는 중」으로 남는다.
export function pollWhileReading(data) {
  return data?.items?.some((item) => READING_STATUSES.has(item.status)) ? READING_POLL_MS : false
}

// polling: 저절로 다시 묻는 조회(메뉴 숫자)면 true. 다시 묻는 요청이 로그인을 늘리지 않게 한다.
/** @param {{enabled?: boolean, polling?: boolean, followReading?: boolean}} options followReading: AI가 읽는 동안 저절로 새로 읽는다 */
export function useDocuments(filters, { enabled = true, polling = false, followReading = false, ...options } = {}) {
  return useQuery({
    queryKey: qk.documents.list(filters),
    // 「내 자료」를 5초마다 다시 읽는 것도 저절로 묻는 조회라 로그인을 늘리지 않는다.
    queryFn:
      polling || followReading
        ? pollingQueryFn((config) => fetchDocuments(filters, config))
        : () => fetchDocuments(filters),
    enabled,
    refetchInterval: followReading ? (query) => pollWhileReading(query.state.data) : false,
    ...options,
  })
}

export function useDocument(documentId) {
  return useQuery({
    queryKey: qk.documents.detail(documentId),
    queryFn: () => fetchDocument(documentId),
    enabled: Boolean(documentId),
  })
}

export function useUploadDocuments() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: uploadDocuments,
    // 공간 관리자가 공간을 정해 올리면 AI가 바로 읽는다(jobId). 다 읽으면 알림을 띄우도록 지켜본다.
    onSuccess: (response) => {
      trackAiJobsFromResponse(response)
      queryClient.invalidateQueries({ queryKey: qk.documents.all })
      if (response?.jobId) queryClient.invalidateQueries({ queryKey: qk.aiJobs.all })
    },
  })
}

export function useUploadScheduleSource() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: uploadScheduleSource,
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: qk.schedules.all })
    },
  })
}

// 공간·카테고리 변경. 응답에 재처리 jobId가 포함되므로 aiJobs 캐시도 함께 무효화한다.
export function useUpdateDocument(documentId) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (payload) => updateDocument(documentId, payload),
    onSuccess: (response) => {
      trackAiJobsFromResponse(response)
      // PATCH 응답에는 수정된 문서 정보가 함께 오므로 목록에 즉시 반영한다.
      // invalidateQueries의 재조회만 기다리면 드롭다운 라벨이 한동안 이전 값으로 남는다.
      const updatedDocument = response?.document
      if (updatedDocument?.documentId) {
        queryClient.setQueriesData({ queryKey: qk.documents.all }, (current) => {
          if (!current?.items) return current
          return {
            ...current,
            items: current.items.map((item) =>
              item.documentId === updatedDocument.documentId ? { ...item, ...updatedDocument } : item,
            ),
          }
        })
        queryClient.setQueryData(qk.documents.detail(updatedDocument.documentId), updatedDocument)
      }
      queryClient.invalidateQueries({ queryKey: qk.documents.all })
      queryClient.invalidateQueries({ queryKey: qk.aiJobs.all })
    },
  })
}

export function useReplaceDocumentFile(documentId) {
  const queryClient = useQueryClient()
  return useMutation({
    // payload: { file, onUploadProgress } — 진행률은 axios 업로드 이벤트를 그대로 넘긴다.
    mutationFn: ({ file, onUploadProgress }) =>
      replaceDocumentFile(documentId, file, { onUploadProgress }),
    onSuccess: (response) => {
      trackAiJobsFromResponse(response)
      queryClient.invalidateQueries({ queryKey: qk.documents.all })
      queryClient.invalidateQueries({ queryKey: qk.aiJobs.all })
    },
  })
}

export function useDocumentVersions(documentId) {
  return useQuery({
    queryKey: qk.documents.versions(documentId),
    queryFn: () => fetchDocumentVersions(documentId),
    enabled: Boolean(documentId),
  })
}

export function useRestoreDocumentVersion(documentId) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (versionNo) => restoreDocumentVersion(documentId, versionNo),
    onSuccess: (response) => {
      trackAiJobsFromResponse(response)
      queryClient.invalidateQueries({ queryKey: qk.documents.all })
      queryClient.invalidateQueries({ queryKey: qk.aiJobs.all })
    },
  })
}

export function useChangeKeepAllVersions(documentId) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (keepAll) => changeKeepAllVersions(documentId, keepAll),
    onSettled: () => {
      queryClient.invalidateQueries({ queryKey: qk.documents.versions(documentId) })
      queryClient.invalidateQueries({ queryKey: qk.activityLogs.all })
    },
  })
}

export function useVersionRetention() {
  return useQuery({ queryKey: qk.versionRetention.current, queryFn: fetchVersionRetention, staleTime: 0 })
}

// 지운 파일은 되살릴 수 없다. 예전에 계산한 값을 보여 주지 않게 캐시를 쓰지 않는다.
export function useVersionRetentionPreview(keepCount) {
  return useQuery({
    queryKey: qk.versionRetention.preview(keepCount),
    queryFn: () => fetchVersionRetentionPreview(keepCount),
    enabled: keepCount != null,
    staleTime: 0,
    gcTime: 0,
  })
}

export function useChangeVersionRetention() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: changeVersionRetention,
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: qk.versionRetention.all })
      queryClient.invalidateQueries({ queryKey: qk.documents.all })
      queryClient.invalidateQueries({ queryKey: qk.activityLogs.all })
    },
  })
}

// 공간이 정해져야 어느 자료와 견줄지 알 수 있다. 공간을 고르기 전에는 묻지 않는다.
export function useSimilarDocuments(documentId, scopeKey, { enabled = true } = {}) {
  return useQuery({
    queryKey: qk.documents.similar(documentId, scopeKey),
    queryFn: () => fetchSimilarDocuments(documentId, scopeKey),
    enabled: enabled && Boolean(documentId && scopeKey),
    // 아직 만들어지지 않은 공간이면 404다. 비슷한 자료가 없는 것과 같다.
    retry: false,
  })
}

// 확정된 문서로 AI 작업을 만들고 바로 시작한다(S15P11B106-276).
// 작업이 문서 상태를 바꾸므로 문서 목록도 함께 무효화한다 — 대기 목록에서 빠져야 한다.
export function useCreateAiJob() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: createAiJob,
    onSuccess: (response) => {
      trackAiJobsFromResponse(response)
      queryClient.invalidateQueries({ queryKey: qk.documents.all })
      queryClient.invalidateQueries({ queryKey: qk.aiJobs.all })
    },
  })
}

// 승인·반려 뒤에 다시 읽을 것. 승인 대기 목록은 메뉴 숫자·홈 「처리할 일」과 같은 조회라 함께 줄어든다.
export function invalidateAfterReview(queryClient) {
  queryClient.invalidateQueries({ queryKey: qk.documents.all })
  queryClient.invalidateQueries({ queryKey: qk.aiJobs.all })
  queryClient.invalidateQueries({ queryKey: qk.activityLogs.all })
}

// 승인·합치기·반려. 그사이 파일이 바뀌었거나 다른 관리자가 먼저 처리했으면 서버가 거절한다.
// 어느 쪽이든 화면의 자료가 옛것이라는 뜻이므로 실패해도 다시 읽는다.
function useReviewMutation(mutationFn) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn,
    onSuccess: (response) => trackAiJobsFromResponse(response),
    onSettled: () => invalidateAfterReview(queryClient),
  })
}

export const useApproveDocument = () =>
  useReviewMutation(({ documentId, contentHash }) => approveDocument(documentId, contentHash))
export const useMergeDocumentAsVersion = () => useReviewMutation(mergeDocumentAsVersion)
export const useRejectDocument = () =>
  useReviewMutation(({ documentId, reason }) => rejectDocument(documentId, reason))

// 고른 여러 자료를 승인한다. 하나씩 승인할 때처럼 비슷한 자료를 먼저 찾아, 이미 있는 자료의 새 버전인지
// 사람이 정해야 하는 자료는 승인하지 않고 held 로 남긴다.
export function approveCheckingSimilar(documents, { approve = approveDocument, findSimilar = fetchSimilarDocuments } = {}) {
  return approveEach(documents, approve, async (document) =>
    needsOneByOne(await findSimilar(document.documentId, document.scopeKey)),
  )
}

// 자료 승인 화면에서 고른 여러 자료를 승인한다. 일부만 실패해도 결과로 돌려주고, 승인한 것은 AI 작업을 지켜본다.
export function useApproveDocuments() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (documents) => approveCheckingSimilar(documents),
    onSuccess: (result) => result.responses.forEach(trackAiJobsFromResponse),
    onSettled: () => invalidateAfterReview(queryClient),
  })
}

export function useDeleteDocument() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: deleteDocument,
    onSuccess: (response) => {
      trackAiJobsFromResponse(response)
      queryClient.invalidateQueries({ queryKey: qk.documents.all })
      // 삭제는 위키를 걷어내는 재처리 작업(jobId)을 새로 만든다. 이걸 무효화하지 않으면
      // 요약 목록이 삭제 전 캐시(전부 종료 상태 → 폴링도 꺼짐)를 그대로 그려서,
      // 방금 시작된 「진행 중인 AI 작업 1건」이 새로고침해야 보인다.
      queryClient.invalidateQueries({ queryKey: qk.aiJobs.all })
    },
  })
}

// 「지운 자료」 목록.
export function useDeletedDocuments() {
  return useQuery({ queryKey: qk.documents.deleted, queryFn: fetchDeletedDocuments })
}

// 되살리면 AI 가 다시 읽는다. 목록과 AI 작업을 함께 새로 읽는다.
export function useRestoreDeletedDocument() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: restoreDeletedDocument,
    onSuccess: (response) => {
      trackAiJobsFromResponse(response)
      queryClient.invalidateQueries({ queryKey: qk.documents.all })
      queryClient.invalidateQueries({ queryKey: qk.aiJobs.all })
    },
  })
}

export function useEraseDeletedDocument() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: eraseDeletedDocument,
    onSuccess: () => queryClient.invalidateQueries({ queryKey: qk.documents.deleted }),
  })
}

export function useRetryDocument() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: retryDocument,
    onSuccess: (response, documentId) => {
      trackAiJobsFromResponse(response)
      queryClient.invalidateQueries({ queryKey: qk.documents.detail(documentId) })
      queryClient.invalidateQueries({ queryKey: qk.documents.all })
      queryClient.invalidateQueries({ queryKey: qk.aiJobs.all })
    },
  })
}

export function useDocumentCategories(scopeKey) {
  return useQuery({
    queryKey: qk.documentCategories.list(scopeKey),
    queryFn: () => fetchDocumentCategories(scopeKey),
    enabled: Boolean(scopeKey),
  })
}

// 카테고리 관리 화면용 전체 목록입니다(S15P11B106-290).
// scopeKey 없이 요청하면 백엔드가 볼 수 있는 모든 공간의 카테고리를 반환한다.
export function useAllDocumentCategories() {
  return useQuery({
    queryKey: qk.documentCategories.list(null),
    queryFn: () => fetchDocumentCategories(),
  })
}

/** 카테고리 이름을 바꾸거나 지운 뒤 부른다. 자료·위키 목록도 그 이름을 함께 보여 준다. */
export function invalidateAfterCategoryChange(queryClient) {
  queryClient.invalidateQueries({ queryKey: qk.documentCategories.all })
  invalidateAfterAiJob(queryClient)
}

// 카테고리 생성/수정/삭제 후에는 카테고리 관련 모든 목록을 무효화한다(S15P11B106-290).
//   예전에는 'ALL' 캐시에 setQueryData로 직접 끼워넣어 실제 서버와 어긋났고, 삭제 후 재조회에서
//   공간 카테고리가 통째로 사라지는(증발) 문제가 있었다. 이제 전체 조회 API가 있어 무효화만 하면 된다.
export function useCreateDocumentCategory() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: createDocumentCategory,
    onSuccess: () => queryClient.invalidateQueries({ queryKey: qk.documentCategories.all }),
  })
}

export function useUpdateDocumentCategory() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: ({ categoryId, ...payload }) => updateDocumentCategory(categoryId, payload),
    onSuccess: () => invalidateAfterCategoryChange(queryClient),
  })
}

export function useDeleteDocumentCategory() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: deleteDocumentCategory,
    onSuccess: () => invalidateAfterCategoryChange(queryClient),
  })
}

// 작업 이력 목록. 요약 목록 화면이 회차별 묶음으로 그린다.
//
// 아직 끝나지 않은 작업이 목록에 있으면 5초마다 다시 읽는다 — 그 화면이 진행 중인 작업도
// 보여주므로(S15P11B106-200) 갱신이 없으면 끝난 작업이 계속 "처리 중"으로 남는다.
// 전부 종료됐으면 멈춘다. 단건 폴링(useAiJobPolling, 2초)보다 느슨하게 둔 것은 이 목록이
// 문서 상세까지 함께 당기기 때문이다.
const RUNNING_JOB_POLL_MS = 5000
const TERMINAL_JOB_STATUSES = new Set(['completed', 'failed', 'cancelled'])
// 문서 결과의 종료 상태. 작업 상태와 값이 겹치지만 다른 축이라 따로 둔다 —
// 문서는 uploaded·parsing·processing 을 더 거친다(status.js).
const TERMINAL_DOCUMENT_STATUSES = new Set(['completed', 'failed', 'cancelled'])

// 작업이 끝나도 그 문서들이 아직 종료 상태가 아니면 계속 읽는다 (S15P11B106-244).
//
// 화면이 그리는 배지는 작업 상태가 아니라 **문서 상태**다(`AiJobSummaryListPage` 의
// `result.status`, 백엔드가 `document.status()` 로 만든다). 작업이 종료로 바뀌는 시점과
// 문서가 완료로 바뀌는 시점 사이에 틈이 있어서, 작업 상태만 보고 끊으면 그 틈에 받은
// 응답이 그대로 굳는다 — 끝난 작업이 「처리 중」으로 남아 새로고침해야 바뀌었다.
export function hasUnsettledWork(items) {
  return items.some(
    (job) =>
      !TERMINAL_JOB_STATUSES.has(job.status) ||
      (job.documentResults ?? []).some(
        (result) => !TERMINAL_DOCUMENT_STATUSES.has(result.status),
      ),
  )
}

// 폴링하는 화면이 「지금 상태」를 보여주려면 전역 기본값 세 가지를 되돌려야 한다.
// 기본값은 관리 화면 일반을 위한 것이고(30초 캐시·포커스 재요청 없음), 진행 중인 작업을
// 지켜보는 화면에는 맞지 않는다 — 작업이 몇 분씩 걸려 사용자가 탭을 떠나 있기 때문이다.
//
//  - refetchIntervalInBackground: 탭이 뒤로 가면 react-query 가 폴링을 멈춘다. 그동안
//    작업이 끝나도 화면은 떠날 때 모습 그대로다.
//  - refetchOnWindowFocus: 돌아온 순간 바로 맞춘다. 없으면 다음 폴링까지 옛 화면을 본다.
//  - staleTime 0: 다른 화면에 갔다가 30초 안에 돌아오면 기본값은 캐시를 그대로 믿어
//    다시 읽지 않는다. 그 사이에 끝난 작업이 「처리 중」으로 남는다.
export const LIVE_QUERY_OPTIONS = {
  refetchIntervalInBackground: true,
  refetchOnWindowFocus: true,
  staleTime: 0,
}

export function useAiJobs(filters = {}) {
  const queryClient = useQueryClient()
  const query = useQuery({
    queryKey: qk.aiJobs.list(filters),
    queryFn: pollingQueryFn((config) => fetchAiJobs(filters, config)),
    refetchInterval: (query) =>
      hasUnsettledWork(query.state.data?.items ?? []) ? RUNNING_JOB_POLL_MS : false,
    ...LIVE_QUERY_OPTIONS,
  })

  // 진행 중이던 작업이 전부 끝난 순간 한 번, 그 작업이 바꿔놓은 문서·위키 캐시를 걷어낸다.
  const unsettled = hasUnsettledWork(query.data?.items ?? [])
  const wasUnsettled = useRef(false)
  useEffect(() => {
    if (wasUnsettled.current && !unsettled) invalidateAfterAiJob(queryClient)
    wasUnsettled.current = unsettled
  }, [unsettled, queryClient])

  return query
}

// 단발 조회. 2초 폴링이 필요한 화면은 hooks/useAiJobPolling을 사용한다.
export function useAiJob(jobId) {
  return useQuery({
    queryKey: qk.aiJobs.detail(jobId),
    queryFn: () => fetchAiJob(jobId),
    enabled: Boolean(jobId),
  })
}

// 대기 화면의 "AI 작업 시작". 이 호출 전까지 백엔드는 파싱을 시작하지 않는다.
export function useStartAiJob() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: startAiJob,
    onSuccess: (response, jobId) => {
      trackAiJobsFromResponse(response)
      queryClient.invalidateQueries({ queryKey: qk.aiJobs.detail(jobId) })
      queryClient.invalidateQueries({ queryKey: qk.aiJobs.all })
    },
  })
}

export function useCancelAiJob() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: cancelAiJob,
    onSuccess: (_data, jobId) => {
      queryClient.invalidateQueries({ queryKey: qk.aiJobs.detail(jobId) })
    },
  })
}

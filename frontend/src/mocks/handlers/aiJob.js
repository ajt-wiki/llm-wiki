import { http, HttpResponse } from 'msw'
import { aiJobs, canManageSpace, findAiJobById, findDocumentById, issueJobId, session } from '../db'
import { documentBusyError, mockError } from '../errors'

function errorBody(status, code, message, path, fieldErrors = []) {
  return { timestamp: new Date().toISOString(), status, error: code, code, message, path, fieldErrors }
}

const TERMINAL_JOB_STATUSES = new Set(['completed', 'failed', 'cancelled'])
const TERMINAL_DOC_STATUSES = new Set(['completed', 'failed', 'cancelled'])
const STAGE_SEQUENCE = ['parsing', 'wiki_transform', 'wiki_applied']

// 폴링 요청을 받을 때마다 작업을 한 단계씩 진행시켜 최종 completed 까지 도달하게 하는 목 동작.
// 문서는 documentResults 배열 순서(=업로드 순서)대로 한 건씩만 진행한다(FR-AI-003).
function advanceJob(job) {
  // 실제 서버는 작업자가 대기 작업을 알아서 집는다. 목에는 작업자가 없어 시작 API 가 그 일을 대신한다.
  if (job.status !== 'processing') return

  const current = job.documentResults.find((r) => !TERMINAL_DOC_STATUSES.has(r.status))
  if (!current) {
    job.status = 'completed'
    job.finishedAt = new Date().toISOString()
    return
  }

  const stageIndex = STAGE_SEQUENCE.indexOf(current.currentStage)
  const nextStageIndex = stageIndex + 1

  // 다른 공간으로 옮겨 간 자료를 옛 공간에서 빼는 작업은 자료의 상태를 건드리지 않는다(서버와 같다).
  const doc = findDocumentById(current.documentId)
  const ownsDocument = doc && doc.scopeKey === job.scopeKey

  if (nextStageIndex >= STAGE_SEQUENCE.length) {
    current.status = 'completed'
    current.summary = `${current.documentId}번 문서를 근거로 Wiki를 반영했습니다.`
    if (ownsDocument) doc.status = 'completed'
    // 옛 공간에서 빼기를 마쳤거나, 되돌려 옮긴 공간에 남은 옛 본문을 바꿨다. 그때에야 표시가 풀린다.
    if (doc && doc.pendingRemovalScopeKey === job.scopeKey) doc.pendingRemovalScopeKey = null

    const remaining = job.documentResults.some((r) => !TERMINAL_DOC_STATUSES.has(r.status))
    if (!remaining) {
      job.status = 'completed'
      job.finishedAt = new Date().toISOString()
    }
    return
  }

  current.currentStage = STAGE_SEQUENCE[nextStageIndex]
  current.status = nextStageIndex === 0 ? 'parsing' : 'processing'
  if (ownsDocument) doc.status = current.status
}

export const aiJobHandlers = [
  // 작업 이력 목록(최신순). 요약 목록 화면이 회차별 묶음으로 그린다.
  // 목록은 작업을 전진시키지 않는다 — 폴링은 단건 조회가 맡는다.
  http.get('/api/v1/ai-jobs', ({ request }) => {
    const url = new URL(request.url)
    const page = Number(url.searchParams.get('page') ?? 1)
    const size = Number(url.searchParams.get('size') ?? 20)
    const sorted = aiJobs.filter((job) => canManageSpace(job.scopeKey)).sort(
      (left, right) => new Date(right.createdAt ?? 0) - new Date(left.createdAt ?? 0),
    )
    const start = (page - 1) * size
    return HttpResponse.json({
      items: sorted.slice(start, start + size),
      page,
      size,
      totalCount: sorted.length,
      totalPages: Math.ceil(sorted.length / size),
    })
  }),

  http.get('/api/v1/ai-jobs/:jobId', ({ params }) => {
    const job = findAiJobById(params.jobId)
    if (!job || !canManageSpace(job.scopeKey)) {
      return HttpResponse.json(
        errorBody(404, 'AI_JOB_NOT_FOUND', 'AI 작업을 찾을 수 없습니다.', `/api/v1/ai-jobs/${params.jobId}`),
        { status: 404 },
      )
    }
    if (!TERMINAL_JOB_STATUSES.has(job.status)) {
      advanceJob(job)
    }
    return HttpResponse.json(job)
  }),

  // 공간마다 작업을 하나씩 만든다.
  http.post('/api/v1/ai-jobs', async ({ request }) => {
    // 화면은 실제 서버처럼 숫자로 보내고, 목 자료는 글자로 갖고 있다.
    const { documentIds } = await request.json()
    const docs = documentIds.map((documentId) => findDocumentById(String(documentId)))
    // 서버처럼 어느 파일이 왜 시작할 수 없는지 알린다.
    for (const doc of docs) {
      const busy = documentBusyError(doc, { withName: true })
      if (busy) return busy
      if (doc.status === 'completed') {
        return mockError(409, 'DOCUMENT_ALREADY_PROCESSED',
          `이미 위키에 반영한 자료입니다: 「${doc.originalFileName}」. 다시 시작하지 않아도 됩니다.`)
      }
      if (doc.status !== 'uploaded') {
        return mockError(409, 'DOCUMENT_ALREADY_PROCESSED',
          `AI 작업이 실패했거나 멈춘 자료입니다: 「${doc.originalFileName}」. 그 자료의 「다시 시도」를 눌러 주세요.`)
      }
    }
    const bySpace = Map.groupBy(docs, (doc) => doc.scopeKey)
    const jobs = [...bySpace].map(([scopeKey, docs]) => {
      const now = new Date().toISOString()
      const job = {
        jobId: issueJobId(),
        scopeKey,
        requesterId: session.userId,
        documentIds: docs.map((doc) => doc.documentId),
        status: 'processing',
        documentResults: docs.map((doc, index) => ({
          documentId: doc.documentId,
          originalFileName: doc.originalFileName,
          changeType: 'document_added',
          order: index + 1,
          status: doc.status,
          currentStage: null,
          summary: null,
          failureReason: null,
          affectedWikis: [],
        })),
        createdAt: now,
        startedAt: now,
        finishedAt: null,
        failureReason: null,
      }
      aiJobs.push(job)
      return { jobId: job.jobId, scopeKey, status: job.status, documentIds: job.documentIds }
    })
    return HttpResponse.json({ jobs }, { status: 202 })
  }),

  http.post('/api/v1/ai-jobs/:jobId/start', ({ params }) => {
    const job = findAiJobById(params.jobId)
    if (!job || !canManageSpace(job.scopeKey)) {
      return HttpResponse.json(
        errorBody(404, 'AI_JOB_NOT_FOUND', '존재하지 않는 작업입니다.', `/api/v1/ai-jobs/${params.jobId}/start`),
        { status: 404 },
      )
    }
    // 백엔드와 같은 규칙: 이미 처리 중이면 지금 상태를 그대로 돌려주고, 끝난 작업만 거절한다.
    if (TERMINAL_JOB_STATUSES.has(job.status)) {
      return HttpResponse.json(
        errorBody(409, 'RESOURCE_CONFLICT', '이미 종료된 작업입니다.', `/api/v1/ai-jobs/${params.jobId}/start`),
        { status: 409 },
      )
    }
    if (job.status === 'waiting') {
      job.status = 'processing'
      job.startedAt = new Date().toISOString()
    }
    return HttpResponse.json({ jobId: job.jobId, status: job.status }, { status: 202 })
  }),

  http.post('/api/v1/ai-jobs/:jobId/cancel', ({ params }) => {
    const job = findAiJobById(params.jobId)
    if (!job || !canManageSpace(job.scopeKey)) {
      return HttpResponse.json(
        errorBody(404, 'AI_JOB_NOT_FOUND', '존재하지 않는 작업입니다.', `/api/v1/ai-jobs/${params.jobId}/cancel`),
        { status: 404 },
      )
    }
    if (TERMINAL_JOB_STATUSES.has(job.status)) {
      return HttpResponse.json(
        errorBody(409, 'RESOURCE_CONFLICT', '이미 끝났거나 멈춘 작업이라 멈출 수 없습니다.', `/api/v1/ai-jobs/${params.jobId}/cancel`),
        { status: 409 },
      )
    }
    job.status = 'cancelled'
    job.finishedAt = new Date().toISOString()
    // 처리 중이던 문서는 완료된 것으로 간주하고, 아직 시작하지 않은 나머지만 cancelled로 전환한다(FR-AI-007).
    job.documentResults
      .filter((r) => !TERMINAL_DOC_STATUSES.has(r.status) && r.currentStage === null)
      .forEach((r) => {
        r.status = 'cancelled'
        const doc = findDocumentById(r.documentId)
        if (doc) doc.status = 'cancelled'
      })
    return HttpResponse.json({ jobId: job.jobId, status: job.status }, { status: 202 })
  }),
]

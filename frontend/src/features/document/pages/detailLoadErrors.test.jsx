// 자료·AI 작업 한 건을 불러오지 못하면 끝없이 돌지 않고, 다시 시도와 목록으로 가는 길을 준다.
// 없거나 볼 수 없는 것이면 다시 해도 소용없으니 그 까닭만 알린다.
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter, Route, Routes } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const { state, failed, mutation } = vi.hoisted(() => {
  const state = { error: null }
  return {
    state,
    failed: () => ({ data: undefined, isLoading: false, isError: true, error: state.error, refetch: async () => {} }),
    mutation: () => ({ mutate: () => {}, isPending: false, isSuccess: false }),
  }
})
vi.mock('@/hooks/useAuth', () => ({ useAuth: () => ({ user: { userId: '1' }, canManageSpace: () => true }) }))
vi.mock('@/components/ui/toast/useToast', () => ({ useToast: () => ({}) }))
vi.mock('../previewStorage', () => ({ readPreviewSourceDocuments: () => [], removePreviewDocument: () => {} }))
vi.mock('../hooks/useDocumentDetails', () => ({ useDocumentDetails: () => ({}) }))
vi.mock('../hooks/useAiJobPolling', () => ({
  useAiJobPolling: () => ({
    job: null,
    error: state.error,
    refetch: async () => {},
    documentResults: [],
    progress: { total: 0, completed: 0, failed: 0, cancelled: 0, processing: 0 },
    isFinished: false,
    cancel: () => {},
  }),
}))
vi.mock('../queries', async (importOriginal) => ({
  ...(await importOriginal()),
  useDocument: () => failed(),
  useAiJob: () => failed(),
  useSimilarDocuments: () => ({ data: [], isLoading: false }),
  useRetryDocument: mutation,
  useStartAiJob: mutation,
  useCancelAiJob: mutation,
  useApproveDocument: mutation,
  useMergeDocumentAsVersion: mutation,
  useRejectDocument: mutation,
}))

import SourceDocumentDetailPage from './SourceDocumentDetailPage'
import AiJobProgressPage from './AiJobProgressPage'
import AiJobQueuePage from './AiJobQueuePage'
import AiJobSummaryPage from './AiJobSummaryPage'
import DocumentReviewPanel from '../components/DocumentReviewPanel'

const at = (path, route, element) =>
  renderToStaticMarkup(
    <MemoryRouter initialEntries={[path]}>
      <Routes>
        <Route path={route} element={element} />
      </Routes>
    </MemoryRouter>,
  )

const SCREENS = [
  ['원본 문서', () => at('/admin/documents/source/7', '/admin/documents/source/:documentId', <SourceDocumentDetailPage />), '자료를 불러오지 못했습니다.', '없거나 볼 수 없는 자료입니다.', '/admin/documents/source'],
  ['AI가 읽는 중', () => at('/admin/documents/jobs/9/progress', '/admin/documents/jobs/:jobId/progress', <AiJobProgressPage />), '진행 상황을 불러오지 못했습니다.', '없거나 볼 수 없는 작업입니다.', '/admin/documents/summaries'],
  ['AI가 읽을 자료', () => at('/admin/documents/jobs/9', '/admin/documents/jobs/:jobId', <AiJobQueuePage />), 'AI가 읽을 자료를 불러오지 못했습니다.', '없거나 볼 수 없는 작업입니다.', '/admin/documents/summaries'],
  ['요약', () => at('/admin/documents/jobs/9/summary', '/admin/documents/jobs/:jobId/summary', <AiJobSummaryPage />), '요약을 불러오지 못했습니다.', '없거나 볼 수 없는 작업입니다.', '/admin/documents/summaries'],
]

describe('한 건을 불러오지 못했을 때', () => {
  beforeEach(() => {
    state.error = { status: 500, code: 'INTERNAL_ERROR' }
  })

  it.each(SCREENS)('%s: 돌기만 하지 않고 다시 시도와 목록으로 가는 길을 준다', (_name, render, title, _missing, back) => {
    const html = render()
    expect(html).toContain(title)
    expect(html).toContain('다시 시도')
    expect(html).toContain(`href="${back}"`)
    expect(html).not.toContain('role="status"')
  })

  it.each(SCREENS)('%s: 없거나 볼 수 없으면 그 까닭과 목록으로 가는 길만 준다', (_name, render, _title, missing, back) => {
    state.error = { status: 404, code: 'NOT_FOUND' }
    const html = render()
    expect(html).toContain(missing)
    expect(html).not.toContain('다시 시도')
    expect(html).toContain(`href="${back}"`)
  })
})

describe('승인할 자료 하나를 불러오지 못했을 때', () => {
  const render = () => renderToStaticMarkup(<MemoryRouter><DocumentReviewPanel documentId="7" /></MemoryRouter>)

  it('잠깐 실패한 것이면 「다른 관리자가 처리했다」고 하지 않고 다시 시도하게 한다', () => {
    state.error = { status: 500, code: 'INTERNAL_ERROR' }
    const html = render()
    expect(html).not.toContain('다른 관리자가 처리했거나')
    expect(html).toContain('자료를 불러오지 못했습니다.')
    expect(html).toContain('다시 시도')
  })

  it('이미 처리되어 없는 자료면 그 까닭을 알린다', () => {
    state.error = { status: 404, code: 'NOT_FOUND' }
    const html = render()
    expect(html).toContain('다른 관리자가 처리했거나 올린 사람이 거둔 자료입니다.')
    expect(html).not.toContain('다시 시도')
  })
})

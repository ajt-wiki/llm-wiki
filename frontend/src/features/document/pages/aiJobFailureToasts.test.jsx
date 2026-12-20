// 「다시 읽기」와 「AI 작업 시작」이 실패하면 왜 안 됐는지 알려야 한다.
// 예전에는 onError 가 없어 버튼이 잠깐 돌다 멈출 뿐 아무 말이 없었다.
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter, Route, Routes } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import AiJobSummaryListPage from './AiJobSummaryListPage'
import AiJobSummaryPage from './AiJobSummaryPage'
import AiJobProgressPage from './AiJobProgressPage'
import AiJobQueuePage from './AiJobQueuePage'

const state = vi.hoisted(() => ({ toast: null, props: {}, buttons: [] }))
const { FAILURE, failingMutation, failedJob, waitingJob } = vi.hoisted(() => {
  const FAILURE = { status: 409, code: 'RESOURCE_CONFLICT', message: '이미 다른 작업이 이 자료를 읽고 있습니다.' }
  const failedJob = {
    jobId: '9',
    status: 'completed',
    createdAt: '2026-12-20T01:00:00Z',
    documentResults: [{ documentId: '1', order: 1, status: 'failed', failureReason: 'AGENT_ERROR', originalFileName: '취업규칙.pdf' }],
  }
  return {
    FAILURE,
    // 요청이 실패한 것처럼 바로 onError 를 부르는 mutation.
    failingMutation: () => ({ mutate: (_variables, options) => options?.onError?.(FAILURE), isPending: false }),
    failedJob,
    waitingJob: { ...failedJob, status: 'waiting', documentResults: [{ documentId: '1', order: 1, status: 'waiting' }] },
  }
})

vi.mock('@/components/ui/toast/useToast', () => ({ useToast: () => state.toast }))
vi.mock('@/components/ui', async (importOriginal) => {
  const ui = await importOriginal()
  return {
    ...ui,
    // 누르는 단추를 밖에서 누를 수 있게 받아 둔다.
    Button: (props) => {
      state.buttons.push(props)
      return <ui.Button {...props} />
    },
  }
})
vi.mock('../hooks/useDocumentDetails', () => ({
  useDocumentDetails: () => ({ 1: { documentId: '1', originalFileName: '취업규칙.pdf', scopeKey: 'S-hr', spaceName: '인사 규정' } }),
}))
vi.mock('../hooks/useAiJobPolling', () => ({
  useAiJobPolling: () => ({
    job: { ...failedJob, status: 'processing' },
    documentResults: failedJob.documentResults,
    progress: { total: 1, completed: 0, failed: 1, cancelled: 0, processing: 0 },
    isFinished: false,
    cancel: () => {},
  }),
}))
vi.mock('../queries', () => ({
  useAiJobs: () => ({ data: { items: [failedJob], totalPages: 1 }, isLoading: false }),
  useDocuments: () => ({ data: { items: [], totalCount: 0 } }),
  useAiJob: (jobId) => ({ data: jobId === 'waiting' ? waitingJob : failedJob, isLoading: false }),
  useRetryDocument: failingMutation,
  useStartAiJob: failingMutation,
  useCancelAiJob: failingMutation,
}))
vi.mock('../components/AiJobDocumentSummaryModal', () => ({
  default: (props) => {
    state.props.summaryModal = props
    return null
  },
}))
vi.mock('../components/AiJobStartDialog', () => ({
  default: (props) => {
    state.props.startDialog = props
    return null
  },
}))

function render(path, element) {
  return renderToStaticMarkup(
    <MemoryRouter initialEntries={[path]}>
      <Routes>
        <Route path="/admin/documents/jobs/:jobId/*" element={element} />
        <Route path="*" element={element} />
      </Routes>
    </MemoryRouter>,
  )
}

const pressButton = (label) => {
  const text = (children) => [children].flat(Infinity).filter((child) => typeof child === 'string').join('')
  state.buttons.find((props) => text(props.children).includes(label)).onClick()
}

beforeEach(() => {
  state.toast = { error: vi.fn(), success: vi.fn(), info: vi.fn() }
  state.props = {}
  state.buttons = []
})

describe('AI 작업 화면에서 요청이 실패하면 까닭을 알린다', () => {
  it('요약 목록에서 「다시 읽기」가 실패하면', () => {
    render('/admin/documents/summaries', <AiJobSummaryListPage />)
    state.props.summaryModal.onRetry('1')
    expect(state.toast.error).toHaveBeenCalledWith(FAILURE.message)
  })

  it('작업 요약에서 「다시 읽기」가 실패하면', () => {
    render('/admin/documents/jobs/9/summary', <AiJobSummaryPage />)
    pressButton('다시 읽기')
    expect(state.toast.error).toHaveBeenCalledWith(FAILURE.message)
  })

  it('읽는 중 화면에서 끝난 자료를 「다시 읽기」가 실패하면', () => {
    render('/admin/documents/jobs/9/progress', <AiJobProgressPage />)
    state.props.summaryModal.onRetry('1')
    expect(state.toast.error).toHaveBeenCalledWith(FAILURE.message)
  })

  it('대기 화면에서 「AI 작업 시작」이 실패하면', () => {
    render('/admin/documents/jobs/waiting', <AiJobQueuePage />)
    state.props.startDialog.onConfirm()
    expect(state.toast.error).toHaveBeenCalledWith(FAILURE.message)
  })
})

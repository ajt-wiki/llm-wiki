// AI가 읽고 있거나 읽을 차례를 기다리는 작업은 「멈추기」로 멈출 수 있어야 한다(POST /ai-jobs/{id}/cancel).
// 이미 끝났거나 멈춘 작업에는 단추를 보이지 않고, 멈췄는지·왜 못 멈췄는지 알린다.
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter, Route, Routes } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import AiJobProgressPage from './AiJobProgressPage'
import AiJobQueuePage from './AiJobQueuePage'
import { scrollsOnPhone, visibleOnPhone } from '@/components/ui/narrowTable.testUtil'

const state = vi.hoisted(() => ({ toast: null, confirm: null, jobStatus: 'processing', cancel: null, cancelMutate: null }))
const results = vi.hoisted(() => [{ documentId: '1', order: 1, status: 'processing', currentStage: 'agent' }])

vi.mock('@/components/ui/toast/useToast', () => ({ useToast: () => state.toast }))
vi.mock('@/components/ui', async (importOriginal) => {
  const ui = await importOriginal()
  return {
    ...ui,
    ConfirmDialog: (props) => {
      state.confirm = props
      return null
    },
  }
})
vi.mock('../hooks/useDocumentDetails', () => ({
  useDocumentDetails: () => ({ 1: { documentId: '1', originalFileName: '취업규칙.pdf', scopeKey: 'S-hr', spaceName: '인사 규정' } }),
}))
vi.mock('../hooks/useAiJobPolling', () => ({
  useAiJobPolling: () => ({
    job: { jobId: '9', status: state.jobStatus, documentResults: results },
    documentResults: results,
    progress: { total: 1, completed: 0, failed: 0, cancelled: 0, processing: 1 },
    isFinished: false,
    cancel: (...args) => state.cancel(...args),
  }),
}))
vi.mock('../queries', () => ({
  useAiJob: () => ({ data: { jobId: '9', status: state.jobStatus, documentResults: results }, isLoading: false }),
  useRetryDocument: () => ({ mutate: () => {}, isPending: false }),
  useStartAiJob: () => ({ mutate: () => {}, isPending: false }),
  useCancelAiJob: () => ({ mutate: (...args) => state.cancelMutate(...args), isPending: false }),
}))
vi.mock('../components/AiJobDocumentSummaryModal', () => ({ default: () => null }))
vi.mock('../components/AiJobStartDialog', () => ({ default: () => null }))

const render = (element) =>
  renderToStaticMarkup(
    <MemoryRouter initialEntries={['/admin/documents/jobs/9']}>
      <Routes>
        <Route path="/admin/documents/jobs/:jobId" element={element} />
      </Routes>
    </MemoryRouter>,
  )

beforeEach(() => {
  state.toast = { error: vi.fn(), success: vi.fn(), info: vi.fn() }
  state.confirm = null
  state.jobStatus = 'processing'
  state.cancel = vi.fn()
  state.cancelMutate = vi.fn()
})

describe('읽는 중 화면의 「멈추기」', () => {
  it('읽고 있는 작업에는 멈추기가 있고, 먼저 묻는다', () => {
    expect(render(<AiJobProgressPage />)).toContain('멈추기')
    expect(state.confirm).toMatchObject({ confirmLabel: '멈추기', tone: 'danger' })
  })

  it('멈췄으면 그렇다고, 못 멈췄으면 까닭을 알린다', () => {
    render(<AiJobProgressPage />)
    state.confirm.onConfirm()
    const [, options] = state.cancel.mock.calls[0]
    options.onSuccess()
    expect(state.toast.success).toHaveBeenCalledWith(expect.stringContaining('멈췄습니다'))
    options.onError({ message: '이미 끝났거나 멈춘 작업이라 멈출 수 없습니다.' })
    expect(state.toast.error).toHaveBeenCalledWith('이미 끝났거나 멈춘 작업이라 멈출 수 없습니다.')
  })

  it('이미 멈춘 작업은 남은 자료를 마저 읽는 동안에도 멈추기를 보이지 않는다', () => {
    state.jobStatus = 'cancelled'
    expect(render(<AiJobProgressPage />)).not.toContain('멈추기')
  })
})

describe('대기 화면의 「멈추기」', () => {
  it('읽을 차례를 기다리는 작업도 묻고 나서 멈춘다', () => {
    state.jobStatus = 'waiting'
    expect(render(<AiJobQueuePage />)).toContain('멈추기')
    state.confirm.onConfirm()
    const [jobId, options] = state.cancelMutate.mock.calls[0]
    expect(jobId).toBe('9')
    options.onError({ message: '이미 끝났거나 멈춘 작업이라 멈출 수 없습니다.' })
    expect(state.toast.error).toHaveBeenCalledWith('이미 끝났거나 멈춘 작업이라 멈출 수 없습니다.')
  })
})

describe('휴대폰 폭의 AI 작업 화면', () => {
  it('읽을 자료와 읽는 중인 자료의 공간·상태를 옆으로 밀지 않아도 본다', () => {
    const queue = render(<AiJobQueuePage />)
    expect(scrollsOnPhone(queue)).toBe(false)
    expect(visibleOnPhone(queue)).toContain('인사 규정')
    const progress = render(<AiJobProgressPage />)
    expect(scrollsOnPhone(progress)).toBe(false)
    expect(visibleOnPhone(progress)).toMatch(/상태.*처리 중/)
  })
})

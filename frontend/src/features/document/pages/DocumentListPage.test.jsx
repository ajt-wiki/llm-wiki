// 공간을 정하지 않고 올린 자료는 올린 지 30일이 지나면 서버가 지운다. 그런 자료가 기다리고 있으면 한 문장으로 알린다.
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import DocumentListPage from './DocumentListPage'

const state = vi.hoisted(() => ({ unclassified: [], approved: [] }))

vi.mock('@/components/ui/toast/useToast', () => ({ useToast: () => ({ error: () => {}, success: () => {} }) }))
vi.mock('@/hooks/useAuth', () => ({ useAuth: () => ({ user: { userId: '1' } }) }))
vi.mock('../queries', () => {
  const mutation = () => ({ mutate: () => {}, mutateAsync: async () => ({}), isPending: false })
  return {
    useDocuments: (params) => ({
      data: { items: params.classified === false ? state.unclassified : state.approved },
      isLoading: false,
    }),
    useCreateAiJob: mutation,
    useDeleteDocument: mutation,
    useUploadDocuments: mutation,
    useUploadScheduleSource: mutation,
  }
})
vi.mock('../useAiJobQueue', () => ({
  useAiJobQueue: () => ({
    queueDocuments: [],
    queueMetadata: {},
    addDocuments: () => {},
    updateMetadata: () => {},
    removeDocuments: () => {},
    extractingSchedules: [],
    startScheduleExtraction: () => {},
    finishScheduleExtraction: () => {},
  }),
}))
vi.mock('../components/DocumentTable', () => ({ default: () => null }))
vi.mock('../components/DocumentSectionTabs', () => ({ default: () => null }))
vi.mock('../components/UploadArea', () => ({ default: () => null }))
vi.mock('../components/AiJobStartDialog', () => ({ default: () => null }))
vi.mock('../components/AiJobProgressDialog', () => ({ default: () => null }))
vi.mock('../components/ScheduleExtractionDialog', () => ({ default: () => null }))

const render = () =>
  renderToStaticMarkup(
    <MemoryRouter>
      <DocumentListPage />
    </MemoryRouter>,
  )

const document = (overrides) => ({
  documentId: '1',
  originalFileName: '취업규칙.pdf',
  uploadedAt: '2026-12-01T09:00:00Z',
  scopeKey: 'ALL',
  documentCategoryId: null,
  ...overrides,
})

beforeEach(() => {
  state.unclassified = []
  state.approved = []
})

describe('문서 관리의 AI가 읽을 차례', () => {
  it('공간을 정하지 않은 자료가 있으면 30일 안에 정하지 않으면 지워진다고 알린다', () => {
    state.unclassified = [document({})]

    expect(render()).toContain('30일 안에 공간을 정하지 않으면 지워집니다.')
  })

  it('공간을 정한 자료만 있으면 지워진다고 하지 않는다', () => {
    state.approved = [document({ documentCategoryId: '7' })]

    expect(render()).not.toContain('지워집니다')
  })
})

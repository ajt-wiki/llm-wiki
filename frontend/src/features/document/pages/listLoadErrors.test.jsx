// 목록을 불러오지 못하면 「없습니다」가 아니라 불러오지 못했다고 알리고 다시 시도하게 한다.
// 예전에는 실패한 목록이 빈 목록처럼 보여, 직원이 올린 자료가 사라진 줄 알았다.
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { AiJobQueueContext } from '../AiJobQueueContext'

const state = vi.hoisted(() => ({ refetches: [], retries: [] }))
const FAILURE = vi.hoisted(() => ({ status: 500, code: 'INTERNAL_ERROR', message: '서버 처리 중 문제가 발생했습니다.' }))

// 모든 조회가 실패한 것처럼 돌려준다.
vi.mock('@tanstack/react-query', async (importOriginal) => {
  const failed = () => {
    const refetch = vi.fn(async () => {})
    state.refetches.push(refetch)
    return { data: undefined, isLoading: false, isPending: false, isFetching: false, isError: true, error: FAILURE, refetch }
  }
  return {
    ...(await importOriginal()),
    useQuery: failed,
    useQueries: ({ queries, combine }) => {
      const results = queries.map(failed)
      return combine ? combine(results) : results
    },
    useMutation: () => ({ mutate: () => {}, mutateAsync: async () => {}, isPending: false }),
    useQueryClient: () => ({ invalidateQueries: () => {}, setQueriesData: () => {}, setQueryData: () => {} }),
  }
})
vi.mock('@/hooks/useAuth', () => ({
  useAuth: () => ({ user: { userId: '1', name: '김민수' }, canManageSpace: () => true, isSuperAdmin: false }),
}))
vi.mock('@/components/ui/toast/useToast', () => ({ useToast: () => ({ success: () => {}, error: () => {} }) }))
vi.mock('@/features/notice/useNotices', () => ({ useSeeRejections: () => {} }))
// 「다시 시도」가 무엇을 다시 부르는지 보려고 받아 둔다.
vi.mock('@/components/ui/LoadError', async (importOriginal) => {
  const LoadError = (await importOriginal()).default
  return {
    default: (props) => {
      state.retries.push(props.onRetry)
      return <LoadError {...props} />
    },
  }
})

import MyDocumentsPage from './MyDocumentsPage'
import SourceDocumentListPage from './SourceDocumentListPage'
import DeletedDocumentsPage from './DeletedDocumentsPage'
import DocumentCategoryPage from './DocumentCategoryPage'
import AiJobSummaryListPage from './AiJobSummaryListPage'
import DocumentListPage from './DocumentListPage'

const QUEUE = {
  queueDocuments: [],
  queueMetadata: {},
  addDocuments: () => {},
  updateMetadata: () => {},
  removeDocuments: () => {},
  extractingSchedules: [],
  startScheduleExtraction: () => {},
  finishScheduleExtraction: () => {},
}

const render = (element) =>
  renderToStaticMarkup(
    <MemoryRouter>
      <AiJobQueueContext value={QUEUE}>{element}</AiJobQueueContext>
    </MemoryRouter>,
  )

beforeEach(() => {
  state.refetches.length = 0
  state.retries.length = 0
})

describe('문서 목록을 불러오지 못했을 때', () => {
  it.each([
    ['내 자료', <MyDocumentsPage key="mine" />, '아직 올린 자료가 없습니다'],
    ['원본 문서', <SourceDocumentListPage key="source" />, '아직 문서가 없습니다'],
    ['지운 자료', <DeletedDocumentsPage key="deleted" />, '지운 자료가 없습니다'],
    ['카테고리', <DocumentCategoryPage key="categories" />, '카테고리가 없습니다'],
    ['요약 목록', <AiJobSummaryListPage key="summaries" />, '끝난 AI 작업이 없습니다'],
    ['올리기', <DocumentListPage key="upload" />, '읽을 차례를 기다리는 파일이 없습니다'],
  ])('%s: 비었다고 하지 않고 다시 시도하게 한다', (_name, page, emptyTitle) => {
    const html = render(page)
    expect(html).toContain('목록을 불러오지 못했습니다.')
    expect(html).toContain('다시 시도')
    expect(html).not.toContain(emptyTitle)
  })

  it('「다시 시도」는 실패한 목록을 다시 부른다', async () => {
    render(<MyDocumentsPage />)
    await state.retries.at(-1)()
    expect(state.refetches.some((refetch) => refetch.mock.calls.length > 0)).toBe(true)
  })
})

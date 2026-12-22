import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it, vi } from 'vitest'
import MyDocumentsPage from './MyDocumentsPage'

const useDocuments = vi.fn(() => ({ isLoading: false, data: { items: [], totalCount: 0 } }))

vi.mock('@/components/ui', async (importOriginal) => ({
  ...(await importOriginal()),
  useToast: () => ({ success: vi.fn(), error: vi.fn() }),
}))
vi.mock('@/hooks/useAuth', () => ({ useAuth: () => ({ user: { userId: '1' }, canManageSpace: () => false }) }))
vi.mock('@/features/notice/useNotices', () => ({ useSeeRejections: () => {} }))
vi.mock('../components/MyDocumentTable', () => ({ default: () => <table /> }))
vi.mock('../components/DocumentReplaceDialog', () => ({ default: () => null }))
vi.mock('../components/SpaceUploadDialog', () => ({ default: () => null }))
vi.mock('../queries', () => ({
  useDocuments: (...args) => useDocuments(...args),
  useDeleteDocument: () => ({ mutate: vi.fn(), isPending: false }),
}))

describe('내 자료', () => {
  it('보이는 목록은 AI가 읽는 동안 저절로 새로 읽어, 다 읽으면 상태가 바뀐다', () => {
    renderToStaticMarkup(
      <MemoryRouter>
        <MyDocumentsPage />
      </MemoryRouter>,
    )

    const [listFilters, listOptions] = useDocuments.mock.calls[0]
    expect(listFilters).toMatchObject({ uploaderId: '1', size: 20 })
    expect(listOptions).toEqual({ followReading: true })
    // 개수만 세는 탭 숫자는 따로 다시 읽지 않는다.
    expect(useDocuments.mock.calls.slice(1).every(([, options]) => !options?.followReading)).toBe(true)
  })
})

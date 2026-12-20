import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it, vi } from 'vitest'
import DeletedDocumentsPage from './DeletedDocumentsPage'

vi.mock('@/components/ui', async (importOriginal) => ({
  ...(await importOriginal()),
  useToast: () => ({ success: vi.fn(), error: vi.fn() }),
}))
vi.mock('../components/DocumentSectionTabs', () => ({ default: () => <nav /> }))
const purgeAt = new Date(Date.now() + 12 * 24 * 60 * 60 * 1000 - 60_000).toISOString()
vi.mock('../queries', () => ({
  useDeletedDocuments: () => ({
    isLoading: false,
    data: {
      items: [
        {
          documentId: '15',
          originalFileName: '출장 규정.pdf',
          fileSize: 2048,
          versionNo: 3,
          documentCategoryName: '사내 규정',
          scopeKey: 'S_hr',
          spaceName: '인사 규정',
          deletedBy: { userId: '2', name: '김관리' },
          deletedAt: '2026-12-02T01:00:00Z',
          purgeAt,
        },
      ],
    },
  }),
  useRestoreDeletedDocument: () => ({ mutate: vi.fn(), isPending: false }),
  useEraseDeletedDocument: () => ({ mutate: vi.fn(), isPending: false }),
}))

const render = () =>
  renderToStaticMarkup(
    <MemoryRouter>
      <DeletedDocumentsPage />
    </MemoryRouter>,
  )

describe('지운 자료', () => {
  it('지운 자료마다 공간·지운 사람·남은 날과 되살리기·완전히 지우기를 보인다', () => {
    const html = render()
    expect(html).toContain('출장 규정.pdf')
    expect(html).toContain('인사 규정')
    expect(html).toContain('김관리')
    expect(html).toContain('12일 남음')
    expect(html).toContain('되살리기')
    expect(html).toContain('완전히 지우기')
  })
})

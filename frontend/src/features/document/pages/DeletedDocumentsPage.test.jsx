import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it, vi } from 'vitest'
import { scrollsOnPhone, visibleOnPhone } from '@/components/ui/narrowTable.testUtil'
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

describe('휴대폰 폭의 지운 자료', () => {
  it('옆으로 밀지 않아도 남은 날과 되살리기·완전히 지우기가 파일 이름 아래에 보인다', () => {
    const html = render()
    expect(scrollsOnPhone(html)).toBe(false)
    const phone = visibleOnPhone(html)
    for (const text of ['출장 규정.pdf', '12일 남음', '김관리', '>되살리기<', '>완전히 지우기<']) expect(phone).toContain(text)
    // 단추를 이름 아래에 쌓아 좁은 화면에서 이름을 누르지 않게 한다.
    expect(html).toMatch(/<td[^>]*max-sm:hidden[^>]*>.*?되살리기/)
  })
})

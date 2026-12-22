import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it, vi } from 'vitest'
import DocumentReviewPage from './DocumentReviewPage'

vi.mock('@/hooks/useAuth', () => ({ useAuth: () => ({ canManageSpace: () => true }) }))
vi.mock('@/components/ui', async (importOriginal) => ({
  ...(await importOriginal()),
  useToast: () => ({ success: () => {}, error: () => {} }),
}))
vi.mock('../components/DocumentReviewPanel', () => ({
  default: ({ documentId }) => <div data-panel={documentId} />,
}))
const review = vi.hoisted(() => ({ failed: false, totalCount: 3 }))
vi.mock('../queries', () => ({
  useApproveDocuments: () => ({ mutate: () => {}, isPending: false }),
  useDocuments: () => review.failed ? { isLoading: false, isError: true, error: { status: 500 }, refetch: async () => {} } : ({
    isLoading: false,
    data: {
      items: [
        { documentId: '1', originalFileName: '취업규칙.pdf', scopeKey: 'S_hr', spaceName: '인사 규정', uploadedBy: { userId: 'u2', name: '이서연' }, uploadedAt: '2026-12-10T01:00:00Z' },
        { documentId: '2', originalFileName: '배포절차.md', scopeKey: 'S_dev', spaceName: '개발팀', uploadedBy: { userId: 'u1', name: '김민수' }, uploadedAt: '2026-12-12T01:00:00Z' },
        { documentId: '3', originalFileName: '연차.docx', scopeKey: 'S_hr', spaceName: '인사 규정', uploadedBy: { userId: 'u1', name: '김민수' }, uploadedAt: '2026-12-14T01:00:00Z' },
      ],
      totalCount: review.totalCount,
    },
  }),
}))

const render = (search = '') =>
  renderToStaticMarkup(
    <MemoryRouter initialEntries={[`/admin/reviews${search}`]}>
      <DocumentReviewPage />
    </MemoryRouter>,
  )
const headings = (html) => [...html.matchAll(/<h3[^>]*>(.*?)<\/h3>/g)].map((match) => match[1].replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' ').trim())
const titles = (html) => [...html.matchAll(/<p class="truncate[^"]*" title="([^"]+)"/g)].map((match) => match[1])
const count = (html, text) => html.split(text).length - 1

describe('자료 승인 목록 정렬', () => {
  it('처음에는 오래 기다린 순으로 묶지 않고 보이고, 가장 오래된 자료를 연다', () => {
    const html = render()
    expect(html).toContain('aria-label="정렬"')
    expect(html).toMatch(/<option value="oldest" selected="">오래 기다린 순<\/option>/)
    expect(headings(html)).toEqual([])
    expect(titles(html)).toEqual(['취업규칙.pdf', '배포절차.md', '연차.docx'])
    expect(html).toContain('data-panel="1"')
  })

  it('한 번에 받은 것보다 더 기다리면 개수에 「이상」을 붙인다', () => {
    expect(render()).toContain('>3개</span>')
    review.totalCount = 150
    const html = render()
    review.totalCount = 3
    expect(html).toContain('>3개 이상</span>')
  })

  it('공간별이면 공간마다 묶고, 줄에는 공간 이름을 다시 적지 않는다', () => {
    const html = render('?sort=space')
    expect(html).toMatch(/<option value="space" selected="">공간별<\/option>/)
    expect(headings(html)).toEqual(['개발팀 1', '인사 규정 2'])
    expect(titles(html)).toEqual(['배포절차.md', '취업규칙.pdf', '연차.docx'])
    expect(count(html, '인사 규정')).toBe(1)
    expect(html).toContain('김민수')
    expect(html).toContain('data-panel="2"')
  })

  it('올린 사람별이면 사람마다 묶고, 줄에는 이름 대신 공간을 적는다', () => {
    const html = render('?sort=uploader')
    expect(headings(html)).toEqual(['김민수 2', '이서연 1'])
    expect(count(html, '김민수')).toBe(1)
    expect(html).toContain('개발팀')
  })

  it('최근 올린 순이면 방금 올린 자료부터 보인다', () => {
    expect(titles(render('?sort=newest'))).toEqual(['연차.docx', '배포절차.md', '취업규칙.pdf'])
  })

  it('주소의 정렬 값을 모르면 오래 기다린 순으로 본다', () => {
    expect(render('?sort=size')).toMatch(/<option value="oldest" selected="">/)
  })

  it('승인할 자료 목록을 불러오지 못했으면 기다리는 자료가 없다고 하지 않는다', () => {
    review.failed = true
    const html = render()
    review.failed = false
    expect(html).toContain('목록을 불러오지 못했습니다.')
    expect(html).toContain('다시 시도')
    expect(html).not.toContain('승인을 기다리는 자료가 없습니다')
  })

  it('줄마다 고르기 상자가 있고 모두 선택을 둔다. 고르기 전에는 한꺼번에 승인하는 단추가 없다', () => {
    const html = render()
    expect(html).toContain('aria-label="취업규칙.pdf 고르기"')
    expect(html).toContain('aria-label="배포절차.md 고르기"')
    expect(html).toContain('aria-label="연차.docx 고르기"')
    expect(html).toContain('모두 선택')
    expect(html).not.toContain('선택한')
  })
})

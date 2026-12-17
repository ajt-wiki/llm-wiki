import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it } from 'vitest'
import { SimilarDocuments } from './DocumentReviewPanel'

const existing = {
  documentId: '3',
  originalFileName: '취업규칙.pdf',
  versionNo: 2,
  updatedAt: '2026-12-14T05:00:00Z',
  approvalStatus: 'approved',
  match: 'same_name',
  relatedWikis: [{ wikiId: '101', title: '휴가 규정' }],
}
const render = (...similar) =>
  renderToStaticMarkup(
    <MemoryRouter>
      <SimilarDocuments similar={similar} onMerge={() => {}} />
    </MemoryRouter>,
  )

describe('승인할 때 이미 있는 비슷한 자료', () => {
  it('새 버전인지 한 문장으로 묻고 그 자료를 열어 견줄 수 있게 한다', () => {
    const html = render(existing)
    expect(html).toContain('이 자료의 새 버전인가요?')
    expect(html.match(/취업규칙\.pdf/g)).toHaveLength(1)
    expect(html).toContain('href="/admin/documents/source/3"')
    expect(html).toContain('새 버전으로 올리기')
  })

  it('비슷한 자료가 여럿이면 그중에서 고르게 한다', () => {
    const html = render(existing, { ...existing, documentId: '4', originalFileName: '취업규칙_초안.pdf' })
    expect(html).toContain('이 가운데 하나의 새 버전인가요?')
    expect(html.match(/새 버전으로 올리기/g)).toHaveLength(2)
  })

  it('내용이 같은 파일이면 새 버전이 아니라 이미 있다고 알린다', () => {
    const html = render({ ...existing, match: 'same_file' })
    expect(html).toContain('내용이 같은 자료가 이미 있습니다')
    expect(html).not.toContain('새 버전으로 올리기')
  })

  it('아직 승인 전인 자료에는 새 버전을 올릴 수 없다', () => {
    const html = render({ ...existing, approvalStatus: 'pending' })
    expect(html).toContain('승인 대기 중')
    expect(html).not.toContain('새 버전으로 올리기')
  })
})

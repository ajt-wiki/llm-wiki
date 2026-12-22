import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it } from 'vitest'
import { scrollsOnPhone, visibleOnPhone } from '@/components/ui/narrowTable.testUtil'
import SourceDocumentTable from './SourceDocumentTable'

const base = {
  documentId: '15',
  originalFileName: '취업규칙_2026개정.pdf',
  fileSize: 1258291,
  versionNo: 2,
  documentCategoryId: '1',
  documentCategoryName: '사내 규정',
  scopeKey: 'S-hr',
  spaceName: '인사 규정',
  approvalStatus: 'approved',
  status: 'completed',
  relatedWikis: [
    { wikiId: '101', title: '휴가 규정' },
    { wikiId: '102', title: '출장비 정산' },
  ],
  updatedAt: '2025-12-14T05:00:00Z',
}
const render = (changes) =>
  renderToStaticMarkup(
    <MemoryRouter>
      <SourceDocumentTable documents={[{ ...base, ...changes }]} />
    </MemoryRouter>,
  )

describe('SourceDocumentTable', () => {
  it('파일 이름으로 상세에, 관련 위키 이름으로 위키에 바로 간다', () => {
    const html = render()
    expect(html).toContain('href="/admin/documents/source/15"')
    expect(html).toContain('1.2 MB, 2번째 버전')
    expect(html).toContain('href="/wiki/101"')
    expect(html).toContain('외 1개')
    expect(html).toContain('2025년 12월 14일')
    expect(html).toContain('위키에 반영됨')
  })

  it('처음 올린 파일에는 버전을 적지 않는다', () => {
    expect(render({ versionNo: 1 })).not.toContain('번째 버전')
  })

  it('읽지 못한 자료도 목록에 남고 이유를 알 수 있다', () => {
    const html = render({ status: 'failed', failureReason: '글자를 찾지 못했습니다.', relatedWikis: [] })
    expect(html).toContain('AI 작업 실패')
    expect(html).toContain('글자를 찾지 못했습니다.')
    expect(html).toContain('없음')
  })

  it('삭제하는 중인 자료는 다시 열어 또 지우지 못하게 링크를 걸지 않는다', () => {
    expect(render({ status: 'deleting' })).not.toContain('href="/admin/documents/source/15"')
  })

  it('휴대폰에서는 옆으로 밀지 않아도 상태와 관련 위키가 파일 이름 아래에 보인다', () => {
    const html = render({ status: 'failed', relatedWikis: [] })
    expect(scrollsOnPhone(html)).toBe(false)
    const phone = visibleOnPhone(html)
    for (const text of ['취업규칙_2026개정', '상태', '공간', '인사 규정']) expect(phone).toContain(text)
    expect(visibleOnPhone(render())).toContain('href="/wiki/101"')
  })
})

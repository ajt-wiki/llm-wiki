import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it, vi } from 'vitest'
import { scrollsOnPhone, visibleOnPhone } from '@/components/ui/narrowTable.testUtil'

vi.mock('./QueueDocumentFields', () => ({
  QueueSpaceSelect: () => <select aria-label="공간 고르기" />,
  QueueCategorySelect: () => <select aria-label="카테고리 고르기" />,
  QueueScheduleScopeButton: () => <button type="button">누구에게</button>,
}))
vi.mock('./SimilarDocumentNotice', () => ({ default: () => null }))

import DocumentTable from './DocumentTable'

const render = () =>
  renderToStaticMarkup(
    <MemoryRouter>
      <DocumentTable
        documents={[{ documentId: '3', originalFileName: '출장 규정.pdf', fileSize: 2048, uploadKind: 'document' }]}
        renderAction={() => <button type="button">목록에서 빼기</button>}
      />
    </MemoryRouter>,
  )

describe('DocumentTable', () => {
  it('휴대폰에서는 옆으로 밀지 않아도 공간·카테고리 고르기와 빼기 단추가 보인다', () => {
    const html = render()
    expect(scrollsOnPhone(html)).toBe(false)
    const phone = visibleOnPhone(html)
    for (const text of ['출장 규정', '공간 고르기', '카테고리 고르기', '목록에서 빼기']) expect(phone).toContain(text)
  })
})

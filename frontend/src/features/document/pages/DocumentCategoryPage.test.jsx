import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it, vi } from 'vitest'
import DocumentCategoryPage from './DocumentCategoryPage'

vi.mock('@/components/ui/toast/useToast', () => ({ useToast: () => ({}) }))
vi.mock('@/features/space/queries', () => ({
  useManagedSpaces: () => ({ data: [{ scopeKey: 'S-hr', name: '인사 규정' }] }),
}))
// 문서 수는 카테고리 목록 응답의 documentCount 를 쓴다. 문서 목록 앞쪽 100개로 세면
// 101번째 문서부터 빠져 「0개」로 보이고, 지우기를 눌러도 서버가 409 로 막았다.
vi.mock('../queries', () => {
  const mutation = () => ({ mutate: () => {}, isPending: false })
  return {
    useAllDocumentCategories: () => ({
      isLoading: false,
      data: [
        { documentCategoryId: '1', scopeKey: 'S-hr', name: '규정', documentCount: 120 },
        { documentCategoryId: '2', scopeKey: 'S-hr', name: '양식', documentCount: 0 },
        { documentCategoryId: '3', scopeKey: 'S-hr', name: '관리자 지시', documentCount: 0 },
      ],
    }),
    useCreateDocumentCategory: mutation,
    useDeleteDocumentCategory: mutation,
    useUpdateDocumentCategory: mutation,
  }
})

const render = () =>
  renderToStaticMarkup(
    <MemoryRouter>
      <DocumentCategoryPage />
    </MemoryRouter>,
  )
const rowOf = (html, name) => html.split('<tr').find((row) => row.includes(`>${name}<`)) ?? ''

describe('카테고리 관리의 문서 수', () => {
  it('서버가 센 문서 수를 보여 주고, 문서가 있으면 지우기를 막는다', () => {
    const html = render()

    const rules = rowOf(html, '규정')
    expect(rules).toContain('120개')
    expect(rules).toMatch(/<button[^>]*disabled=""[^>]*title="문서 120개가 있어 지울 수 없습니다."/)
    expect(rowOf(html, '양식')).toContain('0개')
    expect(rowOf(html, '양식')).not.toContain('지울 수 없습니다')
  })
})

describe('문서 카테고리 관리', () => {
  it('AI 고치기가 쓰는 「관리자 지시」는 고치거나 지울 수 없고 까닭을 알려 준다', () => {
    const row = rowOf(render(), '관리자 지시')
    const locked = row.match(/<button[^>]*disabled=""[^>]*title="AI로 위키를 고칠 때 쓰는 카테고리라 바꾸거나 지울 수 없습니다\."/g)
    expect(locked).toHaveLength(2)
  })

  it('다른 카테고리는 그대로 고치고 지운다', () => {
    const row = rowOf(render(), '양식')
    expect(row).toContain('>고치기<')
    expect(row).not.toContain('disabled=""')
  })
})

import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it, vi } from 'vitest'

const FAILED = vi.hoisted(() => ({ data: undefined, isLoading: false, isError: true, error: { status: 500 }, refetch: async () => {} }))
vi.mock('@/components/ui', async (importOriginal) => ({
  ...(await importOriginal()),
  // 창은 화면 밖(portal)에 그려져 정적으로 그릴 수 없다. 안에 든 것만 그린다.
  Modal: ({ children }) => <div>{children}</div>,
  useToast: () => ({}),
}))
vi.mock('@/features/space/queries', () => ({ useReadableSpaces: () => ({ ...FAILED, data: [] }) }))
vi.mock('../queries', () => ({
  useDocumentCategories: () => FAILED,
  useUploadDocuments: () => ({ mutateAsync: async () => ({}), isPending: false }),
}))

import SpaceUploadDialog from './SpaceUploadDialog'

describe('자료 올리기 창', () => {
  it('공간과 카테고리를 받지 못하면 빈 칸으로 두지 않고 다시 받게 한다', () => {
    const html = renderToStaticMarkup(<SpaceUploadDialog initialScopeKey="S-hr" onClose={() => {}} />)
    expect(html).toContain('공간 목록을 불러오지 못했습니다.')
    expect(html).toContain('카테고리를 불러오지 못했습니다.')
    expect(html).toContain('다시 시도')
  })
})

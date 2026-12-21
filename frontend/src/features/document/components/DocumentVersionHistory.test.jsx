import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it, vi } from 'vitest'

vi.mock('@/components/ui', async (importOriginal) => ({ ...(await importOriginal()), useToast: () => ({}) }))
vi.mock('../queries', () => ({
  useDocumentVersions: () => ({ data: undefined, isError: true, error: { status: 500 }, refetch: async () => {} }),
  useChangeKeepAllVersions: () => ({ mutate: () => {}, isPending: false }),
  useRestoreDocumentVersion: () => ({ mutate: () => {}, isPending: false }),
}))

import DocumentVersionHistory from './DocumentVersionHistory'

describe('버전 기록을 불러오지 못했을 때', () => {
  it('빈 칸으로 두지 않고 불러오지 못했다고 알린다', () => {
    const html = renderToStaticMarkup(<DocumentVersionHistory documentId="1" canManage />)
    expect(html).toContain('버전 기록을 불러오지 못했습니다.')
    expect(html).toContain('다시 시도')
  })
})

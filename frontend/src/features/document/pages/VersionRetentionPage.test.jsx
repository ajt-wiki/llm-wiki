import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it, vi } from 'vitest'

vi.mock('@/components/ui', async (importOriginal) => ({ ...(await importOriginal()), useToast: () => ({}) }))
vi.mock('../queries', () => ({
  useVersionRetention: () => ({ data: undefined, isError: true, error: { status: 500 }, refetch: async () => {} }),
  useVersionRetentionPreview: () => ({ data: undefined }),
  useChangeVersionRetention: () => ({ mutate: () => {}, isPending: false }),
}))

import VersionRetentionPage from './VersionRetentionPage'

describe('옛 버전 보관 설정', () => {
  it('설정을 불러오지 못하면 새로 고치라고 하지 않고 다시 시도 단추를 둔다', () => {
    const html = renderToStaticMarkup(<VersionRetentionPage />)
    expect(html).toContain('설정을 불러오지 못했습니다.')
    expect(html).toContain('다시 시도')
    expect(html).not.toContain('새로 고쳐주세요')
  })
})

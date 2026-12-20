import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it, vi } from 'vitest'

vi.mock('@/components/ui', async (importOriginal) => ({
  ...(await importOriginal()),
  // 창은 화면 밖(portal)에 그려져 정적으로 그릴 수 없다. 안에 든 것만 그린다.
  Modal: ({ title, children }) => (
    <div>
      {title}
      {children}
    </div>
  ),
}))
vi.mock('../hooks/useAiJobPolling', () => ({
  useAiJobsPolling: () => ({
    jobs: [],
    documentResults: [],
    progress: { total: 0, completed: 0, failed: 0, cancelled: 0, processing: 0 },
    isFinished: false,
    error: { status: 500, code: 'INTERNAL_ERROR' },
    refetch: async () => {},
  }),
}))

import AiJobProgressDialog from './AiJobProgressDialog'

describe('AI가 읽는 진행 창', () => {
  it('진행 상황을 받지 못하면 0개 읽음에 멈춰 있지 않고 그렇다고 알린다', () => {
    const html = renderToStaticMarkup(<AiJobProgressDialog open jobIds={['9']} documentCount={3} />)
    expect(html).toContain('진행 상황을 불러오지 못했습니다.')
    expect(html).toContain('다시 시도')
  })
})

import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it, vi } from 'vitest'

const FAILURE = vi.hoisted(() => ({ status: 500, code: 'INTERNAL_ERROR', message: '서버 처리 중 문제가 발생했습니다.' }))
vi.mock('@tanstack/react-query', async (importOriginal) => ({
  ...(await importOriginal()),
  useQuery: () => ({ data: undefined, isLoading: false, isError: true, error: FAILURE, refetch: async () => {} }),
}))
vi.mock('@/hooks/useAuth', () => ({ useAuth: () => ({ isSuperAdmin: true }) }))

import ActivityLogPage from './ActivityLogPage'

describe('활동 기록', () => {
  it('기록을 불러오지 못했으면 「아직 기록이 없다」고 하지 않고 다시 시도하게 한다', () => {
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <ActivityLogPage />
      </MemoryRouter>,
    )
    expect(html).toContain('목록을 불러오지 못했습니다.')
    expect(html).toContain('다시 시도')
    expect(html).not.toContain('아직 기록이 없습니다')
  })
})

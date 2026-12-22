import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { scrollsOnPhone, visibleOnPhone } from '@/components/ui/narrowTable.testUtil'

const FAILURE = vi.hoisted(() => ({ status: 500, code: 'INTERNAL_ERROR', message: '서버 처리 중 문제가 발생했습니다.' }))
const logs = vi.hoisted(() => ({ items: null }))
vi.mock('@tanstack/react-query', async (importOriginal) => ({
  ...(await importOriginal()),
  useQuery: () =>
    logs.items
      ? { data: { items: logs.items, totalCount: logs.items.length }, isLoading: false, refetch: async () => {} }
      : { data: undefined, isLoading: false, isError: true, error: FAILURE, refetch: async () => {} },
}))
vi.mock('@/features/space/queries', () => ({ useSpaces: () => ({ data: [] }), useManagedSpaces: () => ({ data: [] }) }))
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

describe('휴대폰 폭의 활동 기록', () => {
  afterEach(() => {
    logs.items = null
  })

  it('옆으로 밀지 않아도 한 일을 줄 제목으로 두고 언제·누가·대상을 그 아래에 쌓는다', () => {
    logs.items = [
      {
        activityId: '1',
        createdAt: '2026-12-20T01:00:00Z',
        actorName: '김관리',
        action: 'space_created',
        target: '출장 규정.pdf',
        detail: '지난해 기준입니다.',
      },
    ]
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <ActivityLogPage />
      </MemoryRouter>,
    )
    expect(scrollsOnPhone(html)).toBe(false)
    const phone = visibleOnPhone(html)
    for (const text of ['공간 만듦', '김관리', '출장 규정.pdf', '지난해 기준입니다.', '언제']) expect(phone).toContain(text)
  })
})

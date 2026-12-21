// 직원 목록을 받지 못하면 넣을 사람을 고를 수 없다. 받지 못했다고 알리고 다시 받게 한다.
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it, vi } from 'vitest'

vi.mock('@tanstack/react-query', async (importOriginal) => ({
  ...(await importOriginal()),
  useQuery: () => ({ data: undefined, isLoading: false, isError: true, error: { status: 500 }, refetch: async () => {} }),
}))
vi.mock('@/components/ui', async (importOriginal) => ({
  ...(await importOriginal()),
  // 창은 화면 밖(portal)에 그려져 정적으로 그릴 수 없다. 안에 든 것만 그린다.
  Modal: ({ children }) => <div>{children}</div>,
}))

import AddMemberDialog from './AddMemberDialog'

describe('AddMemberDialog', () => {
  it('직원 목록을 불러오지 못하면 다시 시도하게 하고 찾는 사람이 없다고 하지 않는다', () => {
    const html = renderToStaticMarkup(
      <MemoryRouter>
        <AddMemberDialog spaceName="인사 규정" memberIds={new Set()} onClose={() => {}} onAdd={() => {}} />
      </MemoryRouter>,
    )
    expect(html).toContain('직원 목록을 불러오지 못했습니다.')
    expect(html).toContain('다시 시도')
    expect(html).not.toContain('찾는 사람이 없습니다')
  })
})

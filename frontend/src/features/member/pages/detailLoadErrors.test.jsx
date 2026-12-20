// 직원 한 사람을 불러오지 못하면 「찾을 수 없다」나 빈 고치기 칸 대신 그렇다고 알린다.
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter, Route, Routes } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const state = vi.hoisted(() => ({ error: null }))
vi.mock('@tanstack/react-query', async (importOriginal) => ({
  ...(await importOriginal()),
  useQuery: ({ queryKey }) =>
    queryKey[1] === 'detail'
      ? { data: undefined, isLoading: false, isError: true, error: state.error, refetch: async () => {} }
      : { data: [], isLoading: false },
  useMutation: () => ({ mutate: () => {}, isPending: false }),
  useQueryClient: () => ({ invalidateQueries: () => {} }),
}))
vi.mock('@/hooks/useAuth', () => ({ useAuth: () => ({ user: { userId: '1' }, isSuperAdmin: true }) }))
vi.mock('@/components/ui/toast/useToast', () => ({ useToast: () => ({}) }))

import EmployeeDetailPage from './EmployeeDetailPage'
import EmployeeEditPage from './EmployeeEditPage'

const at = (path, route, element) =>
  renderToStaticMarkup(
    <MemoryRouter initialEntries={[path]}>
      <Routes>
        <Route path={route} element={element} />
      </Routes>
    </MemoryRouter>,
  )
const SCREENS = [
  ['직원 정보', () => at('/admin/users/7', '/admin/users/:userId', <EmployeeDetailPage />)],
  ['직원 정보 고치기', () => at('/admin/users/7/edit', '/admin/users/:userId/edit', <EmployeeEditPage />)],
]

describe('직원 한 사람을 불러오지 못했을 때', () => {
  beforeEach(() => {
    state.error = { status: 500, code: 'INTERNAL_ERROR' }
  })

  it.each(SCREENS)('%s: 찾을 수 없다고 하지 않고 다시 시도하게 한다', (_name, render) => {
    const html = render()
    expect(html).toContain('직원 정보를 불러오지 못했습니다.')
    expect(html).toContain('다시 시도')
    expect(html).not.toContain('직원 정보를 찾을 수 없습니다')
  })

  it('고치기 화면은 빈 칸을 저장하지 못하게 고치기 칸을 보이지 않는다', () => {
    const html = SCREENS[1][1]()
    expect(html).not.toContain('<form')
  })

  it.each(SCREENS)('%s: 없거나 볼 수 없는 직원이면 그 까닭만 알린다', (_name, render) => {
    state.error = { status: 404, code: 'NOT_FOUND' }
    const html = render()
    expect(html).toContain('없거나 볼 수 없는 직원입니다.')
    expect(html).not.toContain('다시 시도')
  })
})

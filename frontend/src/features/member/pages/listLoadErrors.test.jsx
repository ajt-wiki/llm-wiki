// 직원·가입 신청 목록을 불러오지 못하면 「없습니다」가 아니라 불러오지 못했다고 알린다.
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it, vi } from 'vitest'

const FAILURE = vi.hoisted(() => ({ status: 500, code: 'INTERNAL_ERROR', message: '서버 처리 중 문제가 발생했습니다.' }))
vi.mock('@tanstack/react-query', async (importOriginal) => ({
  ...(await importOriginal()),
  useQuery: () => ({ data: undefined, isLoading: false, isError: true, error: FAILURE, refetch: async () => {} }),
  useMutation: () => ({ mutate: () => {}, isPending: false }),
  useQueryClient: () => ({ invalidateQueries: () => {} }),
}))
vi.mock('@/components/ui/toast/useToast', () => ({ useToast: () => ({}) }))

import EmployeeListPage from './EmployeeListPage'
import SignupRequestsPage from './SignupRequestsPage'

const render = (element) => renderToStaticMarkup(<MemoryRouter>{element}</MemoryRouter>)

describe('직원 목록을 불러오지 못했을 때', () => {
  it.each([
    ['직원', <EmployeeListPage key="users" />, '조건에 맞는 직원이 없습니다'],
    ['가입 신청', <SignupRequestsPage key="signups" />, '가입 신청이 없습니다'],
  ])('%s: 비었다고 하지 않고 다시 시도하게 한다', (_name, page, emptyTitle) => {
    const html = render(page)
    expect(html).toContain('목록을 불러오지 못했습니다.')
    expect(html).toContain('다시 시도')
    expect(html).not.toContain(emptyTitle)
  })
})

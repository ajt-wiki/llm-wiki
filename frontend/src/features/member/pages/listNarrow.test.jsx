// 휴대폰 폭에서 직원·가입 신청 목록을 옆으로 밀지 않아도 부서·역할·계정·처리 단추가 보인다.
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it, vi } from 'vitest'
import { scrollsOnPhone, visibleOnPhone } from '@/components/ui/narrowTable.testUtil'

const ITEMS = vi.hoisted(() => ({
  users: [
    {
      userId: '7',
      name: '김민수',
      email: 'minsu@example.com',
      employeeNo: 'E-07',
      department: { departmentId: '1', name: '인사팀' },
      spaces: [{ scopeKey: 'S-hr', name: '인사 규정', role: 'manager' }],
      role: 'member',
      accountStatus: 'inactive',
    },
  ],
  'signup-requests': [
    {
      userId: '8',
      name: '이서연',
      email: 'seoyeon@example.com',
      employeeNo: 'E-08',
      department: { departmentId: '2', name: '회계팀' },
      requestedAt: '2026-12-20T01:00:00Z',
      signupStatus: 'pending',
    },
  ],
}))
vi.mock('@tanstack/react-query', async (importOriginal) => ({
  ...(await importOriginal()),
  useQuery: ({ queryKey }) => ({
    data: queryKey[1] === 'list' && ITEMS[queryKey[0]] ? { items: ITEMS[queryKey[0]], totalPages: 1 } : [],
    isLoading: false,
    refetch: async () => {},
  }),
  useMutation: () => ({ mutate: () => {}, isPending: false }),
  useQueryClient: () => ({ invalidateQueries: () => {} }),
}))
vi.mock('@/components/ui/toast/useToast', () => ({ useToast: () => ({}) }))

import EmployeeListPage from './EmployeeListPage'
import SignupRequestsPage from './SignupRequestsPage'

const render = (element) => renderToStaticMarkup(<MemoryRouter>{element}</MemoryRouter>)

describe('휴대폰 폭의 직원 목록', () => {
  it('부서·들어가 있는 공간·역할·계정을 이름 아래에 쌓는다', () => {
    const html = render(<EmployeeListPage />)
    expect(scrollsOnPhone(html)).toBe(false)
    const phone = visibleOnPhone(html)
    for (const text of ['김민수', '인사팀', '인사 규정', '역할', '계정', '비활성']) expect(phone).toContain(text)
  })
})

describe('휴대폰 폭의 가입 신청', () => {
  it('신청 부서와 승인·거부 단추를 이름 아래에 쌓는다', () => {
    const html = render(<SignupRequestsPage />)
    expect(scrollsOnPhone(html)).toBe(false)
    const phone = visibleOnPhone(html)
    for (const text of ['이서연', '회계팀', '>승인<', '>거부<']) expect(phone).toContain(text)
  })
})

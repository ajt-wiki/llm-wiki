import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it, vi } from 'vitest'

const list = vi.hoisted(() => ({
  items: [
    { inquiryId: '9', title: '주차 문의', status: 'pending', assignee: { name: '김관리' }, createdAt: '2026-12-18T01:00:00Z' },
    { inquiryId: '8', title: '연차 문의', status: 'done', unreadAnswer: true, assignee: { name: '김관리' }, createdAt: '2026-12-17T01:00:00Z' },
    { inquiryId: '7', title: '복지 문의', status: 'done', assignee: { name: '김관리' }, createdAt: '2026-12-16T01:00:00Z' },
  ],
}))
vi.mock('@tanstack/react-query', () => ({
  useQuery: ({ queryKey }) =>
    queryKey[1] === 'list' ? { data: { items: list.items, totalPages: 1 }, isLoading: false, isFetching: false } : { data: undefined },
  useQueries: ({ queries }) => queries.map(() => ({ data: undefined })),
  useQueryClient: () => ({ invalidateQueries: () => {} }),
  useMutation: () => ({ mutate: () => {}, isPending: false }),
}))
vi.mock('@/hooks/useAuth', () => ({ useAuth: () => ({ user: { userId: '1' }, isSuperAdmin: false }) }))
vi.mock('@/components/ui/toast/useToast', () => ({ useToast: () => ({}) }))

import EmployeeInquiriesPage from './EmployeeInquiriesPage'

const render = () =>
  renderToStaticMarkup(
    <MemoryRouter>
      <EmployeeInquiriesPage />
    </MemoryRouter>,
  )

describe('내가 보낸 문의 목록', () => {
  it('아직 열어 보지 않은 답이 온 문의는 「새 답변」으로 적는다', () => {
    const html = render()
    expect(html.match(/새 답변/g)).toHaveLength(1)
    expect(html.indexOf('새 답변')).toBeGreaterThan(html.indexOf('연차 문의'))
    expect(html.indexOf('새 답변')).toBeLessThan(html.indexOf('복지 문의'))
  })
})

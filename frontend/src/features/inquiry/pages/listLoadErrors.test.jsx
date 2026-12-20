// 문의 목록과 문의 한 건을 불러오지 못하면 「없습니다」나 끝없이 도는 표시 대신 그렇다고 알린다.
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const state = vi.hoisted(() => ({ list: null, detail: null }))
const FAILURE = vi.hoisted(() => ({ status: 500, code: 'INTERNAL_ERROR' }))
const failed = vi.hoisted(() => (error) => ({ data: undefined, isLoading: false, isError: true, error, refetch: async () => {} }))
const INQUIRY = { inquiryId: '9', title: '주차 문의', status: 'pending', createdAt: '2026-12-18T01:00:00Z' }
vi.mock('@tanstack/react-query', async (importOriginal) => ({
  ...(await importOriginal()),
  useQuery: ({ queryKey }) => {
    if (queryKey[1] === 'list') return state.list
    if (queryKey[1] === 'detail') return state.detail
    return { data: undefined }
  },
  useQueries: ({ queries }) => queries.map(() => ({ data: undefined })),
  useQueryClient: () => ({ invalidateQueries: () => {} }),
  useMutation: () => ({ mutate: () => {}, isPending: false }),
}))
vi.mock('@/hooks/useAuth', () => ({ useAuth: () => ({ user: { userId: '1' }, isSuperAdmin: true }) }))
vi.mock('@/components/ui/toast/useToast', () => ({ useToast: () => ({}) }))
// 떠나기 전에 묻는 것은 데이터 라우터에서만 된다. 여기서는 보지 않는다.
vi.mock('@/components/ui/LeaveGuard', () => ({ default: () => null }))

import EmployeeInquiriesPage from './EmployeeInquiriesPage'
import InquiryManagementPage from './InquiryManagementPage'
import InquiryDetailPage from './InquiryDetailPage'
import { Route, Routes } from 'react-router-dom'

const render = (element) => renderToStaticMarkup(<MemoryRouter>{element}</MemoryRouter>)

beforeEach(() => {
  state.list = failed(FAILURE)
  state.detail = { data: undefined }
})

describe('문의 목록을 불러오지 못했을 때', () => {
  it('담당 문의는 맡은 문의가 없다고 하지 않고 다시 시도하게 한다', () => {
    const html = render(<InquiryManagementPage />)
    expect(html).toContain('목록을 불러오지 못했습니다.')
    expect(html).not.toContain('답변을 기다리는 문의가 없습니다')
  })

  it('내가 보낸 문의는 보낸 문의가 없다고 하지 않고 다시 시도하게 한다', () => {
    const html = render(<EmployeeInquiriesPage />)
    expect(html).toContain('목록을 불러오지 못했습니다.')
    expect(html).toContain('다시 시도')
    expect(html).not.toContain('아직 보낸 문의가 없습니다')
  })
})

describe('고른 문의를 불러오지 못했을 때', () => {
  beforeEach(() => {
    state.list = { data: { items: [INQUIRY], totalPages: 1 }, isLoading: false, isFetching: false }
  })

  it('끝없이 돌지 않고 불러오지 못했다고 알린다', () => {
    state.detail = failed(FAILURE)
    const html = render(<EmployeeInquiriesPage />)
    expect(html).toContain('문의를 불러오지 못했습니다.')
    expect(html).toContain('다시 시도')
    expect(html).not.toContain('role="status"')
  })

  it('거뒀거나 볼 수 없는 문의면 그 까닭만 알린다', () => {
    state.detail = failed({ status: 404, code: 'NOT_FOUND' })
    const html = render(<EmployeeInquiriesPage />)
    expect(html).toContain('없거나 볼 수 없는 문의입니다.')
    expect(html).not.toContain('다시 시도')
  })
})

describe('담당 문의 한 건을 불러오지 못했을 때', () => {
  const renderDetail = () =>
    renderToStaticMarkup(
      <MemoryRouter initialEntries={['/admin/inquiries/9']}>
        <Routes>
          <Route path="/admin/inquiries/:inquiryId" element={<InquiryDetailPage />} />
        </Routes>
      </MemoryRouter>,
    )

  it('찾을 수 없다고 하지 않고 다시 시도하게 한다', () => {
    state.detail = failed(FAILURE)
    const html = renderDetail()
    expect(html).toContain('문의를 불러오지 못했습니다.')
    expect(html).toContain('다시 시도')
    expect(html).not.toContain('문의를 찾을 수 없습니다')
  })

  it('없거나 볼 수 없는 문의면 그 까닭만 알린다', () => {
    state.detail = failed({ status: 403, code: 'FORBIDDEN' })
    const html = renderDetail()
    expect(html).toContain('없거나 볼 수 없는 문의입니다.')
    expect(html).not.toContain('다시 시도')
  })
})

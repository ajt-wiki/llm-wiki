import { renderToStaticMarkup } from 'react-dom/server'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { describe, expect, it, vi } from 'vitest'
import { qk } from '@/shared/api/queryKeys'
import { scrollsOnPhone, visibleOnPhone } from '@/components/ui/narrowTable.testUtil'
import DepartmentManagementPage from './DepartmentManagementPage'

vi.mock('@/components/ui/toast/useToast', () => ({ useToast: () => ({}) }))

// 사람 수는 부서 목록 응답의 memberCount 를 쓴다. 직원 목록 앞쪽 100명만 세면
// 101번째 사람부터 빠져 「0명」으로 보이고, 지우기를 눌러도 서버가 409 로 막았다.
function render(departments) {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  queryClient.setQueryData(qk.departments.list, departments)
  return renderToStaticMarkup(
    <QueryClientProvider client={queryClient}>
      <DepartmentManagementPage />
    </QueryClientProvider>,
  )
}

const rowOf = (html, name) => html.split('<tr').find((row) => row.includes(`>${name}<`)) ?? ''

describe('부서 관리의 사람 수', () => {
  it('서버가 센 사람 수를 보여 주고, 사람이 있으면 지우기를 막는다', () => {
    const html = render([
      { departmentId: '1', name: '영업부', memberCount: 150 },
      { departmentId: '2', name: '기획부', memberCount: 0 },
    ])

    const sales = rowOf(html, '영업부')
    expect(sales).toContain('150명')
    expect(sales).toMatch(/<button[^>]*disabled=""[^>]*title="150명이 남아 있어 지울 수 없습니다."/)
    const planning = rowOf(html, '기획부')
    expect(planning).toContain('0명')
    expect(planning).not.toContain('지울 수 없습니다')
  })
})

describe('부서 목록을 불러오지 못했을 때', () => {
  it('부서가 없다고 하지 않고 다시 시도하게 한다', () => {
    // 실패한 조회를 화면을 열 때 바로 다시 부르지 않게 해 실패한 모습을 그대로 그린다.
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false, retryOnMount: false } } })
    queryClient
      .getQueryCache()
      .build(queryClient, { queryKey: qk.departments.list })
      .setState({ status: 'error', error: { status: 500, code: 'INTERNAL_ERROR' }, fetchStatus: 'idle' })
    const html = renderToStaticMarkup(
      <QueryClientProvider client={queryClient}>
        <DepartmentManagementPage />
      </QueryClientProvider>,
    )
    expect(html).toContain('목록을 불러오지 못했습니다.')
    expect(html).toContain('다시 시도')
    expect(html).not.toContain('부서가 없습니다')
  })
})

describe('휴대폰 폭의 부서 관리', () => {
  it('옆으로 밀지 않아도 사람 수와 이름 바꾸기·지우기 단추가 보인다', () => {
    const html = render([{ departmentId: '1', name: '영업부', memberCount: 3 }])
    expect(scrollsOnPhone(html)).toBe(false)
    const phone = visibleOnPhone(html)
    for (const text of ['영업부', '3명', '>이름 바꾸기<', '>지우기<']) expect(phone).toContain(text)
  })
})

import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter, Route, Routes } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { scrollsOnPhone, visibleOnPhone } from '@/components/ui/narrowTable.testUtil'
import SpaceDetailPage from './SpaceDetailPage'

const auth = vi.hoisted(() => ({ isSuperAdmin: false, manages: false }))
const data = vi.hoisted(() => ({ members: [], requests: [], hidden: false }))
vi.mock('@/hooks/useAuth', () => ({
  useAuth: () => ({ user: { userId: '1' }, isSuperAdmin: auth.isSuperAdmin, canManageSpace: () => auth.manages }),
}))
vi.mock('@/components/ui/toast/useToast', () => ({ useToast: () => ({}) }))
vi.mock('../queries', () => {
  const mutation = () => ({ mutate: () => {}, isPending: false })
  return {
    useSpaces: () => ({
      data: [{ scopeKey: 'S-hr', name: '인사 규정', memberCount: 1, managerCount: 1, myRole: 'member', hidden: data.hidden }],
      isLoading: false,
    }),
    useSpaceMembers: () => ({ data: data.members, isLoading: false }),
    useJoinRequests: () => ({ data: data.requests, isLoading: false }),
    useApproveJoinRequest: mutation,
    useRejectJoinRequest: mutation,
    useSetSpaceHidden: mutation,
    usePutSpaceMember: mutation,
    useRemoveSpaceMember: mutation,
    useRenameSpace: mutation,
    useDeleteSpace: mutation,
  }
})

const render = () =>
  renderToStaticMarkup(
    <MemoryRouter initialEntries={['/spaces/S-hr']}>
      <Routes>
        <Route path="/spaces/:scopeKey" element={<SpaceDetailPage />} />
      </Routes>
    </MemoryRouter>,
  )

beforeEach(() => {
  auth.isSuperAdmin = false
  auth.manages = false
  data.hidden = false
  data.requests = [
    {
      requestId: '9',
      userId: '5',
      name: '박준호',
      email: 'c@ajt.co.kr',
      department: { departmentId: '2', name: '영업부' },
      reason: '견적서를 같이 봐야 합니다.',
      requestedAt: '2026-12-20T01:00:00Z',
    },
  ]
  data.members = [
    { userId: '2', name: '최서연', email: 'a@ajt.co.kr', role: 'member', joinedAt: '2025-07-01T00:00:00Z', accountStatus: 'active' },
  ]
})

describe('SpaceDetailPage', () => {
  it('공간 이름을 바꾸고 지우는 것은 최고관리자만 한다', () => {
    auth.manages = true
    expect(render()).not.toContain('공간 지우기')
    auth.isSuperAdmin = true
    const html = render()
    expect(html).toContain('이름 바꾸기')
    expect(html).toContain('공간 지우기')
  })

  it('사람을 넣고 빼는 것은 공간 관리자도 한다', () => {
    expect(render()).not.toContain('사람 넣기')
    auth.manages = true
    const html = render()
    expect(html).toContain('사람 넣기')
    expect(html).toContain('빼기')
  })

  it('공간 관리자와 최고관리자는 기다리는 들어가기 요청을 보고 승인하거나 거절한다', () => {
    expect(render()).not.toContain('박준호')
    for (const who of ['manager', 'superAdmin']) {
      auth.manages = who === 'manager'
      auth.isSuperAdmin = who === 'superAdmin'
      const html = render()
      expect(html).toContain('들어가기 요청 1건')
      expect(html).toContain('박준호')
      expect(html).toContain('영업부')
      expect(html).toContain('견적서를 같이 봐야 합니다.')
      expect(html).toContain('>승인<')
      expect(html).toContain('>거절<')
    }
  })

  it('기다리는 요청이 없으면 요청 칸을 두지 않는다', () => {
    auth.manages = true
    data.requests = []
    expect(render()).not.toContain('들어가기 요청')
  })

  it('「공간 찾기」에서 숨기는 것은 공간 관리자와 최고관리자만 바꾼다', () => {
    expect(render()).not.toContain('다른 직원에게 보이지 않기')
    auth.manages = true
    const html = render()
    expect(html).toContain('다른 직원에게 보이지 않기')
    expect(html).toContain('켜면 들어가 있지 않은 직원의 「공간 찾기」에 나오지 않습니다.')
    expect(html).not.toMatch(/<input[^>]*checked/)
    data.hidden = true
    expect(render()).toMatch(/<input[^>]*checked/)
  })

  it('막힌 계정은 구성원 목록에서 가려 보인다', () => {
    data.members.push({
      userId: '4', name: '박퇴사', email: 'b@ajt.co.kr', role: 'manager', joinedAt: '2025-07-01T00:00:00Z', accountStatus: 'inactive',
    })
    const html = render()
    expect(html.match(/비활성/g)).toHaveLength(1)
    expect(html.indexOf('비활성')).toBeGreaterThan(html.indexOf('박퇴사'))
  })
})

describe('휴대폰 폭의 공간 구성원', () => {
  it('옆으로 밀지 않아도 구성원의 역할과 요청의 남긴 말·승인 단추가 보인다', () => {
    auth.manages = true
    const html = render()
    expect(scrollsOnPhone(html)).toBe(false)
    const phone = visibleOnPhone(html)
    for (const text of ['최서연', '공간 역할', '구성원', '박준호', '견적서를 같이 봐야 합니다.', '>승인<', '>거절<']) {
      expect(phone).toContain(text)
    }
  })
})

import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter, Route, Routes } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import SpaceFinderPage from './SpaceFinderPage'

const auth = vi.hoisted(() => ({ isSuperAdmin: false }))
const data = vi.hoisted(() => ({ spaces: [], error: null }))
const seen = vi.hoisted(() => ({ count: 0 }))
vi.mock('@/hooks/useAuth', () => ({ useAuth: () => ({ user: { userId: '1' }, isSuperAdmin: auth.isSuperAdmin }) }))
vi.mock('@/components/ui/toast/useToast', () => ({ useToast: () => ({}) }))
vi.mock('@/features/notice/useNotices', () => ({
  useSeeJoinRequestResults: (list) => {
    seen.count += 1
    seen.list = list
  },
}))
vi.mock('../queries', () => {
  const mutation = () => ({ mutate: () => {}, isPending: false })
  return {
    useCompanySpaces: () =>
      data.error
        ? { data: undefined, isLoading: false, isError: true, error: data.error, refetch: async () => {} }
        : { data: data.spaces, isLoading: false, isSuccess: true },
    useRequestJoin: mutation,
    useCancelJoinRequest: mutation,
    usePutSpaceMember: mutation,
  }
})

const render = () =>
  renderToStaticMarkup(
    <MemoryRouter initialEntries={['/spaces/find']}>
      <Routes>
        <Route path="/spaces/find" element={<SpaceFinderPage />} />
      </Routes>
    </MemoryRouter>,
  )

const request = (status, more) => ({
  requestId: '7',
  status,
  reason: null,
  requestedAt: '2026-12-20T01:00:00Z',
  decidedAt: status === 'pending' ? null : '2026-12-20T02:00:00Z',
  decidedByName: status === 'pending' ? null : '김관리',
  ...more,
})

beforeEach(() => {
  auth.isSuperAdmin = false
  data.error = null
  data.spaces = [
    { scopeKey: 'S-dev', name: '개발팀', managers: [{ userId: '3', name: '김민수' }], memberCount: 2, myStatus: 'member', myRequest: null, canRequest: false },
    {
      scopeKey: 'S-sales',
      name: '영업팀',
      managers: [{ userId: '4', name: '이지은' }, { userId: '6', name: '최서연' }],
      memberCount: 5,
      myStatus: 'none',
      myRequest: null,
      canRequest: true,
    },
    { scopeKey: 'S-plan', name: '기획팀', managers: [], memberCount: 1, myStatus: 'pending', myRequest: request('pending'), canRequest: false },
  ]
})

describe('SpaceFinderPage', () => {
  it('공간마다 물어볼 관리자와 인원, 내 상태를 보여 준다', () => {
    const html = render()
    expect(html).toContain('관리자가 승인하면 그 공간의 자료와 위키를 볼 수 있습니다.')
    expect(html).toContain('이지은, 최서연')
    expect(html).toContain('5명')
    expect(html).toContain('들어가 있음')
    expect(html).toContain('요청함')
    // 관리자가 없으면 최고관리자가 처리한다는 것을 알린다.
    expect(html).toContain('최고관리자가 처리')
  })

  it('들어가 있는 공간만 눌러 구성원을 본다', () => {
    const html = render()
    expect(html).toContain('href="/spaces/S-dev"')
    expect(html).not.toContain('href="/spaces/S-sales"')
    expect(html).not.toContain('href="/spaces/S-plan"')
  })

  it('할 수 있는 일만 단추로 둔다: 요청, 기다리는 요청 취소', () => {
    const html = render()
    expect(html.match(/>들어가기 요청</g)).toHaveLength(1)
    expect(html.match(/>요청 취소</g)).toHaveLength(1)
  })

  it('거절되면 거절한 사람을 알리고 다시 요청하게 한다', () => {
    data.spaces = [
      { scopeKey: 'S-law', name: '법무팀', managers: [], memberCount: 3, myStatus: 'rejected', myRequest: request('rejected'), canRequest: true },
    ]
    const html = render()
    expect(html).toContain('거절됨')
    expect(html).toContain('김관리 님')
    expect(html).toContain('>다시 요청<')
  })

  it('숨긴 공간은 거절된 뒤 다시 요청할 수 없다', () => {
    data.spaces = [
      { scopeKey: 'S-law', name: '법무팀', managers: [], memberCount: 3, myStatus: 'rejected', myRequest: request('rejected'), canRequest: false },
    ]
    expect(render()).not.toContain('>다시 요청<')
  })

  it('최고관리자는 요청하지 않고 바로 들어가고, 어느 공간이든 눌러 본다', () => {
    auth.isSuperAdmin = true
    const html = render()
    expect(html).not.toContain('>들어가기 요청<')
    expect(html.match(/>들어가기</g)).toHaveLength(2)
    expect(html).toContain('href="/spaces/S-sales"')
  })

  it('공간을 불러오지 못하면 찾을 공간이 없다고 하지 않고 다시 시도하게 한다', () => {
    data.error = { status: 500, code: 'INTERNAL_ERROR', message: '서버 처리 중 문제가 발생했습니다.' }
    const html = render()
    expect(html).toContain('목록을 불러오지 못했습니다.')
    expect(html).toContain('다시 시도')
    expect(html).not.toContain('아직 찾을 수 있는 공간이 없습니다')
  })

  it('열면 화면에 나온 공간 목록을 보고 내 요청의 결과를 본 것으로 적는다', () => {
    seen.count = 0
    render()
    expect(seen.count).toBe(1)
    // 목록이 결과를 담아 나왔는지는 그 조회 상태로 판단한다.
    expect(seen.list).toMatchObject({ data: data.spaces, isSuccess: true })
  })
  it('좁은 화면에서는 관리자·인원·내 상태를 공간 이름 아래에 쌓고 단추는 옆에 남겨 옆으로 밀지 않아도 보인다', () => {
    const html = render()
    expect(html).not.toMatch(/class="[^"]*(?<![\w:-])min-w-\[700px\]/)
    expect(html).toMatch(/<div class="[^"]*sm:hidden[^"]*">.*관리자.*인원.*내 상태.*요청함/)
    expect(html.match(/>들어가기 요청</g)).toHaveLength(1)
  })
})

// 공간과 구성원을 불러오지 못하면 「볼 수 없는 공간」이나 「아무도 없다」고 하지 않는다.
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter, Route, Routes } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const FAILURE = vi.hoisted(() => ({ status: 500, code: 'INTERNAL_ERROR', message: '서버 처리 중 문제가 발생했습니다.' }))
const state = vi.hoisted(() => ({ spaces: null, members: null }))
const SPACE = { scopeKey: 'S-hr', name: '인사 규정', memberCount: 1, managerCount: 1, myRole: 'member' }
const failed = { data: undefined, isLoading: false, isError: true, error: FAILURE, refetch: async () => {} }
vi.mock('@/hooks/useAuth', () => ({
  useAuth: () => ({ user: { userId: '1' }, isSuperAdmin: false, canManageSpace: () => false }),
}))
vi.mock('@/components/ui/toast/useToast', () => ({ useToast: () => ({}) }))
vi.mock('@/features/notice/useNotices', () => ({ useNotices: () => ({ data: undefined }) }))
vi.mock('../queries', () => {
  const mutation = () => ({ mutate: () => {}, isPending: false })
  return {
    useSpaces: () => state.spaces,
    useSpaceMembers: () => state.members,
    useCreateSpace: mutation,
    usePutSpaceMember: mutation,
    useRemoveSpaceMember: mutation,
    useRenameSpace: mutation,
    useDeleteSpace: mutation,
    useJoinRequests: () => ({ data: [] }),
    useApproveJoinRequest: mutation,
    useRejectJoinRequest: mutation,
    useSetSpaceHidden: mutation,
  }
})

import SpaceListPage from './SpaceListPage'
import SpaceDetailPage from './SpaceDetailPage'

const renderList = () => renderToStaticMarkup(<MemoryRouter><SpaceListPage /></MemoryRouter>)
const renderDetail = () =>
  renderToStaticMarkup(
    <MemoryRouter initialEntries={['/spaces/S-hr']}>
      <Routes>
        <Route path="/spaces/:scopeKey" element={<SpaceDetailPage />} />
      </Routes>
    </MemoryRouter>,
  )

beforeEach(() => {
  state.spaces = failed
  state.members = { data: [], isLoading: false }
})

describe('공간을 불러오지 못했을 때', () => {
  it('공간 목록은 불러오지 못했다고 알리고 다시 시도하게 한다', () => {
    const html = renderList()
    expect(html).toContain('목록을 불러오지 못했습니다.')
    expect(html).toContain('다시 시도')
  })

  it('공간 화면은 「볼 수 없는 공간」이라고 하지 않고 다시 시도와 공간 목록으로 가는 길을 준다', () => {
    const html = renderDetail()
    expect(html).not.toContain('볼 수 없는 공간입니다')
    expect(html).toContain('공간을 불러오지 못했습니다.')
    expect(html).toContain('다시 시도')
    expect(html).toContain('href="/spaces"')
  })

  it('구성원을 불러오지 못했으면 아무도 없다고 하지 않는다', () => {
    state.spaces = { data: [SPACE], isLoading: false }
    state.members = failed
    const html = renderDetail()
    expect(html).toContain('목록을 불러오지 못했습니다.')
    expect(html).not.toContain('아직 들어온 사람이 없습니다')
  })
})

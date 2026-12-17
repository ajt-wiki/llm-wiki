import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter, Route, Routes } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import SpaceDetailPage from './SpaceDetailPage'

const auth = vi.hoisted(() => ({ isSuperAdmin: false, manages: false }))
vi.mock('@/hooks/useAuth', () => ({
  useAuth: () => ({ user: { userId: '1' }, isSuperAdmin: auth.isSuperAdmin, canManageSpace: () => auth.manages }),
}))
vi.mock('@/components/ui/toast/useToast', () => ({ useToast: () => ({}) }))
vi.mock('../queries', () => {
  const mutation = () => ({ mutate: () => {}, isPending: false })
  return {
    useSpaces: () => ({
      data: [{ scopeKey: 'S-hr', name: '인사 규정', memberCount: 1, managerCount: 1, myRole: 'member' }],
      isLoading: false,
    }),
    useSpaceMembers: () => ({
      data: [{ userId: '2', name: '최서연', email: 'a@ajt.co.kr', role: 'member', joinedAt: '2025-07-01T00:00:00Z' }],
      isLoading: false,
    }),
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
})

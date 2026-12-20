import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter, Route, Routes } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import WikiPage from './WikiPage'

const state = vi.hoisted(() => ({ spaces: [], lists: {} }))
vi.mock('../queries', () => ({
  useWikiSpaces: () =>
    state.spaces
      ? { data: state.spaces, isSuccess: true }
      : { data: undefined, isError: true, error: { status: 500 }, refetch: async () => {} },
  useWiki: () => ({ data: undefined, isPending: false }),
  useWikis: (filters, { enabled = true } = {}) => ({ data: enabled ? state.lists[filters.scopeKey] : undefined }),
}))
vi.mock('@/hooks/useAuth', () => ({ useAuth: () => ({ canManageSpace: () => false }) }))
vi.mock('../components/WikiNavSidebar', () => ({ default: ({ scopeKey }) => <nav data-scope={scopeKey} /> }))
vi.mock('../components/WikiDetail', () => ({ default: () => null }))
vi.mock('../components/WikiAgentChat', () => ({ default: () => null }))
vi.mock('@/features/document/components/SpaceUploadDialog', () => ({ default: () => null }))
vi.mock('react-router-dom', async (importOriginal) => ({
  ...(await importOriginal()),
  Navigate: ({ to, replace }) => <i data-navigate={to} data-replace={String(Boolean(replace))} />,
}))

const render = () =>
  renderToStaticMarkup(
    <MemoryRouter initialEntries={['/wiki']}>
      <Routes>
        <Route path="/wiki" element={<WikiPage />} />
      </Routes>
    </MemoryRouter>,
  )

beforeEach(() => {
  state.spaces = [
    { scopeKey: 'ALL', name: '전체 공개', wikiCount: 0 },
    { scopeKey: 'S-hr', name: '인사 규정', wikiCount: 2 },
  ]
  state.lists = { 'S-hr': { items: [{ wikiId: '101', title: '휴가 규정' }], totalCount: 2 } }
})

describe('위키 화면 첫 진입', () => {
  it('첫 공간이 비어 있으면 위키가 있는 공간을 연다', () => {
    expect(render()).toContain('data-scope="S-hr"')
  })

  it('그 공간의 첫 위키로 넘어가되 뒤로 가기 기록을 남기지 않는다', () => {
    expect(render()).toContain('data-navigate="/wiki/101" data-replace="true"')
  })

  it('어느 공간에도 위키가 없으면 자료를 올리는 길을 준다', () => {
    state.spaces = state.spaces.map((space) => ({ ...space, wikiCount: 0 }))
    state.lists = {}
    const html = render()
    expect(html).toContain('이 공간에는 아직 위키가 없습니다')
    expect(html).toContain('자료 올리기')
    expect(html).not.toContain('data-navigate')
  })

  it('공간을 불러오지 못했으면 빈 화면으로 두지 않고 다시 시도하게 한다', () => {
    state.spaces = null
    state.lists = {}
    const html = render()
    expect(html).toContain('위키를 불러오지 못했습니다.')
    expect(html).toContain('다시 시도')
  })
})

import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'

const state = vi.hoisted(() => ({ list: null }))
vi.mock('../queries', () => ({
  useWikiSpaces: () => ({ data: [{ scopeKey: 'S-hr', name: '인사 규정' }] }),
  useWikiCategories: () => ({ data: [] }),
  useWikis: (filters, { enabled }) => (enabled && !filters.keyword ? state.list : { data: undefined }),
}))

import WikiNavSidebar from './WikiNavSidebar'

const render = () =>
  renderToStaticMarkup(
    <MemoryRouter>
      <WikiNavSidebar scopeKey="S-hr" onScopeChange={() => {}} onSelectWiki={() => {}} />
    </MemoryRouter>,
  )

beforeEach(() => {
  state.list = { data: { items: [], totalCount: 0 }, isLoading: false }
})

describe('위키 목록', () => {
  it('정말 비었으면 이 공간에 위키가 없다고 한다', () => {
    expect(render()).toContain('이 공간에는 아직 위키가 없습니다.')
  })

  it('불러오지 못했으면 위키가 없다고 하지 않고 다시 시도하게 한다', () => {
    state.list = { data: undefined, isLoading: false, isError: true, error: { status: 500 }, refetch: async () => {} }
    const html = render()
    expect(html).toContain('위키 목록을 불러오지 못했습니다.')
    expect(html).toContain('다시 시도')
    expect(html).not.toContain('아직 위키가 없습니다')
  })
})

import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it } from 'vitest'
import SpaceTable from './SpaceTable'

const render = (space) =>
  renderToStaticMarkup(
    <MemoryRouter>
      <SpaceTable
        spaces={[{ scopeKey: 'S-hr', name: '인사 규정', memberCount: 3, managerCount: 2, myRole: 'manager', ...space }]}
      />
    </MemoryRouter>,
  )

describe('SpaceTable', () => {
  it('공간 이름을 누르면 구성원을 본다', () => {
    const html = render()
    expect(html).toContain('href="/spaces/S-hr"')
    expect(html).toContain('3명')
    expect(html).toContain('공간 관리자')
  })

  it('전체 공개는 모두가 들어가 있어 구성원 화면이 없다', () => {
    const html = render({ scopeKey: 'ALL', name: '전체 공개', memberCount: null, managerCount: 0, myRole: null })
    expect(html).not.toContain('href=')
    expect(html).toContain('모든 사람')
    // 승인은 최고관리자가 하므로 관리자가 없다고 알리지 않는다.
    expect(html).not.toContain('관리자 없음')
  })

  it('전체 공개는 최고관리자만 고치므로 내 역할에도 그렇게 적는다', () => {
    const all = { scopeKey: 'ALL', name: '전체 공개', memberCount: null, managerCount: 0, myRole: null }
    expect(render({ ...all, canManage: true })).not.toContain('보기')
    expect(render({ ...all, canManage: false })).toContain('보기')
  })

  it('기다리는 들어가기 요청이 있으면 공간 이름 아래에 알린다', () => {
    expect(render({ joinRequestCount: 2 })).toContain('들어가기 요청 2건')
    expect(render({ joinRequestCount: 0 })).not.toContain('들어가기 요청')
  })

  it('승인할 사람이 없는 공간과 들어가 있지 않은 공간을 알린다', () => {
    const html = render({ managerCount: 0, myRole: null })
    expect(html).toContain('관리자 없음')
    expect(html).toContain('들어가 있지 않음')
  })
  it('좁은 화면에서는 옆으로 밀지 않고 내 역할을 공간 이름 아래에 쌓는다', () => {
    const html = render()
    expect(html).not.toMatch(/class="[^"]*(?<![\w:-])min-w-\[640px\]/)
    expect(html).toMatch(/<div class="[^"]*sm:hidden[^"]*">.*내 역할.*공간 관리자/)
  })
})

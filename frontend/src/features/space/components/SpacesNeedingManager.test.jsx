import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it } from 'vitest'
import SpacesNeedingManager from './SpacesNeedingManager'

const render = (spaces) =>
  renderToStaticMarkup(
    <MemoryRouter>
      <SpacesNeedingManager spaces={spaces} />
    </MemoryRouter>,
  )

describe('SpacesNeedingManager', () => {
  it('관리자를 정해야 할 공간마다 그 공간으로 가는 길과 승인 대기 수를 보여 준다', () => {
    const html = render([
      { scopeKey: 'S-hr', name: '인사 규정', pendingCount: 3 },
      { scopeKey: 'S-dev', name: '개발팀', pendingCount: 1 },
    ])
    expect(html).toContain('role="alert"')
    expect(html).toContain('href="/spaces/S-hr"')
    expect(html).toContain('인사 규정')
    expect(html).toContain('승인 대기 3건')
    expect(html).toContain('href="/spaces/S-dev"')
    expect(html).toContain('승인 대기 1건')
  })

  it('막힌 공간이 없으면 아무것도 보이지 않는다', () => {
    expect(render([])).toBe('')
  })
})

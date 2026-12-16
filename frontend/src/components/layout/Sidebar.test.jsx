import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { afterEach, describe, expect, it, vi } from 'vitest'
import Sidebar from './Sidebar'

vi.mock('@/hooks/useAuth', () => ({
  useAuth: () => ({ logout: vi.fn(), isSuperAdmin: true, managesAnySpace: true }),
}))

const review = vi.hoisted(() => ({ count: 0 }))
vi.mock('@/features/document/usePendingReviewCount', () => ({
  usePendingReviewCount: () => review.count,
}))

const render = (props) =>
  renderToStaticMarkup(
    <MemoryRouter initialEntries={['/wiki']}>
      <Sidebar collapsible {...props} />
    </MemoryRouter>,
  )

const saved = (values) =>
  vi.stubGlobal('localStorage', { getItem: (key) => values[key] ?? null, setItem: () => {} })

afterEach(() => {
  review.count = 0
  vi.unstubAllGlobals()
})

describe('Sidebar', () => {
  it('처음 들어온 사람에게는 메뉴 이름이 보이게 펼쳐서 시작한다', () => {
    saved({})
    const html = render()
    expect(html).toContain('회사 설정')
    expect(html).toContain('사이드바 접기')
  })

  it('예전 화면이 저절로 저장해 둔 값은 사용자가 고른 것으로 치지 않는다', () => {
    saved({ 'sidebar-expanded': 'false' })
    expect(render()).toContain('사이드바 접기')
  })

  it('본문이 넓어야 하는 화면에서는 접어서 시작한다', () => {
    saved({})
    expect(render({ compact: true })).toContain('사이드바 펼치기')
  })

  it('사용자가 직접 고른 상태가 화면 기본값보다 먼저다', () => {
    saved({ 'sidebar-collapsed': 'true' })
    expect(render()).toContain('사이드바 펼치기')
    saved({ 'sidebar-collapsed': 'false' })
    expect(render({ compact: true })).toContain('사이드바 접기')
  })

  it('접혀 있어도 메뉴 이름을 화면 낭독기가 읽을 수 있다', () => {
    saved({ 'sidebar-collapsed': 'true' })
    expect(render()).toContain('aria-label="자료 승인"')
  })

  it('승인을 기다리는 자료가 있으면 「자료 승인」 옆에 개수를 적는다', () => {
    saved({})
    review.count = 3
    expect(render()).toContain('자료 승인</span><span class="sr-only">, 기다리는 자료</span>')
    expect(render()).toMatch(/>3<\/span>/)
  })

  it('기다리는 자료가 없으면 숫자를 적지 않는다', () => {
    saved({})
    expect(render()).not.toContain('기다리는 자료')
  })
})

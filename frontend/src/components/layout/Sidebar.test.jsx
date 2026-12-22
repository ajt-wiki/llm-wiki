import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { afterEach, describe, expect, it, vi } from 'vitest'
import Sidebar from './Sidebar'

vi.mock('@/hooks/useAuth', () => ({
  useAuth: () => ({ logout: vi.fn(), isSuperAdmin: true, managesAnySpace: true }),
}))

const waiting = vi.hoisted(() => ({ counts: {} }))
vi.mock('./useWaitingCounts', () => ({ useWaitingCounts: () => waiting.counts }))

const render = (props) =>
  renderToStaticMarkup(
    <MemoryRouter initialEntries={['/wiki']}>
      <Sidebar collapsible {...props} />
    </MemoryRouter>,
  )

const saved = (values) =>
  vi.stubGlobal('localStorage', { getItem: (key) => values[key] ?? null, setItem: () => {} })

afterEach(() => {
  waiting.counts = {}
  vi.unstubAllGlobals()
})

describe('Sidebar', () => {
  it('직접 접지 않았으면 위키에서도 메뉴 이름이 보이게 펼쳐 둔다', () => {
    saved({})
    const html = render()
    expect(html).toContain('회사 설정')
    expect(html).toContain('사이드바 접기')
  })

  it('예전 화면이 저절로 저장해 둔 값은 사용자가 고른 것으로 치지 않는다', () => {
    saved({ 'sidebar-expanded': 'false' })
    expect(render()).toContain('사이드바 접기')
  })

  it('사용자가 접어 둔 상태는 다음에도 접혀 있다', () => {
    saved({ 'sidebar-collapsed': 'true' })
    expect(render()).toContain('사이드바 펼치기')
  })

  it('지금 보는 메뉴는 오른쪽 모서리를 둥글리지 않아 본문과 이어진다', () => {
    saved({})
    const tab = render().match(/<a[^>]*href="\/wiki"[^>]*>/)[0]
    expect(tab).toContain('nav-tab')
    expect(tab).not.toContain('rounded-lg')
  })

  it('접혀 있어도 메뉴 이름을 화면 낭독기가 읽을 수 있다', () => {
    saved({ 'sidebar-collapsed': 'true' })
    expect(render()).toContain('aria-label="자료 승인"')
  })

  it('처리를 기다리는 일이 있는 메뉴마다 개수를 적는다', () => {
    saved({})
    waiting.counts = { '/admin/reviews': 3, '/admin/inquiries': 5 }
    const html = render()
    expect(html).toContain('자료 승인</span><span class="sr-only">, 기다리는 일</span>')
    expect(html).toMatch(/>3<\/span>/)
    expect(html).toContain('담당 문의</span><span class="sr-only">, 기다리는 일</span>')
    expect(html).toMatch(/>5<\/span>/)
  })

  it('접어 두어도 기다리는 일이 있는지 알 수 있다', () => {
    saved({ 'sidebar-collapsed': 'true' })
    waiting.counts = { '/admin/reviews': 3 }
    expect(render()).toContain('aria-label="자료 승인, 기다리는 일 3"')
  })

  it('다 세지 못한 숫자는 「+」를 붙여 적는다', () => {
    saved({})
    waiting.counts = { '/admin/reviews': '100+' }
    expect(render()).toMatch(/>100\+<\/span>/)
    saved({ 'sidebar-collapsed': 'true' })
    expect(render()).toContain('aria-label="자료 승인, 기다리는 일 100+"')
  })

  it('기다리는 일이 없으면 숫자를 적지 않는다', () => {
    saved({})
    expect(render()).not.toContain('기다리는 일')
  })

  it('직원에게는 문의에 온 답과 반려된 자료를 알린다', () => {
    saved({})
    waiting.counts = { '/inquiries': 1, '/my-documents': 2 }
    const html = render()
    expect(html).toContain('문의하기</span><span class="sr-only">, 새 답변</span>')
    expect(html).toContain('내 자료</span><span class="sr-only">, 반려된 자료</span>')
    saved({ 'sidebar-collapsed': 'true' })
    expect(render()).toContain('aria-label="내 자료, 반려된 자료 2"')
  })
})

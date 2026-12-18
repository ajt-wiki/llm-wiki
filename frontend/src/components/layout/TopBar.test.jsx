import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it, vi } from 'vitest'
import TopBar from './TopBar'

vi.mock('@/hooks/useAuth', () => ({
  useAuth: () => ({ user: { name: '김관리', department: { name: '인사팀' } }, role: 'super_admin' }),
}))

const render = (path) =>
  renderToStaticMarkup(
    <MemoryRouter initialEntries={[path]}>
      <TopBar onOpenNav={() => {}} />
    </MemoryRouter>,
  )

describe('TopBar', () => {
  it('어느 화면에서나 찾을 수 있게 찾기 칸을 둔다', () => {
    const html = render('/admin/documents/source')
    expect(html).toContain('placeholder="찾거나 물어보기"')
    expect(html).toContain('문서 관리</h1>')
  })

  it('위키 화면에서는 위키 이름이 제목이라 윗줄은 제목으로 두지 않는다', () => {
    expect(render('/wiki/101')).not.toContain('<h1')
  })

  it('찾은 결과 화면에서는 방금 찾은 말을 칸에 그대로 둔다', () => {
    expect(render('/search?q=%EC%97%B0%EC%B0%A8')).toContain('value="연차"')
  })

  it('홈에는 가운데에 큰 찾기 칸이 있어 제목과 작은 찾기 칸을 두지 않는다', () => {
    const html = render('/')
    expect(html).not.toContain('찾거나 물어보기')
    expect(html).not.toContain('<h1')
    expect(html).toContain('김관리')
  })
})

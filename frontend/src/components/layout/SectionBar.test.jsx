import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it } from 'vitest'
import { SectionTabs } from './SectionBar'

const render = (element, path = '/admin/users') =>
  renderToStaticMarkup(<MemoryRouter initialEntries={[path]}>{element}</MemoryRouter>)

describe('SectionTabs', () => {
  it('화면을 오가는 탭은 주소로 잇고 지금 보는 화면을 알린다', () => {
    const html = render(
      <SectionTabs
        label="직원 화면"
        tabs={[
          { to: '/admin/users', label: '직원', count: 8 },
          { to: '/admin/signup-requests', label: '가입 신청', count: 6 },
        ]}
      />,
    )
    expect(html).toContain('href="/admin/signup-requests"')
    expect(html).toMatch(/<a(?=[^>]*aria-current="page")(?=[^>]*href="\/admin\/users")/)
    expect(html).toContain('8')
  })

  it('목록을 거르는 탭은 단추이고 고른 것을 알린다', () => {
    const html = render(
      <SectionTabs
        label="문의 거르기"
        value="unresolved"
        onChange={() => {}}
        tabs={[
          { value: 'unresolved', label: '미처리', count: 5 },
          { value: 'resolved', label: '처리 완료', count: 0 },
        ]}
      />,
    )
    expect(html).toMatch(/aria-pressed="true"[^>]*>미처리/)
    expect(html).toMatch(/aria-pressed="false"[^>]*>처리 완료/)
    // 0개도 개수다. 비워 두면 아직 세는 중인지 없는지 알 수 없다.
    expect(html).toMatch(/처리 완료<span[^>]*>0</)
  })

  it('아직 세지 못한 탭에는 개수를 적지 않는다', () => {
    const html = render(
      <SectionTabs label="문의 거르기" value="a" onChange={() => {}} tabs={[{ value: 'a', label: '전체' }]} />,
    )
    expect(html).not.toContain('undefined')
    expect(html).toMatch(/전체<\/button>/)
  })
})

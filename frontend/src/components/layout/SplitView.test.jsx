import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it } from 'vitest'
import { SplitList } from './SplitView'

const row = (id, title) => ({ id, title })
const render = (props) =>
  renderToStaticMarkup(
    <SplitList itemKey="id" selectedKey="2" onSelect={() => {}} render={(item) => ({ title: item.title, detail: null })} {...props} />,
  )

describe('왼쪽 목록', () => {
  it('묶음을 주면 묶음마다 이름과 개수를 그 줄들보다 먼저 보인다', () => {
    const html = render({
      groups: [
        { key: 'S_dev', label: '개발팀', mark: <i data-mark="dev" />, items: [row('2', '배포절차.md')] },
        { key: 'S_hr', label: '인사 규정', items: [row('1', '취업규칙.pdf'), row('3', '연차.docx')] },
      ],
    })
    const headings = [...html.matchAll(/<h3[^>]*>(.*?)<\/h3>/g)].map((match) => match[1].replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' ').trim())
    expect(headings).toEqual(['개발팀 1', '인사 규정 2'])
    expect(html.indexOf('개발팀')).toBeLessThan(html.indexOf('배포절차.md'))
    expect(html.indexOf('배포절차.md')).toBeLessThan(html.indexOf('인사 규정'))
    expect(html).toContain('data-mark="dev"')
    expect(html.match(/<button/g)).toHaveLength(3)
    // 좁은 화면에서 묶음마다 따로 밀리지 않게 스크롤 상자는 하나다.
    expect(html.match(/max-h-48/g)).toHaveLength(1)
  })

  it('이름 없는 묶음 하나면 제목 없이 줄만 보인다', () => {
    const html = render({ groups: [{ key: null, label: null, items: [row('1', '취업규칙.pdf'), row('2', '배포절차.md')] }] })
    expect(html).not.toContain('<h3')
    expect(html.match(/<button/g)).toHaveLength(2)
  })

  it('묶음 없이 줄만 주면 지금처럼 그린다', () => {
    const html = render({ items: [row('1', '취업규칙.pdf'), row('2', '배포절차.md')] })
    expect(html).not.toContain('<h3')
    expect(html).toContain('aria-current="true"')
    expect(html.match(/<button/g)).toHaveLength(2)
  })

  it('줄 앞에 둘 것(leading)을 주면 고르는 단추 밖, 같은 줄 앞에 둔다', () => {
    const html = render({
      items: [row('1', '취업규칙.pdf'), row('2', '배포절차.md')],
      leading: (item) => <input type="checkbox" aria-label={`${item.title} 고르기`} />,
    })
    expect(html.match(/type="checkbox"/g)).toHaveLength(2)
    // 단추 안에 넣으면 누를 때 그 자료가 열려 버리므로 단추보다 앞에 따로 둔다.
    expect(html).not.toMatch(/<button[^>]*>(?:(?!<\/button>).)*type="checkbox"/)
    expect(html.indexOf('취업규칙.pdf 고르기')).toBeLessThan(html.indexOf('<button'))
  })
})

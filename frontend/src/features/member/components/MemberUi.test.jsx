import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it } from 'vitest'
import { MemberSpaces } from './MemberUi'

const spaces = ['인사팀', '개발팀', '영업팀', '재무팀', '총무팀'].map((name, index) => ({
  scopeKey: `S-${index}`,
  name,
  role: name === '재무팀' ? 'manager' : 'member',
}))
const names = (html) => [...html.matchAll(/<span class="truncate[^>]*>([^<]*)<\/span>/g)].map((match) => match[1])

describe('MemberSpaces', () => {
  it('공간이 많으면 몇 개만 적고 나머지는 수로 적는다 — 관리하는 공간이 먼저다', () => {
    const html = renderToStaticMarkup(<MemberSpaces spaces={spaces} limit={3} />)
    expect(names(html)).toEqual(['재무팀', '인사팀', '개발팀'])
    expect(html).toContain('외 2개')
    expect(html).toContain('title="영업팀, 총무팀"')
  })

  it('한 사람을 보는 화면에서는 모두 적는다', () => {
    const html = renderToStaticMarkup(<MemberSpaces spaces={spaces} />)
    expect(names(html)).toHaveLength(5)
    expect(html).not.toContain('외 ')
  })

  it('하나만 남으면 수 대신 이름을 적는다', () => {
    const html = renderToStaticMarkup(<MemberSpaces spaces={spaces.slice(0, 4)} limit={3} />)
    expect(names(html)).toHaveLength(4)
  })
})

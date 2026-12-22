import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it } from 'vitest'
import WikiSpaceEmpty from './WikiSpaceEmpty'

const spaces = [
  { scopeKey: 'ALL', name: '전체 공개', wikiCount: 0 },
  { scopeKey: 'S-hr', name: '인사 규정', wikiCount: 2 },
  { scopeKey: 'S-dev', name: '개발팀', wikiCount: 5 },
]

describe('빈 공간 안내', () => {
  it('위키가 있는 다른 공간을 눌러 옮겨 갈 수 있게 적는다', () => {
    const html = renderToStaticMarkup(
      <WikiSpaceEmpty spaces={spaces} scopeKey="ALL" onPickSpace={() => {}} onUpload={() => {}} />,
    )
    expect(html).toContain('이 공간에는 아직 위키가 없습니다')
    expect(html).toMatch(/<button[^>]*>.*인사 규정.*<\/button>/)
    expect(html).toContain('개발팀')
    expect(html).toContain('자료 올리기')
  })

  it('위키가 있는 공간이 없으면 다른 공간을 적지 않는다', () => {
    const html = renderToStaticMarkup(
      <WikiSpaceEmpty spaces={[spaces[0]]} scopeKey="ALL" onPickSpace={() => {}} onUpload={() => {}} />,
    )
    expect(html).not.toContain('위키가 있는 공간')
  })
})

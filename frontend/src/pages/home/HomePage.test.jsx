import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import HomePage from './HomePage'

const data = vi.hoisted(() => ({ wikis: undefined, schedules: undefined, spaces: [] }))
vi.mock('@/features/wiki/queries', () => ({
  useWikis: () => ({ data: data.wikis, isLoading: !data.wikis }),
  useWikiSpaces: () => ({ data: data.spaces }),
}))
vi.mock('@/features/schedule/useSchedules', () => ({
  useSchedules: () => ({ data: data.schedules, isLoading: !data.schedules }),
}))

const render = () =>
  renderToStaticMarkup(
    <MemoryRouter>
      <HomePage />
    </MemoryRouter>,
  )

beforeEach(() => {
  data.wikis = { items: [] }
  data.schedules = []
  data.spaces = [{ scopeKey: 'S-hr', name: '인사 규정' }]
})

describe('HomePage', () => {
  it('찾기 칸이 먼저 나오고 최근에 바뀐 위키로 바로 갈 수 있다', () => {
    data.wikis = {
      items: [{ wikiId: '101', title: '휴가 규정', scopeKey: 'S-hr', updatedAt: new Date().toISOString() }],
    }
    const html = render()
    expect(html.indexOf('무엇이 궁금하세요?')).toBeLessThan(html.indexOf('휴가 규정'))
    expect(html).toContain('href="/wiki/101"')
    expect(html.replace(/<[^>]+>/g, '')).toContain('인사 규정, ')
  })

  it('위키가 하나도 없는 회사에는 자료를 올리는 곳을 알려 준다', () => {
    const html = render()
    expect(html).toContain('아직 위키가 없습니다')
    expect(html).toContain('href="/my-documents"')
  })

  it('일정을 누르면 달력의 그날로 간다', () => {
    const start = new Date(Date.now() + 60_000)
    data.schedules = [{ id: '1', title: '전사 회의', start, end: start }]
    const html = render()
    expect(html).toContain('전사 회의')
    expect(html).toMatch(/href="\/calendar\?date=\d{4}-\d{2}-\d{2}"/)
  })
})

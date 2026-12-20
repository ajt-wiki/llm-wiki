import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import HomePage from './HomePage'

const data = vi.hoisted(() => ({ wikis: undefined, schedules: undefined, spaces: [], failed: {} }))
const FAILURE = { status: 500, code: 'INTERNAL_ERROR' }
const result = (value, failed) =>
  failed
    ? { data: undefined, isLoading: false, isError: true, error: FAILURE, refetch: async () => {} }
    : { data: value, isLoading: !value }
vi.mock('@/features/wiki/queries', () => ({
  useWikis: () => result(data.wikis, data.failed.wikis),
  useWikiSpaces: () => ({ data: data.spaces }),
}))
vi.mock('@/features/schedule/useSchedules', () => ({
  useSchedules: () => result(data.schedules, data.failed.schedules),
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
  data.failed = {}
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

  it('최근 위키를 불러오지 못했으면 위키가 없다고 하지 않고 다시 시도하게 한다', () => {
    data.failed.wikis = true
    const html = render()
    expect(html).toContain('위키를 불러오지 못했습니다.')
    expect(html).toContain('다시 시도')
    expect(html).not.toContain('아직 위키가 없습니다')
  })

  it('일정을 불러오지 못했으면 남은 일정이 없다고 하지 않는다', () => {
    data.failed.schedules = true
    const html = render()
    expect(html).toContain('일정을 불러오지 못했습니다.')
    expect(html).not.toContain('이번 주에 남은 일정이 없습니다')
  })
})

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
const work = vi.hoisted(() => ({ items: [] }))
vi.mock('@/components/layout/useWaitingCounts', () => ({ useWaitingWork: () => work.items }))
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
  work.items = []
})

const item = (key, label, count, to, more) => ({ key, label, count, to, error: null, refetch: async () => {}, ...more })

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
  it('관리자에게 기다리는 일이 있으면 찾기 칸 아래에 종류마다 개수를 적고 누르면 처리하는 곳으로 간다', () => {
    work.items = [
      item('reviews', '승인을 기다리는 자료', 7, '/admin/reviews'),
      item('joinRequests', '들어가기 요청', 2, '/spaces'),
      item('inquiries', '답을 기다리는 문의', 0, '/admin/inquiries'),
    ]
    const html = render()
    const text = html.replace(/<[^>]+>/g, '')
    expect(text).toContain('처리할 일')
    expect(text).toContain('승인을 기다리는 자료 7건')
    expect(html).toContain('href="/admin/reviews"')
    expect(text).toContain('들어가기 요청 2건')
    expect(html).toContain('href="/spaces"')
    // 0건인 일은 적지 않는다.
    expect(text).not.toContain('답을 기다리는 문의')
    expect(html.indexOf('무엇이 궁금하세요?')).toBeLessThan(html.indexOf('처리할 일'))
    expect(html.indexOf('처리할 일')).toBeLessThan(html.indexOf('최근에 바뀐 위키'))
  })

  it('한 번에 다 세지 못한 일은 정확한 수인 것처럼 적지 않고 「이상」을 붙인다', () => {
    work.items = [item('reviews', '승인을 기다리는 자료', 100, '/admin/reviews', { more: true })]
    const text = render().replace(/<[^>]+>/g, '')
    expect(text).toContain('승인을 기다리는 자료 100건 이상')
  })

  it('처리할 일이 없으면(직원, 모두 0건) 홈은 그대로다', () => {
    expect(render()).not.toContain('처리할 일')
    work.items = [item('reviews', '승인을 기다리는 자료', 0, '/admin/reviews')]
    expect(render()).not.toContain('처리할 일')
  })

  it('개수를 불러오지 못한 일은 0건이라 하지 않고 불러오지 못했다고 알려 다시 시도하게 한다', () => {
    work.items = [
      item('reviews', '승인을 기다리는 자료', undefined, '/admin/reviews', { error: FAILURE }),
      item('inquiries', '답을 기다리는 문의', 0, '/admin/inquiries'),
    ]
    const text = render().replace(/<[^>]+>/g, '')
    expect(text).toContain('처리할 일')
    expect(text).toContain('승인을 기다리는 자료 개수를 불러오지 못했습니다.')
    expect(text).toContain('다시 시도')
    expect(text).not.toContain('0건')
  })
})

import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it, vi } from 'vitest'

// 메뉴 숫자는 화면을 오래 켜 두어도 맞아야 한다. 묻는 조건을 모아 확인한다.
const asked = vi.hoisted(() => [])
const answers = vi.hoisted(() => ({
  'me/notices': { unreadAnswerCount: 2, newRejectionCount: 1, pendingJoinRequestCount: 3, joinRequestResultCount: 1 },
}))
// 목록 조회는 첫 이름으로 답한다.
const listAnswers = vi.hoisted(() => ({
  documents: { items: [{ scopeKey: 'S-hr' }, { scopeKey: 'S-dev' }] },
  inquiries: { totalCount: 5 },
  'signup-requests': { totalCount: 1 },
  schedules: [],
}))
const failing = vi.hoisted(() => new Set())
vi.mock('@tanstack/react-query', () => ({
  useQuery: (options) => {
    asked.push(options)
    const key = options.queryKey.join('/')
    if (failing.has(key)) return { data: undefined, isError: true, error: { status: 500 }, refetch: async () => {} }
    const data = answers[key] ?? listAnswers[options.queryKey[0]]
    return { data: data && options.select ? options.select(data) : data, refetch: async () => {} }
  },
}))
// 서버로 나간 요청과 그 설정. 메뉴 숫자는 켜 둔 창에서 저절로 다시 묻는 요청이라 표시를 단다.
const sent = vi.hoisted(() => [])
vi.mock('@/api/client', async (importOriginal) => ({
  ...(await importOriginal()),
  default: {
    get: async (url, config) => {
      sent.push({ url, config })
      return { data: { items: [], totalCount: 0 } }
    },
  },
}))
vi.mock('@/hooks/useAuth', () => ({
  useAuth: () => ({ user: { userId: '3' }, isSuperAdmin: true, managesAnySpace: true, canManageSpace: () => true }),
}))

import { BACKGROUND_HEADER } from '@/api/client'
import { useWaitingCounts, useWaitingWork } from './useWaitingCounts'

function Probe({ onCounts }) {
  onCounts(useWaitingCounts())
  return null
}

describe('useWaitingCounts', () => {
  it('직원이 기다리는 답과 반려를 메뉴 숫자로 돌려준다', () => {
    let counts
    renderToStaticMarkup(<Probe onCounts={(value) => (counts = value)} />)
    expect(counts['/inquiries']).toBe(2)
    expect(counts['/my-documents']).toBe(1)
  })

  it('「공간」에는 승인할 들어가기 요청과 아직 보지 않은 내 요청의 결과를 더해 적는다', () => {
    let counts
    renderToStaticMarkup(<Probe onCounts={(value) => (counts = value)} />)
    expect(counts['/spaces']).toBe(4)
  })

  it('모든 메뉴 숫자는 1분마다, 그리고 창으로 돌아올 때 다시 묻는다', () => {
    asked.length = 0
    renderToStaticMarkup(<Probe onCounts={() => {}} />)
    expect(asked.length).toBeGreaterThanOrEqual(5)
    for (const options of asked) {
      expect(options, String(options.queryKey)).toMatchObject({ refetchInterval: 60_000, refetchOnWindowFocus: true })
    }
  })

  it('이미 받은 숫자를 다시 묻는 요청에는 저절로 묻는다는 표시를 달아 로그인을 늘리지 않게 한다', async () => {
    asked.length = 0
    renderToStaticMarkup(<Probe onCounts={() => {}} />)
    const cached = { getQueryState: () => ({ data: {} }) }
    const empty = { getQueryState: () => undefined }
    for (const options of asked) {
      sent.length = 0
      await options.queryFn({ client: cached, queryKey: options.queryKey })
      expect(sent[0]?.config?.headers?.[BACKGROUND_HEADER], String(options.queryKey)).toBe('1')

      // 처음 여는 것은 사람이 화면을 연 것이라 보통 요청이다.
      sent.length = 0
      await options.queryFn({ client: empty, queryKey: options.queryKey })
      expect(sent[0]?.config?.headers?.[BACKGROUND_HEADER], String(options.queryKey)).toBeUndefined()
    }
  })
  it('홈의 처리할 일은 메뉴 숫자와 같은 조회로 세어 숫자가 늘 같다', () => {
    let counts
    let work
    renderToStaticMarkup(
      <Probe
        onCounts={(value) => {
          counts = value
          work = useWaitingWork()
        }}
      />,
    )
    const byKey = Object.fromEntries(work.map((item) => [item.key, item]))
    expect(Object.keys(byKey)).toEqual(['reviews', 'joinRequests', 'inquiries', 'schedules', 'signups'])
    // 들어가기 요청은 내 요청의 결과를 빼고 승인할 것만 센다.
    expect(byKey.joinRequests).toMatchObject({ count: 3, to: '/spaces', error: null })
    expect([byKey.reviews.count, byKey.inquiries.count, byKey.schedules.count, byKey.signups.count]).toEqual([2, 5, 0, 1])
    expect(byKey.reviews).toMatchObject({ count: counts['/admin/reviews'], to: '/admin/reviews' })
    expect(byKey.inquiries).toMatchObject({ count: counts['/admin/inquiries'], to: '/admin/inquiries' })
    expect(byKey.schedules).toMatchObject({ count: counts['/admin/schedules'], to: '/admin/schedules?tab=drafts' })
    expect(byKey.signups).toMatchObject({ count: counts['/admin/users'], to: '/admin/signup-requests' })
  })

  it('승인을 기다리는 자료가 한 번에 받는 100건을 넘으면 받은 수에 「+」를 붙이고 홈에도 더 있다고 알린다', () => {
    const saved = listAnswers.documents
    listAnswers.documents = { items: Array.from({ length: 100 }, () => ({ scopeKey: 'S-hr' })), totalCount: 150 }
    let counts
    let work
    renderToStaticMarkup(
      <Probe
        onCounts={(value) => {
          counts = value
          work = useWaitingWork()
        }}
      />,
    )
    listAnswers.documents = saved
    expect(counts['/admin/reviews']).toBe('100+')
    expect(work.find((item) => item.key === 'reviews')).toMatchObject({ count: 100, more: true })
  })

  it('다 받았으면 정확한 수를 적는다', () => {
    let counts
    renderToStaticMarkup(<Probe onCounts={(value) => (counts = value)} />)
    expect(counts['/admin/reviews']).toBe(2)
  })

  it('불러오지 못한 일은 0건 대신 오류와 다시 묻는 함수를 돌려준다', () => {
    failing.add('me/notices')
    let work
    renderToStaticMarkup(<Probe onCounts={() => (work = useWaitingWork())} />)
    failing.clear()
    const joinRequests = work.find((item) => item.key === 'joinRequests')
    expect(joinRequests.count).toBeUndefined()
    expect(joinRequests.error).toMatchObject({ status: 500 })
    expect(typeof joinRequests.refetch).toBe('function')
  })
})

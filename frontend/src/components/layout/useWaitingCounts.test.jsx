import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it, vi } from 'vitest'

// 메뉴 숫자는 화면을 오래 켜 두어도 맞아야 한다. 묻는 조건을 모아 확인한다.
const asked = vi.hoisted(() => [])
const answers = vi.hoisted(() => ({ 'me/notices': { unreadAnswerCount: 2, newRejectionCount: 1 } }))
vi.mock('@tanstack/react-query', () => ({
  useQuery: (options) => {
    asked.push(options)
    return { data: answers[options.queryKey.join('/')] }
  },
}))
vi.mock('@/hooks/useAuth', () => ({
  useAuth: () => ({ user: { userId: '3' }, isSuperAdmin: true, managesAnySpace: true, canManageSpace: () => true }),
}))

import { useWaitingCounts } from './useWaitingCounts'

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

  it('모든 메뉴 숫자는 1분마다, 그리고 창으로 돌아올 때 다시 묻는다', () => {
    asked.length = 0
    renderToStaticMarkup(<Probe onCounts={() => {}} />)
    expect(asked.length).toBeGreaterThanOrEqual(5)
    for (const options of asked) {
      expect(options, String(options.queryKey)).toMatchObject({ refetchInterval: 60_000, refetchOnWindowFocus: true })
    }
  })
})

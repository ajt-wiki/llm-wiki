import { describe, expect, it, vi } from 'vitest'
import { BACKGROUND_HEADER } from '@/api/client'
import { createAiJobPollingQuery } from './useAiJobPolling'

const sent = vi.hoisted(() => [])
vi.mock('@/api/client', async (importOriginal) => ({
  ...(await importOriginal()),
  default: {
    get: async (url, config) => {
      sent.push({ url, config })
      return { data: { jobId: '42', status: 'processing' } }
    },
  },
}))

describe('AI 작업 진행 폴링 쿼리', () => {
  it('일부 성공·일부 실패 작업도 탭을 떠난 동안 최신 종료 상태를 받는다', () => {
    const query = createAiJobPollingQuery('42')

    expect(query.refetchIntervalInBackground).toBe(true)
    expect(query.refetchOnWindowFocus).toBe(true)
    expect(query.staleTime).toBe(0)
    expect(query.refetchInterval({ state: { data: { status: 'completed' } } })).toBe(false)
    expect(query.refetchInterval({ state: { data: { status: 'processing' } } })).toBe(2000)
  })

  it('진행 상황을 다시 묻는 요청에는 저절로 묻는다는 표시를 달고, 처음 열 때는 달지 않는다', async () => {
    const query = createAiJobPollingQuery('42')
    await query.queryFn({ client: { getQueryState: () => ({ data: {} }) }, queryKey: query.queryKey })
    await query.queryFn({ client: { getQueryState: () => undefined }, queryKey: query.queryKey })
    expect(sent.map((request) => request.config?.headers?.[BACKGROUND_HEADER])).toEqual(['1', undefined])
  })
})

describe('AI 작업 진행 폴링이 실패했을 때', () => {
  it('없거나 볼 수 없는 작업이면 2초마다 다시 묻지 않는다', () => {
    const query = createAiJobPollingQuery('42')
    expect(query.refetchInterval({ state: { data: undefined, error: { status: 404 } } })).toBe(false)
    expect(query.refetchInterval({ state: { data: undefined, error: { status: 403 } } })).toBe(false)
  })

  it('잠깐 실패한 것이면 계속 물어 되살아나면 바로 보인다', () => {
    const query = createAiJobPollingQuery('42')
    expect(query.refetchInterval({ state: { data: undefined, error: { status: 503 } } })).toBe(2000)
  })
})

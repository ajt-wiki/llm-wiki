import { describe, expect, it, vi } from 'vitest'
import { qk } from '@/shared/api/queryKeys'
import {
  approveCheckingSimilar,
  hasUnsettledWork,
  invalidateAfterAiJob,
  invalidateAfterCategoryChange,
  invalidateAfterReview,
  pollWhileReading,
} from './queries'
import { PENDING_REVIEWS } from './usePendingReviewCount'

// 요약 목록의 폴링 중단 판정 (S15P11B106-244).
// 화면 배지는 작업 상태가 아니라 문서 결과 상태를 그리므로, 둘 다 종료돼야 멈춘다.
const job = (status, documentStatuses) => ({
  jobId: '1',
  status,
  documentResults: documentStatuses.map((s, i) => ({ documentId: String(i), status: s })),
})

describe('hasUnsettledWork', () => {
  it('작업이 진행 중이면 계속 읽는다', () => {
    expect(hasUnsettledWork([job('processing', ['processing'])])).toBe(true)
  })

  it('작업은 끝났어도 문서가 아직 처리 중이면 계속 읽는다', () => {
    // 이 틈에 폴링을 끊어서 「처리 중」이 그대로 굳는 것이 이 티켓의 증상이다.
    expect(hasUnsettledWork([job('completed', ['processing'])])).toBe(true)
  })

  it('작업과 문서가 모두 끝나면 멈춘다', () => {
    expect(hasUnsettledWork([job('completed', ['completed'])])).toBe(false)
  })

  it('실패·취소로 끝난 것도 종료로 본다 — 영원히 읽지 않는다', () => {
    expect(hasUnsettledWork([job('failed', ['failed'])])).toBe(false)
    expect(hasUnsettledWork([job('cancelled', ['cancelled'])])).toBe(false)
  })

  it('문서가 여럿이면 하나라도 안 끝났을 때 계속 읽는다', () => {
    expect(hasUnsettledWork([job('completed', ['completed', 'parsing'])])).toBe(true)
    expect(hasUnsettledWork([job('completed', ['completed', 'failed'])])).toBe(false)
  })

  it('목록이 비었거나 문서 결과가 없으면 멈춘다', () => {
    expect(hasUnsettledWork([])).toBe(false)
    expect(hasUnsettledWork([{ jobId: '1', status: 'completed' }])).toBe(false)
  })
})

// 작업이 끝난 뒤 위키 화면이 새로고침 없이 반영되려면, 작업을 지켜본 쪽이 위키 캐시를 걷어내야 한다.
describe('invalidateAfterAiJob', () => {
  it('문서와 위키(목록·상세·스페이스·카테고리) 캐시를 모두 걷어낸다', () => {
    const invalidateQueries = vi.fn()
    invalidateAfterAiJob({ invalidateQueries })
    const keys = invalidateQueries.mock.calls.map(([arg]) => arg.queryKey)
    expect(keys).toContainEqual(qk.documents.all)
    expect(keys).toContainEqual(qk.wikis.all)
    // spaces·categories 는 `wikis` 접두 밖이라 따로 지우지 않으면 트리가 옛 구조로 남는다.
    expect(keys).toContainEqual(qk.wikis.spaces)
    expect(keys).toContainEqual(qk.wikis.categoriesAll)
  })
})

describe('invalidateAfterCategoryChange', () => {
  it('카테고리 이름을 함께 보여 주는 자료·위키 목록도 다시 읽는다', () => {
    const invalidateQueries = vi.fn()
    invalidateAfterCategoryChange({ invalidateQueries })
    const keys = invalidateQueries.mock.calls.map(([arg]) => arg.queryKey)
    expect(keys).toEqual(expect.arrayContaining([qk.documentCategories.all, qk.documents.all, qk.wikis.categoriesAll]))
  })
})

describe('pollWhileReading', () => {
  const page = (...statuses) => ({ items: statuses.map((status, index) => ({ documentId: String(index), status })) })

  it('AI가 읽는 중인 자료가 있으면 5초마다 다시 읽는다', () => {
    expect(pollWhileReading(page('completed', 'parsing'))).toBe(5000)
    expect(pollWhileReading(page('processing'))).toBe(5000)
  })

  it('다 읽었거나 기다리는 자료만 있으면 멈춘다 — 영원히 읽지 않는다', () => {
    expect(pollWhileReading(page('completed', 'failed', 'uploaded'))).toBe(false)
    expect(pollWhileReading(page())).toBe(false)
    expect(pollWhileReading(undefined)).toBe(false)
  })
})

// 승인·반려(한꺼번에 승인 포함) 뒤에 목록, 메뉴 숫자, 홈 「처리할 일」이 같은 조회라 함께 줄어야 한다.
describe('invalidateAfterReview', () => {
  it('승인 대기 목록이 든 문서 캐시와 AI 작업·활동 기록 캐시를 걷어낸다', () => {
    const invalidateQueries = vi.fn()
    invalidateAfterReview({ invalidateQueries })
    const keys = invalidateQueries.mock.calls.map(([arg]) => arg.queryKey)
    expect(keys).toContainEqual(qk.documents.all)
    expect(qk.documents.list(PENDING_REVIEWS).slice(0, qk.documents.all.length)).toEqual(qk.documents.all)
    expect(keys).toContainEqual(qk.aiJobs.all)
    expect(keys).toContainEqual(qk.activityLogs.all)
  })
})

// 하나씩 승인할 때처럼 비슷한 자료를 먼저 찾고, 이미 승인된 비슷한 자료가 있으면 승인하지 않는다.
describe('approveCheckingSimilar', () => {
  it('자료가 있는 공간에서 비슷한 자료를 찾아, 새 버전인지 정해야 하는 자료만 남기고 승인한다', async () => {
    const asked = []
    const approved = []
    const result = await approveCheckingSimilar(
      [
        { documentId: '1', scopeKey: 'S_hr', contentHash: 'h1' },
        { documentId: '2', scopeKey: 'S_dev', contentHash: 'h2' },
      ],
      {
        findSimilar: async (documentId, scopeKey) => {
          asked.push([documentId, scopeKey])
          return documentId === '2' ? [{ documentId: '9', approvalStatus: 'approved', match: 'same_name' }] : []
        },
        approve: async (documentId, contentHash) => {
          approved.push([documentId, contentHash])
          return { documentId, jobId: 'j' }
        },
      },
    )
    expect(asked).toEqual(expect.arrayContaining([['1', 'S_hr'], ['2', 'S_dev']]))
    expect(approved).toEqual([['1', 'h1']])
    expect(result.held.map((document) => document.documentId)).toEqual(['2'])
  })
})

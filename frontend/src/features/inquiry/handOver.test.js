import { describe, expect, it } from 'vitest'
import { blockedAssignees, handOverOptions, handOverPending, isPendingAssigneeError } from './handOver'

// 서버처럼 넘기면 그 사람의 대기 목록에서 빠진다.
function fakeServer(inquiries) {
  const moves = []
  return {
    moves,
    fetchPage: async ({ assigneeId, status, size }) => {
      expect(status).toBe('pending')
      const items = inquiries.filter((item) => item.assigneeId === assigneeId && item.status === 'pending')
      return { items: items.slice(0, size).map((item) => ({ inquiryId: item.id })), totalCount: items.length }
    },
    change: async (inquiryId, toId) => {
      inquiries.find((item) => item.id === inquiryId).assigneeId = toId
      moves.push([inquiryId, toId])
    },
  }
}

describe('비활성화·관리자 해제를 막는 대기 문의 넘기기', () => {
  it('맡은 사람들의 답하지 않은 문의를 모두 고른 사람에게 넘기고 몇 건인지 돌려준다', async () => {
    const server = fakeServer([
      { id: '1', assigneeId: '7', status: 'pending' },
      { id: '2', assigneeId: '7', status: 'done' },
      { id: '3', assigneeId: '8', status: 'pending' },
      { id: '4', assigneeId: '9', status: 'pending' },
    ])
    expect(await handOverPending({ fromIds: ['7', '8'], toId: '2', ...server })).toBe(2)
    expect(server.moves).toEqual([['1', '2'], ['3', '2']])
  })

  it('한 쪽에 다 담기지 않아도 끝까지 넘긴다', async () => {
    const many = Array.from({ length: 230 }, (_, index) => ({ id: String(index), assigneeId: '7', status: 'pending' }))
    expect(await handOverPending({ fromIds: ['7'], toId: '2', ...fakeServer(many) })).toBe(230)
  })

  it('넘기지 못하면 같은 일을 되풀이하지 않고 멈춘다', async () => {
    const stuck = { fetchPage: async () => ({ items: [{ inquiryId: '1' }] }), change: async () => {} }
    await expect(handOverPending({ fromIds: ['7'], toId: '2', ...stuck })).rejects.toThrow('넘기지 못한')
  })

  it('넘겨받을 사람 목록에서 넘기는 사람은 뺀다', () => {
    const candidates = [
      { assigneeId: '7', name: '김관리', managedSpaces: [{ scopeKey: 'S-hr', name: '인사' }] },
      { assigneeId: '2', name: '박대표', superAdmin: true, managedSpaces: [] },
    ]
    expect(handOverOptions(candidates, ['7'])).toEqual([{ value: '2', label: '박대표 · 최고관리자' }])
  })

  it('담당 문의 때문에 막힌 것인지 알아본다', () => {
    expect(isPendingAssigneeError({ code: 'INQUIRY_ASSIGNEE_HAS_PENDING' })).toBe(true)
    expect(isPendingAssigneeError({ code: 'LAST_SUPER_ADMIN' })).toBe(false)
    expect(isPendingAssigneeError(undefined)).toBe(false)
  })

  it('넘길 사람은 서버가 막힌 까닭으로 알려 준 사람들이다', () => {
    // 최고관리자가 들어가 있지 않은 공간은 담당자 후보 목록에 나오지 않는다. 그래서 화면이 짐작하지 않는다.
    const error = {
      code: 'INQUIRY_ASSIGNEE_HAS_PENDING',
      pendingAssignees: [
        { userId: '7', name: '김관리', pendingCount: 2 },
        { userId: '9', name: '이관리', pendingCount: 1 },
      ],
    }
    expect(blockedAssignees(error)).toEqual([
      { userId: '7', name: '김관리', pendingCount: 2 },
      { userId: '9', name: '이관리', pendingCount: 1 },
    ])
  })

  it('서버가 사람을 알려 주지 않으면 하려던 사람으로 넘기고, 다른 까닭이면 넘길 사람이 없다', () => {
    const fallback = [{ userId: '7', name: '김관리' }]
    expect(blockedAssignees({ code: 'INQUIRY_ASSIGNEE_HAS_PENDING', pendingAssignees: [] }, fallback)).toEqual(fallback)
    expect(blockedAssignees({ code: 'SPACE_PROTECTED' }, fallback)).toEqual([])
  })

  it('공간을 지울 때는 그 공간의 관리자에게 넘기지 않는다. 최고관리자는 남는다', () => {
    const candidates = [
      { assigneeId: '7', name: '김관리', managedSpaces: [] },
      { assigneeId: '8', name: '박관리', managedSpaces: [] },
      { assigneeId: '2', name: '박대표', superAdmin: true, managedSpaces: [] },
      { assigneeId: '5', name: '최관리', managedSpaces: [{ scopeKey: 'S-dev', name: '개발' }] },
    ]
    expect(handOverOptions(candidates, ['7'], ['7', '8', '2']).map((option) => option.value)).toEqual(['2', '5'])
  })
})

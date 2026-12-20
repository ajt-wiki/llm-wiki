import { describe, expect, it } from 'vitest'
import { inquiryActionsFor } from './inquiryActions'

const inquiry = (status) => ({
  status,
  author: { userId: '1', name: '홍길동' },
  assignee: { assigneeId: '3', name: '김관리' },
})

describe('문의에서 할 수 있는 일', () => {
  it('쓴 사람은 답을 받기 전까지 담당자를 바꾸거나 문의를 거둘 수 있다', () => {
    expect(inquiryActionsFor(inquiry('pending'), { userId: '1' })).toEqual({ canChangeAssignee: true, canWithdraw: true })
    expect(inquiryActionsFor(inquiry('done'), { userId: '1' })).toEqual({ canChangeAssignee: false, canWithdraw: false })
  })

  it('담당자와 최고관리자는 언제든 다른 담당자에게 넘긴다', () => {
    expect(inquiryActionsFor(inquiry('done'), { userId: '3' }).canChangeAssignee).toBe(true)
    expect(inquiryActionsFor(inquiry('done'), { userId: '9', isSuperAdmin: true }).canChangeAssignee).toBe(true)
    expect(inquiryActionsFor(inquiry('pending'), { userId: '9' })).toEqual({ canChangeAssignee: false, canWithdraw: false })
  })
})

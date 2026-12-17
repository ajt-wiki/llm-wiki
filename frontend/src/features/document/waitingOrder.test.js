import { describe, expect, it } from 'vitest'
import { inUploadOrder } from './waitingOrder'

describe('AI가 읽을 차례', () => {
  it('먼저 올린 파일이 위에 온다', () => {
    const later = { documentId: '2', uploadedAt: '2026-12-17T03:10:00Z' }
    const earlier = { documentId: '1', uploadedAt: '2026-12-17T03:00:00Z' }
    expect(inUploadOrder([later, earlier]).map((doc) => doc.documentId)).toEqual(['1', '2'])
  })

  it('공간을 고른 파일이 다른 묶음으로 옮겨 가도 줄 순서는 그대로다', () => {
    const first = { documentId: '1', uploadedAt: '2026-12-17T03:00:00Z' }
    const second = { documentId: '2', uploadedAt: '2026-12-17T03:00:01Z' }
    const before = inUploadOrder([...[first, second], ...[]])
    const after = inUploadOrder([...[second], ...[first]])
    expect(after).toEqual(before)
  })

  it('받은 목록은 그대로 둔다', () => {
    const documents = [
      { documentId: '2', uploadedAt: '2026-12-17T03:10:00Z' },
      { documentId: '1', uploadedAt: '2026-12-17T03:00:00Z' },
    ]
    inUploadOrder(documents)
    expect(documents[0].documentId).toBe('2')
  })
})

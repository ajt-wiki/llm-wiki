import { describe, expect, it } from 'vitest'
import { batchKeyOf, orderByBatch } from './uploadBatches'

const doc = (documentId, uploadedAt, scopeKey = 'S-hr', documentCategoryId = '1') => ({
  documentId,
  uploadedAt,
  scopeKey,
  documentCategoryId,
})

describe('올린 묶음', () => {
  it('같은 날 같은 공간과 카테고리에 올린 파일은 한 묶음이다', () => {
    const first = doc('1', '2026-12-04T01:00:00Z')
    expect(batchKeyOf(first)).toBe(batchKeyOf(doc('2', '2026-12-04T05:00:00Z')))
    expect(batchKeyOf(first)).not.toBe(batchKeyOf(doc('3', '2026-12-05T01:00:00Z')))
    expect(batchKeyOf(first)).not.toBe(batchKeyOf(doc('4', '2026-12-04T01:00:00Z', 'S-dev')))
    expect(batchKeyOf(first)).not.toBe(batchKeyOf(doc('5', '2026-12-04T01:00:00Z', 'S-hr', '2')))
  })

  it('같은 날 번갈아 올렸어도 묶음끼리 모으고, 날짜 순서는 그대로 둔다', () => {
    const documents = [
      doc('1', '2026-12-05T05:00:00Z'),
      doc('2', '2026-12-04T05:00:00Z'),
      doc('3', '2026-12-04T04:00:00Z', 'S-dev'),
      doc('4', '2026-12-04T03:00:00Z'),
    ]
    expect(orderByBatch(documents).map((item) => item.documentId)).toEqual(['1', '2', '4', '3'])
  })
})

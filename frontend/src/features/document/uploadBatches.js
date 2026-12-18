import { dayLabel } from '@/shared/lib/dateLabel'

// 한 번에 올린 묶음. 올리기 창은 공간과 카테고리를 하나씩만 고르게 하므로 함께 올린 파일은 날짜와
// 공간, 카테고리가 모두 같다. 서버는 파일마다 따로 받아 묶음을 남기지 않으니 이 셋으로 되찾는다.

export const batchKeyOf = ({ uploadedAt, scopeKey, documentCategoryId }) =>
  [dayLabel(uploadedAt), scopeKey, documentCategoryId].join('|')

/** 같은 묶음이 붙어 있도록 줄을 세운다. 올린 날은 이미 차례대로라 날짜 순서는 바뀌지 않는다. */
export function orderByBatch(documents) {
  const batches = new Map()
  for (const document of documents) {
    const key = batchKeyOf(document)
    if (batches.has(key)) batches.get(key).push(document)
    else batches.set(key, [document])
  }
  return [...batches.values()].flat()
}

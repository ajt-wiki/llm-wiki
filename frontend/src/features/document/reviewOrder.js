// 자료 승인 목록의 정렬. 승인을 기다리는 자료는 한 번에 받아 오므로 화면에서 정렬한다.

export const REVIEW_SORTS = [
  { value: 'oldest', label: '오래 기다린 순' },
  { value: 'newest', label: '최근 올린 순' },
  { value: 'space', label: '공간별' },
  { value: 'uploader', label: '올린 사람별' },
]

export const DEFAULT_REVIEW_SORT = 'oldest'

/** 주소에 적힌 정렬 값. 모르는 값이면 기본 정렬. */
export function reviewSortOf(value) {
  return REVIEW_SORTS.some((sort) => sort.value === value) ? value : DEFAULT_REVIEW_SORT
}

// 묶는 정렬에서 자료가 어느 묶음에 들어가는지. 이름이 같아도 다른 공간·사람이면 따로 묶는다.
const GROUP_OF = {
  space: (document) => ({ key: document.scopeKey, label: document.spaceName || document.scopeKey }),
  uploader: (document) => ({
    key: document.uploadedBy?.userId ?? 'unknown',
    label: document.uploadedBy?.name || '알 수 없음',
  }),
}

/**
 * 고른 정렬로 줄 세운 묶음들. 묶지 않는 정렬이면 제목 없는 묶음 하나다.
 * @returns {{key: string|null, label: string|null, items: object[]}[]}
 */
export function groupReviews(documents, sort) {
  if (documents.length === 0) return []
  const ordered = [...documents].sort(byUploadTime(sort === 'newest' ? -1 : 1))
  const groupOf = GROUP_OF[sort]
  if (!groupOf) return [{ key: null, label: null, items: ordered }]

  const groups = new Map()
  for (const document of ordered) {
    const { key, label } = groupOf(document)
    if (!groups.has(key)) groups.set(key, { key, label, items: [] })
    groups.get(key).items.push(document)
  }
  return [...groups.values()].sort(
    (left, right) => left.label.localeCompare(right.label, 'ko') || String(left.key).localeCompare(String(right.key)),
  )
}

/** 처리한 자료 다음에 볼 자료. 같은 순서에서 바로 다음, 마지막이었으면 바로 앞. */
export function nextReviewId(orderedIds, currentId) {
  const index = orderedIds.indexOf(currentId)
  if (index === -1) return null
  return orderedIds[index + 1] ?? orderedIds[index - 1] ?? null
}

// 올린 때를 모르는 자료는 어느 방향이든 맨 뒤에 둔다. 같은 때 올린 자료는 자료 번호 순이다.
function byUploadTime(direction) {
  return (left, right) => {
    const leftTime = uploadTime(left)
    const rightTime = uploadTime(right)
    if (leftTime === null || rightTime === null) {
      if (leftTime !== rightTime) return leftTime === null ? 1 : -1
      return byDocumentNumber(left, right)
    }
    return (leftTime - rightTime) * direction || byDocumentNumber(left, right)
  }
}

function uploadTime(document) {
  const time = Date.parse(document.uploadedAt ?? '')
  return Number.isNaN(time) ? null : time
}

function byDocumentNumber(left, right) {
  return (
    Number(left.documentId) - Number(right.documentId) ||
    String(left.documentId).localeCompare(String(right.documentId))
  )
}

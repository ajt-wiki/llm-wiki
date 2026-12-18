import { describe, expect, it } from 'vitest'
import { DEFAULT_REVIEW_SORT, REVIEW_SORTS, groupReviews, nextReviewId, reviewSortOf } from './reviewOrder'

const doc = (documentId, uploadedAt, scopeKey, spaceName, uploader) => ({
  documentId,
  uploadedAt,
  scopeKey,
  spaceName,
  uploadedBy: uploader === undefined ? { userId: 'u1', name: '김민수' } : uploader,
})

const hr = doc('1', '2026-12-10T01:00:00Z', 'S_hr', '인사 규정', { userId: 'u2', name: '이서연' })
const dev = doc('2', '2026-12-12T01:00:00Z', 'S_dev', '개발팀', { userId: 'u1', name: '김민수' })
const hr2 = doc('3', '2026-12-14T01:00:00Z', 'S_hr', '인사 규정', { userId: 'u1', name: '김민수' })
const ids = (groups) => groups.map((group) => group.items.map((item) => item.documentId))

describe('자료 승인 정렬 고르기', () => {
  it('네 가지를 이 순서로 고를 수 있고 기본은 오래 기다린 순이다', () => {
    expect(REVIEW_SORTS).toEqual([
      { value: 'oldest', label: '오래 기다린 순' },
      { value: 'newest', label: '최근 올린 순' },
      { value: 'space', label: '공간별' },
      { value: 'uploader', label: '올린 사람별' },
    ])
    expect(DEFAULT_REVIEW_SORT).toBe('oldest')
  })

  it('주소에 모르는 값이 있으면 기본 정렬로 본다', () => {
    expect(reviewSortOf('space')).toBe('space')
    expect(reviewSortOf('size')).toBe('oldest')
    expect(reviewSortOf(null)).toBe('oldest')
  })
})

describe('자료 승인 목록 정렬', () => {
  it('오래 기다린 순은 묶지 않고 먼저 올린 것부터 둔다', () => {
    const groups = groupReviews([hr2, hr, dev], 'oldest')
    expect(groups).toHaveLength(1)
    expect(groups[0]).toMatchObject({ key: null, label: null })
    expect(ids(groups)).toEqual([['1', '2', '3']])
  })

  it('최근 올린 순은 방금 올린 것부터 둔다', () => {
    expect(ids(groupReviews([hr, dev, hr2], 'newest'))).toEqual([['3', '2', '1']])
  })

  it('공간별은 공간 이름 가나다순으로 묶고 묶음 안은 오래 기다린 순이다', () => {
    const groups = groupReviews([hr2, dev, hr], 'space')
    expect(groups.map(({ key, label }) => ({ key, label }))).toEqual([
      { key: 'S_dev', label: '개발팀' },
      { key: 'S_hr', label: '인사 규정' },
    ])
    expect(ids(groups)).toEqual([['2'], ['1', '3']])
  })

  it('올린 사람별은 이름 가나다순으로 묶고, 이름이 같아도 다른 사람이면 따로 묶는다', () => {
    const namesake = doc('4', '2026-12-11T01:00:00Z', 'S_dev', '개발팀', { userId: 'u9', name: '김민수' })
    const groups = groupReviews([hr2, dev, hr, namesake], 'uploader')
    expect(groups.map((group) => group.label)).toEqual(['김민수', '김민수', '이서연'])
    expect(ids(groups)).toEqual([['2', '3'], ['4'], ['1']])
  })

  it('올린 사람을 모르면 「알 수 없음」, 공간 이름이 없으면 공간 키로 묶는다', () => {
    const orphan = doc('5', '2026-12-13T01:00:00Z', 'S_x', null, null)
    expect(groupReviews([orphan], 'uploader')[0]).toMatchObject({ label: '알 수 없음' })
    expect(groupReviews([orphan], 'space')[0]).toMatchObject({ key: 'S_x', label: 'S_x' })
  })

  it('같은 때 올린 자료는 늘 자료 번호 순으로 둔다', () => {
    const at = '2026-12-10T01:00:00Z'
    const batch = [doc('12', at, 'S_hr', '인사 규정'), doc('9', at, 'S_hr', '인사 규정'), doc('10', at, 'S_hr', '인사 규정')]
    expect(ids(groupReviews(batch, 'oldest'))).toEqual([['9', '10', '12']])
    expect(ids(groupReviews(batch, 'newest'))).toEqual([['9', '10', '12']])
  })

  it('올린 때를 모르는 자료는 어느 정렬에서도 맨 뒤에 둔다', () => {
    const unknown = doc('7', null, 'S_hr', '인사 규정')
    const broken = doc('8', 'not-a-date', 'S_hr', '인사 규정')
    expect(ids(groupReviews([unknown, hr2, broken, hr], 'oldest'))).toEqual([['1', '3', '7', '8']])
    expect(ids(groupReviews([unknown, hr2, broken, hr], 'newest'))).toEqual([['3', '1', '7', '8']])
  })

  it('기다리는 자료가 없으면 묶음도 없다', () => {
    expect(groupReviews([], 'oldest')).toEqual([])
    expect(groupReviews([], 'space')).toEqual([])
  })
})

describe('처리한 뒤 이어서 볼 자료', () => {
  it('같은 순서에서 바로 다음 자료를 고른다', () => {
    expect(nextReviewId(['2', '1', '3'], '1')).toBe('3')
  })

  it('마지막 자료였으면 바로 앞 자료를 고른다', () => {
    expect(nextReviewId(['2', '1', '3'], '3')).toBe('1')
  })

  it('남는 자료가 없거나 목록에 없던 자료면 고르지 않는다', () => {
    expect(nextReviewId(['1'], '1')).toBeNull()
    expect(nextReviewId(['1', '2'], '9')).toBeNull()
  })
})

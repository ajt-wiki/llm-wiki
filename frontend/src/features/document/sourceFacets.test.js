import { describe, expect, it } from 'vitest'
import { sourceFacets } from './sourceFacets'

const spaces = [
  { scopeKey: 'ALL', name: '전체 공개' },
  { scopeKey: 'S-hr', name: '인사 규정' },
  { scopeKey: 'S-new', name: '새 공간' },
]
const documents = [
  { scopeKey: 'ALL', documentCategoryId: 1, documentCategoryName: '사내 규정' },
  { scopeKey: 'S-hr', documentCategoryId: 2, documentCategoryName: '복리후생' },
  { scopeKey: 'S-hr', documentCategoryId: 1, documentCategoryName: '사내 규정' },
]

describe('sourceFacets', () => {
  it('공간과 카테고리마다 문서 수를 세고, 문서가 없는 공간은 뺀다', () => {
    const facets = sourceFacets({ documents, spaces })
    expect(facets.spaces).toEqual([
      { id: 'ALL', name: '전체 공개', count: 1 },
      { id: 'S-hr', name: '인사 규정', count: 2 },
    ])
    expect(facets.categories).toEqual([
      { id: '1', name: '사내 규정', count: 2 },
      { id: '2', name: '복리후생', count: 1 },
    ])
  })

  it('공간을 고르면 카테고리는 그 공간 것만 세고, 공간 수는 그대로 둔다', () => {
    const facets = sourceFacets({ documents, spaces, scopeKey: 'S-hr' })
    expect(facets.categories.map((category) => category.count)).toEqual([1, 1])
    expect(facets.spaces).toHaveLength(2)
  })

  it('지금 고른 공간은 문서가 없어도 남긴다', () => {
    const facets = sourceFacets({ documents, spaces, scopeKey: 'S-new' })
    expect(facets.spaces.at(-1)).toEqual({ id: 'S-new', name: '새 공간', count: 0 })
  })

  it('문서가 많아 다 받아 오지 못했으면 틀린 수 대신 수를 적지 않고 공간을 모두 보여 준다', () => {
    const facets = sourceFacets({ documents, spaces, partial: true })
    expect(facets.spaces.map((space) => space.count)).toEqual([null, null, null])
    expect(facets.categories.every((category) => category.count === null)).toBe(true)
  })
})

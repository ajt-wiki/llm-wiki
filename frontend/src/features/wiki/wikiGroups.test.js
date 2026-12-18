import { describe, expect, it } from 'vitest'
import { groupByCategory } from './wikiGroups'

const categories = [
  { wikiCategoryId: '9', name: '휴가 및 근태' },
  { wikiCategoryId: '10', name: '복리후생' },
]

describe('groupByCategory', () => {
  it('카테고리 순서대로 묶고, 위키가 없는 카테고리는 뺀다', () => {
    const groups = groupByCategory([{ wikiId: '1', title: '휴가 규정', wikiCategoryId: 9 }], categories)
    expect(groups.map((group) => [group.name, group.wikis.map((wiki) => wiki.title)])).toEqual([
      ['휴가 및 근태', ['휴가 규정']],
    ])
  })

  it('묶음 안에서는 이름순으로 놓아 찾는 자리가 바뀌지 않는다', () => {
    const wikis = ['재택근무', '근무 시간', '휴가 규정'].map((title) => ({ wikiId: title, title, wikiCategoryId: '9' }))
    expect(groupByCategory(wikis, categories)[0].wikis.map((wiki) => wiki.title)).toEqual([
      '근무 시간', '재택근무', '휴가 규정',
    ])
  })

  it('카테고리를 모르는 위키도 빠뜨리지 않고 맨 아래에 둔다', () => {
    const groups = groupByCategory(
      [{ wikiId: '1', title: '미정', wikiCategoryId: '77' }, { wikiId: '2', title: '검진', wikiCategoryId: '10' }],
      categories,
    )
    expect(groups.map((group) => group.name)).toEqual(['복리후생', '그 밖의 위키'])
  })
})

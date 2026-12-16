const byTitle = (left, right) => left.title.localeCompare(right.title, 'ko')

/** 위키 목록을 카테고리별로 묶는다. 빈 카테고리는 빼고, 카테고리를 모르는 위키는 맨 아래에 모은다. */
export function groupByCategory(wikis, categories) {
  const known = new Set(categories.map((category) => String(category.wikiCategoryId)))
  const groups = categories.map((category) => ({
    id: String(category.wikiCategoryId),
    name: category.name,
    wikis: wikis.filter((wiki) => String(wiki.wikiCategoryId) === String(category.wikiCategoryId)),
  }))
  groups.push({ id: 'others', name: '그 밖의 위키', wikis: wikis.filter((wiki) => !known.has(String(wiki.wikiCategoryId))) })
  return groups
    .filter((group) => group.wikis.length > 0)
    .map((group) => ({ ...group, wikis: [...group.wikis].sort(byTitle) }))
}

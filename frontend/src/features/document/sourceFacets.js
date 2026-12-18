/**
 * 원본 문서 왼쪽 목록에 적을 공간·카테고리와 문서 수.
 *
 * 서버에 집계가 없어 받아 온 문서로 센다. 문서가 많아 일부만 받아 왔으면(`partial`) 틀린 수를
 * 적는 대신 수를 비우고 공간을 모두 보여 준다.
 */
export function sourceFacets({ documents, spaces, scopeKey, partial = false }) {
  const countIn = (key) => documents.filter((document) => document.scopeKey === key).length
  const categories = new Map()
  for (const document of documents) {
    if (!document.documentCategoryId || (scopeKey && document.scopeKey !== scopeKey)) continue
    const id = String(document.documentCategoryId)
    const category = categories.get(id) ?? { id, name: document.documentCategoryName ?? '이름 없음', count: 0 }
    category.count += 1
    categories.set(id, category)
  }
  const withCount = (item) => ({ ...item, count: partial ? null : item.count })

  return {
    spaces: spaces
      .map((space) => ({ id: space.scopeKey, name: space.name, count: countIn(space.scopeKey) }))
      .filter((space) => partial || space.count > 0 || space.id === scopeKey)
      .map(withCount),
    categories: [...categories.values()]
      .sort((left, right) => right.count - left.count || left.name.localeCompare(right.name, 'ko'))
      .map(withCount),
  }
}

// 각주와 근거 문서를 잇는다. 각주는 본문 안의 글(「파일명, 위치 — "인용문"」)이고 근거 문서는
// 서버가 주는 목록이라, 파일 이름으로 맞춘다. 화면의 번호는 각주 번호가 아니라 **문서 번호**다 —
// 같은 문서에서 나온 문장은 같은 번호를 달아야 아래쪽 근거 문서 단추와 짝이 맞는다.

const normalize = (name) => String(name ?? '').normalize('NFC').trim().toLowerCase()

/**
 * @param {Record<string, {source: string|null, location?: string|null, quote?: string|null}>} footnotes
 * @param {Array<{documentId: string, originalFileName: string}>} documents
 * @returns {{byLabel: Record<string, object>, cited: Set<string>}} cited 는 본문에서 쓴 문서의 ID
 */
export function numberSources(footnotes, documents = []) {
  const numbers = new Map()
  documents.forEach((document, index) => {
    const found = { number: index + 1, documentId: String(document.documentId) }
    numbers.set(normalize(document.originalFileName), found)
    // 예전 각주는 파일 이름 대신 문서 번호를 적었다.
    numbers.set(`document-${document.documentId}`, found)
  })

  let next = documents.length + 1
  const cited = new Set()
  const byLabel = {}
  for (const [label, note] of Object.entries(footnotes)) {
    const key = normalize(note.source) || `각주-${label}`
    if (!numbers.has(key)) numbers.set(key, { number: next++, documentId: null })
    const found = numbers.get(key)
    if (found.documentId) cited.add(found.documentId)
    byLabel[label] = { ...note, ...found }
  }
  return { byLabel, cited }
}

/**
 * 인용한 원문을 문서마다 모은다. 화면에서는 근거 문서 바로 아래에 둔다.
 * @param {Record<string, object>} byLabel numberSources 가 준 것
 * @returns {{quotes: Record<string, Array<{location: string|null, quote: string|null}>>, missing: Array<object>}}
 *   missing 은 인용했지만 지금 근거 문서 목록에 없는 파일
 */
export function quotesBySource(byLabel) {
  const quotes = {}
  const missing = new Map()
  for (const { documentId, number, source, location = null, quote = null } of Object.values(byLabel)) {
    if (!documentId && !missing.has(number)) missing.set(number, { number, name: source, quotes: [] })
    if (!location && !quote) continue
    const list = documentId ? (quotes[documentId] ??= []) : missing.get(number).quotes
    if (!list.some((item) => item.location === location && item.quote === quote)) list.push({ location, quote })
  }
  return { quotes, missing: [...missing.values()] }
}

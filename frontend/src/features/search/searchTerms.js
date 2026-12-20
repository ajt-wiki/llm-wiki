// 사람이 적은 말에서 자료를 찾을 낱말을 뽑는다. 서버는 그 글자가 그대로 들어 있는지 보므로,
// 「연차는 며칠 전에 신청해야 하나요?」를 그대로 보내면 「연차는」·「하나요」로 찾게 된다.

const MAX_TERMS = 4
const EDGE = /^[\s"'“”‘’「」()[\]?!.,~…]+|[\s"'“”‘’「」()[\]?!.,~…]+$/g
const FILE_NAME = /_|\.[a-z0-9]{2,5}$/i

const VERB_ENDING =
  /(하려면|하나요|할까요|하세요|합니다|합니까|되나요|됩니까|인가요|해야|하면|하는|하기|하고|하죠|되는|인지|할|한|해)$/
const PARTICLE = /(에서는|에서|에게|으로|까지|부터|처럼|보다|마다|이나|은|는|이|가|을|를|에|의|도|만|로|와|과)$/

const STOPWORDS = new Set([
  '며칠', '언제', '어디', '어디서', '어떻게', '어떤', '무엇', '무슨', '뭐', '누구', '누가', '얼마', '얼마나', '왜',
  '전에', '후에', '때', '있나요', '없나요', '알려줘', '알려', '주세요', '대한', '대해', '관련', '위한', '그리고', '또는', '제가',
])

// 떼고 두 글자가 안 남으면 떼지 않는다 — 「회의」의 「의」, 「휴가」의 「가」는 조사가 아니다.
function strip(word, ending) {
  const rest = word.replace(ending, '')
  return rest.length === 0 || rest.length >= 2 ? rest : word
}

export function searchTerms(text) {
  const words = String(text ?? '').split(/\s+/).map((word) => word.replace(EDGE, '')).filter(Boolean)
  const terms = words
    .filter((word) => !STOPWORDS.has(word))
    .map((word) => (FILE_NAME.test(word) ? word : strip(strip(word, VERB_ENDING), PARTICLE)))
    .filter((word) => word.length >= 2 && !STOPWORDS.has(word))
  const unique = [...new Set(terms)].slice(0, MAX_TERMS)
  return unique.length || !words.length ? unique : [words.join(' ')]
}

/** 낱말 하나만 적었으면 목록을 찾는 것이고, 그보다 길면 묻는 것으로 본다. */
export function isQuestion(text) {
  const trimmed = String(text ?? '').trim()
  return /\s/.test(trimmed) || trimmed.endsWith('?')
}

/** 낱말마다 찾은 목록을 하나로 합친다. 여러 낱말에 걸린 자료가 먼저, 같으면 최근 것이 먼저다. */
export function mergeHits(lists, { idOf, timeOf }) {
  const hits = new Map()
  for (const list of lists) {
    for (const item of list) {
      const hit = hits.get(idOf(item)) ?? { item, count: 0 }
      hit.count += 1
      hits.set(idOf(item), hit)
    }
  }
  return [...hits.values()]
    .sort((left, right) => right.count - left.count || new Date(timeOf(right.item)) - new Date(timeOf(left.item)))
    .map((hit) => hit.item)
}

/** 찾은 낱말에 색을 칠할 수 있게 글을 조각낸다. */
export function markTerms(text, terms) {
  const source = String(text ?? '')
  if (!terms.length) return [{ text: source, hit: false }]
  const pattern = [...terms]
    .sort((left, right) => right.length - left.length)
    .map((term) => term.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'))
    .join('|')
  return source
    .split(new RegExp(`(${pattern})`, 'gi'))
    .map((part, index) => ({ text: part, hit: index % 2 === 1 }))
    .filter((part) => part.text)
}

export const searchPath = (text) => `/search?${new URLSearchParams({ q: text.trim() })}`

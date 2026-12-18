// 「3만 원」, 「12월 31일」처럼 띄어 쓴 숫자와 단위가 줄 끝에서 갈라지지 않게 묶는다.
// 한국어는 낱말 단위로 줄을 바꾸므로(word-break: keep-all) 숫자와 단위 사이의 빈칸에서 끊길 수 있다.

const NUMBER = String.raw`\d+(?:[.,]\d+)*[십백천만억조]*`
const UNIT = '(?:영업일|개월|시간|주일|년차|퍼센트|원|명|개|건|일|월|년|주|시|분|초|회|번|쪽|장|층|호|차|세|대|권|항|%|km|kg|GB|MB)'
// 단위 뒤에 조사가 오면 단위가 맞고(원까지), 다른 글자가 오면 다른 낱말이다(원칙, 일반석).
const PARTICLE =
  '(?:까지|부터|보다|마다|마저|조차|정도|가량|이내|이상|이하|미만|초과|짜리|입니다|이며|이고|이나|이라|으로|에서|에게|씩|간|당|을|를|이|가|은|는|의|에|로|과|와|도|만)'
const QUANTITY = new RegExp(
  String.raw`(?:${NUMBER}\s?${UNIT}?\s){0,3}${NUMBER}\s?${UNIT}(?![a-zA-Z])(?:(?=${PARTICLE})|(?![가-힣]))`,
  'g',
)
const SKIP = new Set(['pre', 'code'])

export default function rehypeKeepUnits() {
  return (tree) => walk(tree)
}

function walk(node) {
  if (!node.children || SKIP.has(node.tagName)) return
  node.children = node.children.flatMap((child) => {
    if (child.type === 'text') return split(child.value)
    walk(child)
    return child
  })
}

function split(value) {
  const out = []
  let from = 0
  for (const { 0: text, index } of value.matchAll(QUANTITY)) {
    if (!/\s/.test(text)) continue
    if (index > from) out.push({ type: 'text', value: value.slice(from, index) })
    out.push({
      type: 'element',
      tagName: 'span',
      properties: { className: ['whitespace-nowrap'] },
      children: [{ type: 'text', value: text }],
    })
    from = index + text.length
  }
  if (from < value.length) out.push({ type: 'text', value: value.slice(from) })
  return out
}

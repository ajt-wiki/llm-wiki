import { footnoteLabelFromHref } from './footnotes'

// 각주 바로 앞 문장을 `<mark data-notes="1 2">` 로 묶는다. 근거 문서를 고르면 그 문서에서 나온
// 문장만 칠하기 위한 것이다. 문단 전체를 묶지 않는 이유: 각주가 붙지 않은 앞 문장까지 근거가
// 있는 것처럼 보이면 안 된다.

// 문장이 끝나고 다음 문장이 시작되는 자리. 숫자 뒤의 점(1.5, 2026.12.1.)은 문장 끝이 아니다.
const SENTENCE_END = /(?:^|[^\d\s])[.!?。]["”’)\]]*\s+/g
const BLOCKS = new Set(['p', 'ul', 'ol', 'table', 'pre', 'blockquote', 'div', 'br'])
const SKIP = new Set(['pre', 'code', 'sup', 'mark'])

export default function rehypeEvidence() {
  return (tree) => walk(tree)
}

function walk(node) {
  if (!node.children || SKIP.has(node.tagName) || node.properties?.dataFootnotes !== undefined) return
  node.children.forEach(walk)
  if (node.children.some(isReference)) node.children = groupSentences(node.children)
}

const isElement = (node, tagName) => node.type === 'element' && node.tagName === tagName
const referenceLink = (node) =>
  isElement(node, 'sup') && node.children.find((child) => isElement(child, 'a') && child.properties?.dataFootnoteRef !== undefined)
const isReference = (node) => Boolean(referenceLink(node))
const isBlank = (nodes) => nodes.every((node) => node.type === 'text' && !node.value.trim())

function groupSentences(children) {
  const out = []
  let pending = []
  for (let index = 0; index < children.length; index += 1) {
    if (!isReference(children[index])) {
      pending.push(children[index])
      continue
    }
    const references = [children[index]]
    while (index + 1 < children.length && isReference(children[index + 1])) {
      index += 1
      references.push(children[index])
    }
    const [before, sentence] = splitLastSentence(pending)
    out.push(...before)
    if (isBlank(sentence)) out.push(...sentence)
    else out.push(mark(sentence, references))
    out.push(...references)
    pending = []
  }
  return [...out, ...pending]
}

function mark(children, references) {
  const labels = references.map((node) => footnoteLabelFromHref(referenceLink(node).properties.href))
  return {
    type: 'element',
    tagName: 'mark',
    properties: { dataNotes: labels.filter(Boolean).join(' ') },
    children,
  }
}

// 뒤에서부터 훑어 마지막 문장이 시작되는 자리를 찾는다. 굵은 글씨·링크 안에서는 끊지 않는다.
function splitLastSentence(nodes) {
  for (let index = nodes.length - 1; index >= 0; index -= 1) {
    const node = nodes[index]
    const rest = nodes.slice(index + 1)
    if (node.type === 'element' && BLOCKS.has(node.tagName)) return [nodes.slice(0, index + 1), rest]
    if (node.type !== 'text') continue

    const offset = lastSentenceStart(node.value, isBlank(rest))
    if (offset > 0) {
      const head = { type: 'text', value: node.value.slice(0, offset) }
      const tail = { type: 'text', value: node.value.slice(offset) }
      return [[...nodes.slice(0, index), head], tail.value ? [tail, ...rest] : rest]
    }
  }
  return [[], nodes]
}

// needsText: 뒤에 남은 글이 없으면, 글이 있는 마지막 문장을 골라야 한다.
function lastSentenceStart(value, needsText) {
  let start = 0
  for (const match of value.matchAll(SENTENCE_END)) {
    const end = match.index + match[0].length
    if (!needsText || value.slice(end).trim()) start = end
  }
  if (start) return start
  return value.length - value.trimStart().length
}

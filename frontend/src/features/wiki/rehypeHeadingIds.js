import { headingIds } from './headings'

const HEADINGS = new Set(['h1', 'h2', 'h3'])

const textOf = (node) => (node.type === 'text' ? node.value : (node.children ?? []).map(textOf).join(''))

// 본문 제목에 목차(extractHeadings)와 같은 id를 붙인다. 목차는 줄 맨 앞의 제목만 세므로 여기서도
// 맨 바깥 제목만 본다(인용이나 각주 묶음 안의 제목은 세지 않는다).
export default function rehypeHeadingIds() {
  return (tree) => {
    const idOf = headingIds()
    tree.children.forEach((node) => {
      if (HEADINGS.has(node.tagName)) node.properties = { ...node.properties, id: idOf(textOf(node)) }
    })
  }
}

// 목차와 본문(WikiMarkdown)이 같은 헤딩 id를 만들도록 공유한다.
// 두 곳이 다른 규칙을 쓰면 목차 클릭이 본문과 어긋나므로, 반드시 함께 쓴다.
export function headingId(text) {
  const slug = String(text ?? '')
    .trim()
    .toLowerCase()
    .replace(/\s+/g, '-')
    .replace(/[^\p{L}\p{N}-]/gu, '')
  return `wiki-h-${slug}`
}

/**
 * 한 문서의 제목 id를 차례대로 만든다. 같은 제목이 되풀이되면(공간마다 있는 「예외」처럼) 뒤엣것에 번호를 붙인다.
 * 번호가 없으면 목차에서 무엇을 눌러도 맨 앞의 것으로만 뛴다.
 */
export function headingIds() {
  const used = new Set()
  return (text) => {
    const base = headingId(text)
    let id = base
    for (let count = 2; used.has(id); count += 1) id = `${base}-${count}`
    used.add(id)
    return id
  }
}

// 마크다운에서 #~### 헤딩을 문서 순서대로 뽑는다.
// 코드블록(``` 펜스) 안의 # 는 헤딩이 아니므로 건너뛴다 — react-markdown 렌더 결과와 맞춘다.
export function extractHeadings(markdown = '') {
  const headings = []
  const idOf = headingIds()
  let inFence = false
  for (const line of String(markdown).split('\n')) {
    if (/^\s*```/.test(line)) {
      inFence = !inFence
      continue
    }
    if (inFence) continue
    const match = /^(#{1,3})\s+(.+)$/.exec(line)
    if (!match) continue
    const label = match[2].replace(/[*_`]/g, '').trim()
    headings.push({ level: match[1].length, label, id: idOf(label) })
  }
  return headings
}

const FRONTMATTER = /^---\n[\s\S]*?\n---\n/

// AI가 쓴 본문은 첫 줄에 제목을 한 번 더 적는다. 화면 위에 이미 제목이 있으므로 같은 제목이면 뺀다.
export function withoutTitleHeading(markdown = '', title) {
  const body = String(markdown).replace(FRONTMATTER, '').trimStart()
  const match = /^#\s+(.+?)\s*(?:\n|$)/.exec(body)
  if (!match || match[1].trim() !== String(title ?? '').trim()) return markdown
  return body.slice(match[0].length).trimStart()
}

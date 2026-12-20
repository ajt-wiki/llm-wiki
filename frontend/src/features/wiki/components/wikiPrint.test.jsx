// 위키 한 쪽을 종이나 PDF로 남긴다. 제목·본문·근거만 찍히고 메뉴, 옆 목록, 단추는 찍히지 않아야 한다.
// 정적으로 그린 HTML 에서 각 글이 「인쇄 때 숨는」 칸(print:hidden, 또는 print:block 없는 hidden) 안에
// 있는지 본다. 그 밖의 화면 틀은 index.css 의 인쇄 규칙이 숨긴다.
import { readFileSync } from 'node:fs'
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'

// 시험에서는 CSS 를 불러오면 빈 글이 된다(?raw 도 같다). 파일을 그대로 읽는다.
const css = readFileSync(new URL('../../../index.css', import.meta.url), 'utf8')

const state = vi.hoisted(() => ({ wiki: null }))
vi.mock('../queries', () => ({
  useWiki: () => ({ data: state.wiki, isLoading: false, isError: false }),
  useWikis: () => ({ data: { items: [] } }),
  useWikiSpaces: () => ({ data: [{ scopeKey: 'team-a', name: '인사팀' }] }),
}))
vi.mock('./MermaidBlock', () => ({ default: () => null }))
vi.mock('./WikiRelationGraphDialog', () => ({ default: () => null }))
vi.mock('./WikiSourcePreviewModal', () => ({ default: () => null }))
vi.mock('@/components/ui', async () => ({
  EmptyState: (await vi.importActual('@/components/ui/EmptyState')).default,
  useToast: () => ({ error: () => {} }),
}))

import WikiDetail from './WikiDetail'

const VOID = new Set(['area', 'base', 'br', 'col', 'embed', 'hr', 'img', 'input', 'link', 'meta', 'source', 'track', 'wbr'])

// at 자리를 감싸고 있는 여는 태그들(바깥부터).
function enclosingTags(html, at) {
  const open = []
  for (const [tag, closing, name] of html.slice(0, at).matchAll(/<(\/)?([a-zA-Z][\w-]*)[^>]*>/g)) {
    if (closing) open.pop()
    else if (!VOID.has(name) && !tag.endsWith('/>')) open.push(tag)
  }
  return open
}
const classesOf = (tag) => (/class="([^"]*)"/.exec(tag)?.[1] ?? '').split(/\s+/)
const hiddenInPrint = (tag) => {
  const classes = classesOf(tag)
  return classes.includes('print:hidden') || (classes.includes('hidden') && !classes.includes('print:block'))
}
// text 가 나오는 자리 가운데 하나라도 인쇄되는 칸(data-print-root 안, 숨지 않는 곳)에 있는가.
function printed(html, text) {
  let at = html.indexOf(text)
  while (at !== -1) {
    const tags = enclosingTags(html, at)
    if (tags.some((tag) => tag.includes('data-print-root')) && !tags.some(hiddenInPrint)) return true
    at = html.indexOf(text, at + 1)
  }
  return false
}

const quote = (number, article) => `[^${number}]: 취업규칙.pdf, 제${article}조 — "${article}조 원문"`
const render = (props) =>
  renderToStaticMarkup(
    <MemoryRouter>
      <WikiDetail wikiId="1" {...props} />
    </MemoryRouter>,
  )

beforeEach(() => {
  state.wiki = {
    wikiId: '1',
    scopeKey: 'team-a',
    title: '휴가 규정',
    contentMarkdown: [
      '# 휴가 규정',
      '',
      '연차는 15일입니다.[^1][^2][^3][^4][^5] [복지 안내](/wiki/2)를 함께 보세요.',
      '',
      ...[31, 32, 33, 34, 35].map((article, index) => quote(index + 1, article)),
    ].join('\n'),
    evidenceDocuments: [{ documentId: '7', originalFileName: '취업규칙.pdf' }],
    relatedWikis: [{ wikiId: '2', title: '복지 포인트 안내' }],
    updatedAt: '2025-12-14T03:00:00Z',
  }
})

describe('위키 인쇄', () => {
  it('「인쇄·PDF로 저장」을 내려받기보다 앞에 둔다', () => {
    const html = render()
    expect(html).toContain('인쇄·PDF로 저장')
    expect(html.indexOf('인쇄·PDF로 저장')).toBeLessThan(html.indexOf('내려받기'))
  })

  it('제목, 본문, 언제 바뀐 글인지, 근거 문서와 인용한 원문을 모두 찍는다', () => {
    const html = render()
    for (const text of ['휴가 규정</h1>', '연차는 15일입니다.', '복지 안내', '2025년 12월 14일에 바뀜', '근거 문서', '취업규칙.pdf']) {
      expect(printed(html, text), text).toBe(true)
    }
    // 화면에서는 「더 보기」로 접어 두는 인용도 종이에는 모두 남긴다.
    for (const article of [31, 32, 33, 34, 35]) expect(printed(html, `${article}조 원문`), `${article}조`).toBe(true)
  })

  it('단추와 화면에서만 쓰는 안내, 관련 위키는 찍지 않는다', () => {
    const html = render({ onEdit: () => {} })
    for (const text of ['인쇄·PDF로 저장', '내려받기', 'AI로 고치기', '이 페이지에 대해 문의', '누르면 이 문서에서 나온 문장을', '인용 2개 더 보기', '관련 위키', '복지 포인트 안내']) {
      expect(printed(html, text), text).toBe(false)
    }
    expect(html).toMatch(/<button[^>]*aria-label="취업규칙\.pdf 원본 보기"[^>]*class="[^"]*print:hidden/)
  })
})

describe('인쇄 모양(index.css)', () => {
  const print = css.slice(css.indexOf('@media print'))

  it('위키를 찍을 때는 위키 칸과 그 바깥 틀만 남기고 메뉴·옆 목록 같은 나머지는 숨긴다', () => {
    expect(css).toContain('@media print')
    expect(print).toMatch(/:not\(\[data-print-root\], \[data-print-root\] \*, :has\(\[data-print-root\]\)\)\s*\{\s*display: none !important;/)
  })

  it('화면 높이에 맞춰 안쪽만 스크롤하던 틀을 풀어 긴 글이 여러 장으로 이어진다', () => {
    expect(print).toMatch(/:has\(\[data-print-root\]\)\s*\{[^}]*height: auto !important;[^}]*overflow: visible !important;/)
  })

  it('흰 바탕에 검은 글씨로 찍고 링크는 글자만 남긴다', () => {
    expect(print).toMatch(/\[data-print-root\] \*\s*\{[^}]*color: #000 !important;[^}]*background: transparent !important;/)
    expect(print).toMatch(/\[data-print-root\] a\s*\{[^}]*text-decoration: none !important;/)
  })
})

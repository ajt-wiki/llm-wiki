import { Children, useContext, useMemo, useState } from 'react'
import { useNavigate } from 'react-router-dom'
import ReactMarkdown from 'react-markdown'
import remarkGfm from 'remark-gfm'
import remarkFrontmatter from 'remark-frontmatter'
import { cn } from '@/shared/lib/cn'
import rehypeKeepUnits from '@/shared/lib/rehypeKeepUnits'
import { headingId } from '../headings'
import { collectFootnotes, footnoteLabelFromHref } from '../footnotes'
import rehypeEvidence from '../rehypeEvidence'
import { tooltipPlacement } from '../tooltipPlacement'
import { EvidenceContext } from './EvidenceContext'
import MermaidBlock from './MermaidBlock'

// 본문 내부 링크 패턴: pages/{pageKey}.md (상대/절대 경로 접두 허용).
// 에이전트가 발급하는 주소는 pageKey 이고 구형 문서는 wikiId 라서,
// 잡은 세그먼트를 wikiIdByPageKey Map 으로 wikiId 로 되돌린다. (S15P11B106-300)
const INTERNAL_LINK = /(?:^|\/)pages\/([^/]+)\.md$/

// 목차·각주로 뛰어온 자리가 sticky 바(WikiArticleBar) 뒤에 숨지 않도록 확보하는 상단 여백.
// 바가 실제 높이를 `--wiki-anchor-offset` 으로 알려준다. 바가 없는 화면(문서 미리보기 등)에서는
// 기본값 1rem 이라 예전 동작 그대로다.
const ANCHOR_OFFSET = 'scroll-mt-[var(--wiki-anchor-offset,1rem)]'

// 커스텀 헤딩 컴포넌트가 받는 children(React 노드)에서 순수 텍스트만 뽑는다.
// 목차와 같은 규칙(headingId)으로 id 를 만들기 위한 것이다.
function headingText(children) {
  return Children.toArray(children)
    .map((child) =>
      typeof child === 'string'
        ? child
        : child?.props?.children
          ? headingText(child.props.children)
          : '',
    )
    .join('')
}

// 각주 번호. 올리거나 초점을 주면 원문 인용문이 뜬다 — **이 제품의 핵심 가치가 근거 확인**이라
// 읽던 자리를 떠나지 않고 볼 수 있어야 한다. 인용문은 본문 각주 정의에만 있다(`../footnotes`).
//
// 위키 화면에서는 각주 번호 대신 문서 번호를 보여 주고, 누르면 그 문서에서 나온 문장을 칠한다.
function FootnoteRef({ label, note: plainNote, children, ...rest }) {
  const evidence = useContext(EvidenceContext)
  const [placement, setPlacement] = useState(null)
  const linked = evidence?.byLabel[label]
  const note = linked ?? plainNote
  if (!note) return <a {...rest}>{children}</a>

  // 줄 끝에 있는 번호의 설명이 본문 밖으로 나가 잘리지 않게 한다.
  const place = (event) => {
    const article = event.currentTarget.closest('article')
    if (!article) return
    setPlacement(tooltipPlacement(event.currentTarget.getBoundingClientRect().left, article.getBoundingClientRect()))
  }

  return (
    <span className="group relative ml-1" onMouseEnter={place} onFocus={place}>
      <a
        {...rest}
        onClick={
          linked
            ? (event) => {
                event.preventDefault()
                if (linked.documentId) evidence.onSelect(linked.documentId)
              }
            : undefined
        }
      >
        {linked ? linked.number : children}
      </a>
      <span
        role="tooltip"
        style={placement ?? undefined}
        className="pointer-events-none absolute bottom-full left-0 z-20 mb-2 hidden w-max max-w-[22rem] rounded-lg bg-slate-900/95 px-3 py-2 text-left text-xs leading-relaxed font-normal text-white shadow-lg group-focus-within:block group-hover:block"
      >
        {note.quote && <span className="block">“{note.quote}”</span>}
        <span className={cn('block text-slate-300', note.quote && 'mt-1')}>
          {[note.source, note.location].filter(Boolean).join(', ')}
        </span>
        {linked && !linked.documentId && (
          <span className="mt-1 block text-slate-300">지금은 근거 문서에 없는 파일입니다. 새 파일로 바뀌었거나 지워졌습니다.</span>
        )}
      </span>
    </span>
  )
}

// 각주가 붙은 문장. 지금 고른 근거 문서에서 나온 문장만 칠한다.
function EvidenceMark({ children, 'data-notes': notes = '' }) {
  const evidence = useContext(EvidenceContext)
  const active =
    Boolean(evidence?.activeId) &&
    notes.split(' ').some((label) => evidence.byLabel[label]?.documentId === evidence.activeId)
  return (
    <mark data-active={active || undefined} className={active ? 'evidence-mark' : 'bg-transparent text-inherit'}>
      {children}
    </mark>
  )
}

// 각주 묶음. 위키 화면에서는 번호에 올리면 인용문이 뜨고 아래에 근거 문서가 따로 있으므로
// 접어 두고, 모아서 대조할 때만 펼친다.
function FootnoteSection({ children }) {
  const evidence = useContext(EvidenceContext)
  const list =
    'text-[13px] leading-relaxed text-slate-500 [&_a]:text-slate-400 [&_li]:scroll-mt-[var(--wiki-anchor-offset,1rem)] [&_li]:marker:text-slate-400 [&_ol]:my-0 [&_ol]:space-y-1.5 [&_p]:my-0'
  if (!evidence) {
    return (
      <section data-footnotes className={cn('mt-10 border-t border-slate-200 pt-4', list)}>
        {children}
      </section>
    )
  }
  return (
    <details data-footnotes className="mt-7 text-sm">
      <summary className="focus-ring w-max cursor-pointer rounded-sm text-slate-500 hover:text-primary-700">
        인용한 원문 모두 보기
      </summary>
      <div className={cn('mt-3', list)}>{children}</div>
    </details>
  )
}

// Wiki 본문 마크다운 렌더러.
// - pages/{pageKey}.md 내부 링크 → 새 페이지 대신 같은 화면에서 react-router로 해당 Wiki 상세 전환
// - 외부 링크(http/https) → 새 탭
// - 매핑되지 않는 내부 링크 → 클릭 불가 + 안내
// wikiIdByPageKey: 내부 링크 마지막 세그먼트(pageKey 또는 구형 wikiId) → wikiId 문자열 Map.
export default function WikiMarkdown({ markdown, wikiIdByPageKey }) {
  const navigate = useNavigate()
  // 각주 라벨 → 근거(파일명·위치·인용문). 툴팁이 이것을 읽는다.
  const footnotes = useMemo(() => collectFootnotes(markdown), [markdown])

  const components = useMemo(() => {
    function Anchor({ href = '', children, ...rest }) {
      // 각주 참조(`[^1]`)는 위키 링크가 아니다 — 근거 툴팁을 붙여 읽던 자리에서 확인하게 한다.
      const footnote = footnoteLabelFromHref(href)
      if (footnote) {
        return (
          <FootnoteRef
            label={footnote}
            note={footnotes[footnote]}
            href={href}
            id={rest.id}
            className={`focus-ring rounded bg-primary-100 px-[5.5px] py-[3px] text-slate-900 no-underline hover:bg-primary-200 ${ANCHOR_OFFSET}`}
          >
            {children}
          </FootnoteRef>
        )
      }

      const internal = INTERNAL_LINK.exec(href)
      if (internal) {
        const wikiId = wikiIdByPageKey?.get(String(internal[1]))
        if (!wikiId) {
          return (
            <span
              className="cursor-not-allowed text-slate-400 line-through"
              title="존재하지 않거나 접근할 수 없는 Wiki입니다"
            >
              {children}
            </span>
          )
        }
        return (
          <a
            href={`/wiki/${wikiId}`}
            onClick={(e) => {
              e.preventDefault()
              navigate(`/wiki/${wikiId}`)
            }}
            className="text-primary-600 underline-offset-2 hover:underline"
          >
            {children}
          </a>
        )
      }
      const isExternal = /^https?:\/\//.test(href)
      return (
        <a
          href={href}
          target={isExternal ? '_blank' : undefined}
          rel={isExternal ? 'noopener noreferrer' : undefined}
          className="text-primary-600 underline-offset-2 hover:underline"
        >
          {children}
        </a>
      )
    }

    // react-markdown v9는 커스텀 컴포넌트에 hast `node`를 넘긴다. DOM에 spread되면 경고가 나므로
    // 필요한 값(children, GFM 표 정렬용 style)만 받는다.
    return {
      a: Anchor,
      h1: ({ children }) => (
        <h1
          id={headingId(headingText(children))}
          className={`mt-7 mb-2 text-[1.375rem] leading-snug font-bold tracking-tight text-slate-900 ${ANCHOR_OFFSET}`}
        >
          {children}
        </h1>
      ),
      h2: ({ children, className }) => {
        // 각주 묶음 제목은 본문 절 제목이 아니다 — 작고 옅은 라벨로 낸다.
        if (String(className ?? '').includes('wiki-footnote-label')) {
          return (
            <h2 id="footnote-label" className="mb-2 text-xs font-semibold text-slate-500">
              {children}
            </h2>
          )
        }
        const id = headingId(headingText(children))
        return (
          <h2 id={id} className={`mt-7 mb-2 text-lg leading-snug font-bold tracking-tight text-slate-900 ${ANCHOR_OFFSET}`}>
            {children}
          </h2>
        )
      },
      h3: ({ children }) => {
        const id = headingId(headingText(children))
        return (
          <h3 id={id} className={`mt-5 mb-1.5 text-base font-bold text-slate-900 ${ANCHOR_OFFSET}`}>
            {children}
          </h3>
        )
      },
      mark: EvidenceMark,
      // 각주 참조 번호. 본문 흐름을 끊지 않게 작게 둔다.
      sup: ({ children }) => (
        // 맨 앞의 글자(낱말 잇기)가 번호만 다음 줄로 떨어지는 것을 막는다. 번호도 글자처럼 흘러야 통한다.
        <sup className="top-0 align-[1px] text-xs leading-none font-bold">
          {'\u2060'}
          {children}
        </sup>
      ),
      section: ({ children, ...rest }) =>
        'data-footnotes' in rest ? <FootnoteSection>{children}</FootnoteSection> : <section>{children}</section>,
      p: ({ children }) => <p className="my-2.5 text-[0.96875rem] leading-[1.75] text-slate-700">{children}</p>,
      ul: ({ children }) => <ul className="my-2.5 list-disc space-y-1 pl-5 text-[0.96875rem] leading-[1.75] text-slate-700">{children}</ul>,
      ol: ({ children }) => <ol className="my-2.5 list-decimal space-y-1 pl-5 text-[0.96875rem] leading-[1.75] text-slate-700">{children}</ol>,
      blockquote: ({ children }) => (
        <blockquote className="my-3 border-l-4 border-slate-200 pl-4 text-slate-600">{children}</blockquote>
      ),
      code: ({ children }) => (
        <code className="rounded bg-slate-100 px-1 py-0.5 text-[0.85em] text-primary-700">{children}</code>
      ),
      pre: ({ children }) => {
        // 코드블록의 언어가 mermaid 면 다이어그램으로 렌더한다. (그 외 코드는 기존 코드박스)
        const codeElement = Array.isArray(children) ? children[0] : children
        const codeClassName = codeElement?.props?.className ?? ''
        if (/\blanguage-mermaid\b/.test(codeClassName)) {
          const raw = codeElement.props.children
          const code = (Array.isArray(raw) ? raw.join('') : String(raw ?? '')).replace(/\n$/, '')
          return <MermaidBlock code={code} />
        }
        return (
          <pre className="thin-scroll my-3 overflow-x-auto rounded-lg bg-slate-900 p-4 text-sm text-slate-100 [&_code]:bg-transparent [&_code]:p-0 [&_code]:text-inherit">
            {children}
          </pre>
        )
      },
      // 표는 본문 폭을 넘어도 된다 — 수치 표가 좁은 단에 갇히면 줄바꿈으로 읽기 어려워진다.
      // `tabular-nums` 로 숫자 폭을 고정해 열이 흔들리지 않게 한다.
      table: ({ children }) => (
        <div className="thin-scroll my-3 overflow-x-auto">
          <table className="w-full border-collapse text-[0.90625rem] text-slate-700">{children}</table>
        </div>
      ),
      // 세로선과 얼룩 없이 가로선만 긋는다.
      th: ({ children, style }) => (
        <th style={style} className="border-b border-slate-200 py-2 pr-4 text-left text-sm font-semibold whitespace-nowrap text-slate-500">
          {children}
        </th>
      ),
      td: ({ children, style }) => (
        <td style={style} className="border-b border-slate-200 py-2 pr-4 tabular-nums">{children}</td>
      ),
    }
  }, [navigate, wikiIdByPageKey, footnotes])

  return (
    <ReactMarkdown
      // `remarkFrontmatter` 가 없으면 본문 맨 앞의 `---` YAML 블록이 frontmatter 로 파싱되지
      // 않아 **제목처럼 렌더링된다** — `title: ... description: ... tags: [...]` 가 큰 글씨로
      // 화면에 찍혔다. 이 플러그인이 그 블록을 yaml 노드로 만들고, 렌더러가 없어 버려진다.
      remarkPlugins={[[remarkGfm, { singleTilde: false }], remarkFrontmatter]}
      // 각주 묶음 앞에 remark 가 넣는 기본 제목이 영문 `Footnotes` 였다 — 한국어 화면에 그것만
      // 튀었다. 저장된 본문에는 없는 글자이므로(생성 위키 전수 확인) 여기서 말을 정한다.
      remarkRehypeOptions={{
        footnoteLabel: '출처',
        // 각주 묶음 제목에 표식을 달아 본문 `h2` 와 구분한다 — 본문 제목 크기를 그대로
        // 물려받으면 각주가 새 절처럼 보인다.
        footnoteLabelProperties: { className: ['wiki-footnote-label'] },
        footnoteBackLabel: '본문으로 돌아가기',
      }}
      rehypePlugins={[rehypeEvidence, rehypeKeepUnits]}
      components={components}
    >
      {markdown ?? ''}
    </ReactMarkdown>
  )
}

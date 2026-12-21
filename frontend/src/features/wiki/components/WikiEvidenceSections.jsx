import { Link } from 'react-router-dom'
import { ExternalLink } from 'lucide-react'
import { cn } from '@/shared/lib/cn'
import { displayQuote } from '../footnotes'

const NO_QUOTES = []
// 문서 하나에서 이만큼까지는 펼쳐 두고, 나머지는 눌러서 본다.
const QUOTES_SHOWN = 3

// 본문 끝에 이어지는 근거 문서와 관련 위키. 근거 표시가 이 제품의 핵심이라 어떤 폭에서도 접지 않는다.
//
// 파일과 그 파일에서 인용한 원문을 한자리에 둔다. 파일을 누르면 본문에서 그 문서를 근거로 쓴 문장이
// 칠해지고, 원본 파일은 옆 단추로 연다. 본문 각주에 나오지 않는 문서는 칠할 문장이 없으므로 원본만 열 수 있다.
// 종이에는 근거 문서와 인용한 원문만 찍는다. 누르는 단추, 화면에서만 쓰는 안내, 관련 위키는 찍지 않는다.
export default function WikiEvidenceSections({
  ref,
  documents,
  quotes,
  missing,
  related,
  cited,
  activeId,
  onSelect,
  onPreview,
}) {
  const hasSources = documents.length > 0 || missing.length > 0
  if (!hasSources && !related.length) return null

  return (
    <footer ref={ref} className={cn('mt-7 scroll-mt-16 border-t border-slate-200 pt-4', !hasSources && 'print:hidden')}>
      {hasSources && (
        <section>
          <h2 className="text-sm font-bold text-slate-900">근거 문서</h2>
          {cited.size > 0 && (
            <p className="mt-0.5 text-xs text-slate-500 print:hidden">누르면 이 문서에서 나온 문장을 본문에 칠합니다.</p>
          )}
          <ul className="mt-2.5 space-y-2.5">
            {documents.map((document, index) => (
              <EvidenceDocument
                key={document.documentId}
                number={index + 1}
                document={document}
                quotes={quotes[document.documentId]}
                cited={cited.has(String(document.documentId))}
                active={activeId === String(document.documentId)}
                onSelect={onSelect}
                onPreview={onPreview}
              />
            ))}
            {missing.map((source) => (
              <li key={source.number} className="rounded-lg border border-dashed border-slate-300 bg-white">
                <div className="flex min-w-0 flex-wrap items-center gap-x-2 py-2.5 px-3 text-sm">
                  <SourceNumber>{source.number}</SourceNumber>
                  <span className="min-w-0 truncate font-semibold text-slate-600">{source.name ?? '이름이 적히지 않은 파일'}</span>
                  <span className="text-xs text-slate-500">지금은 없는 파일</span>
                </div>
                <Quotes items={source.quotes} />
              </li>
            ))}
          </ul>
        </section>
      )}

      {related.length > 0 && (
        <section className={cn(hasSources && 'mt-6', 'print:hidden')}>
          <h2 className="text-sm font-bold text-slate-900">관련 위키</h2>
          <ul className="mt-1.5 flex flex-wrap gap-x-5 gap-y-1.5 text-sm">
            {related.map((wiki) => (
              <li key={wiki.wikiId}>
                <Link to={`/wiki/${wiki.wikiId}`} className="focus-ring rounded-sm font-semibold text-primary-700 hover:underline">
                  {wiki.title}
                </Link>
              </li>
            ))}
          </ul>
        </section>
      )}
    </footer>
  )
}

function SourceNumber({ active, children }) {
  return (
    <span
      className={cn(
        'grid h-[18px] min-w-[18px] shrink-0 place-items-center rounded px-1 text-xs leading-none font-bold text-slate-900',
        active ? 'bg-white' : 'bg-primary-100',
      )}
    >
      {children}
    </span>
  )
}

function EvidenceDocument({ number, document, quotes, cited, active, onSelect, onPreview }) {
  const name = document.originalFileName
  const label = (
    <>
      <SourceNumber active={active}>{number}</SourceNumber>
      <span className="min-w-0 truncate" title={name}>
        {name}
      </span>
    </>
  )
  const main = 'flex min-w-0 flex-1 items-center gap-2 py-2.5 pl-3 text-left text-sm font-semibold text-slate-900'

  return (
    <li
      className={cn(
        'overflow-hidden rounded-lg border transition-colors',
        active ? 'border-primary-600 bg-evidence' : 'border-slate-300 bg-white',
      )}
    >
      <div className="flex items-stretch">
        {cited ? (
          <button
            type="button"
            aria-pressed={active}
            onClick={() => onSelect(String(document.documentId))}
            className={cn(main, 'focus-ring-inset rounded-l-lg', !active && 'hover:bg-primary-50')}
          >
            {label}
          </button>
        ) : (
          <span className={main}>{label}</span>
        )}
        <button
          type="button"
          onClick={() => onPreview(document)}
          aria-label={`${name} 원본 보기`}
          title="원본 보기"
          className="focus-ring-inset flex w-10 shrink-0 items-center justify-center rounded-r-lg text-slate-500 hover:text-primary-700 print:hidden"
        >
          <ExternalLink className="size-4" />
        </button>
      </div>
      <Quotes items={quotes} />
    </li>
  )
}

// 그 문서에서 인용한 원문. 본문 문장과 대조할 수 있게 원문 그대로 둔다.
function Quotes({ items = NO_QUOTES }) {
  if (!items.length) return null
  const rest = items.slice(QUOTES_SHOWN)
  return (
    <div className="pr-4 pb-3 pl-[38px] text-[13px] leading-relaxed text-slate-600">
      <QuoteList items={items.slice(0, QUOTES_SHOWN)} />
      {rest.length > 0 && (
        <details className="mt-1.5 print:hidden">
          <summary className="focus-ring w-max cursor-pointer rounded-sm text-slate-500 hover:text-primary-700">
            인용 {rest.length}개 더 보기
          </summary>
          <div className="mt-1.5">
            <QuoteList items={rest} />
          </div>
        </details>
      )}
      {/* 접어 둔 인용은 인쇄되지 않는다. 종이에는 모두 남긴다. */}
      {rest.length > 0 && (
        <div className="mt-1 hidden print:block">
          <QuoteList items={rest} />
        </div>
      )}
    </div>
  )
}

function QuoteList({ items }) {
  return (
    <ul className="space-y-1">
      {items.map(({ location, quote }) => (
        <li key={`${location}|${quote}`}>
          {location && <span className="mr-2 text-slate-500">{location}</span>}
          {quote && displayQuote(quote)}
        </li>
      ))}
    </ul>
  )
}

import { Link } from 'react-router-dom'
import { ExternalLink } from 'lucide-react'
import { cn } from '@/shared/lib/cn'

// 본문 끝에 이어지는 근거 문서와 관련 위키. 근거 표시가 이 제품의 핵심이라 어떤 폭에서도 접지 않는다.
//
// 근거 문서를 누르면 본문에서 그 문서를 근거로 쓴 문장이 칠해진다. 원본 파일은 옆 단추로 연다.
// 본문 각주에 나오지 않는 문서는 칠할 문장이 없으므로 원본만 열 수 있다.
export default function WikiEvidenceSections({ ref, documents, related, cited, activeId, onSelect, onPreview }) {
  if (!documents.length && !related.length) return null

  return (
    <footer ref={ref} className="mt-7 scroll-mt-16 border-t border-slate-200 pt-4">
      {documents.length > 0 && (
        <section>
          <h2 className="text-sm font-bold text-slate-900">근거 문서</h2>
          {cited.size > 0 && (
            <p className="mt-0.5 text-xs text-slate-500">누르면 이 문서에서 나온 문장을 본문에 칠합니다.</p>
          )}
          <ul className="mt-2.5 grid grid-cols-[repeat(auto-fill,minmax(min(100%,20rem),1fr))] gap-2.5">
            {documents.map((document, index) => (
              <EvidenceDocument
                key={document.documentId}
                number={index + 1}
                document={document}
                cited={cited.has(String(document.documentId))}
                active={activeId === String(document.documentId)}
                onSelect={onSelect}
                onPreview={onPreview}
              />
            ))}
          </ul>
        </section>
      )}

      {related.length > 0 && (
        <section className={documents.length > 0 ? 'mt-6' : undefined}>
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

function EvidenceDocument({ number, document, cited, active, onSelect, onPreview }) {
  const name = document.originalFileName
  const label = (
    <>
      <span
        className={cn(
          'grid h-[18px] min-w-[18px] shrink-0 place-items-center rounded px-1 text-xs leading-none font-bold text-slate-900',
          active ? 'bg-white' : 'bg-primary-100',
        )}
      >
        {number}
      </span>
      <span className="min-w-0 truncate" title={name}>
        {name}
      </span>
    </>
  )
  const main = 'flex min-w-0 flex-1 items-center gap-2 py-2.5 pl-3 text-left text-sm font-semibold text-slate-900'

  return (
    <li
      className={cn(
        'flex items-stretch overflow-hidden rounded-lg border transition-colors',
        active ? 'border-primary-600 bg-evidence' : 'border-slate-300 bg-white',
      )}
    >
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
        className="focus-ring-inset flex w-10 shrink-0 items-center justify-center rounded-r-lg text-slate-500 hover:text-primary-700"
      >
        <ExternalLink className="size-4" />
      </button>
    </li>
  )
}

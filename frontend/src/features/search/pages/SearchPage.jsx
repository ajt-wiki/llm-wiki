import { useState } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { BookOpen, CalendarDays, RotateCw, Sparkles } from 'lucide-react'
import { Button } from '@/components/ui'
import LoadError from '@/components/ui/LoadError'
import ChatMarkdown from '@/features/wiki/components/ChatMarkdown'
import SourceDocuments from '@/features/wiki/components/SourceDocuments'
import WikiSourcePreviewModal from '@/features/wiki/components/WikiSourcePreviewModal'
import { useWiki, useWikiSpaces } from '@/features/wiki/queries'
import { draftFromQuestion, inquiryDraftState } from '@/features/inquiry/inquiryDraft'
import { cn } from '@/shared/lib/cn'
import { dayLabel } from '@/shared/lib/dateLabel'
import { useListConditions } from '@/shared/lib/listAddress'
import BigSearch from '../components/BigSearch'
import { useAnswer, useDocumentHits, useWikiMatches } from '../queries'
import { isQuestion, markTerms, searchTerms } from '../searchTerms'

// 찾은 결과. 위키 본문에서 찾은 것을 곧바로 보여 주고, 원본 문서가 뒤따른다. AI에게 묻는 것은 그다음 단계다 —
// 느리고 돈이 들어, 찾은 위키로 모자랄 때만 누른다. 물어보면 답과 근거가 찾은 목록 위에 온다.
export default function SearchPage() {
  const [params] = useSearchParams()
  const query = (params.get('q') ?? '').trim()

  if (!query) {
    return (
      <div className="mx-auto w-full max-w-[760px] pt-6 lg:pt-16">
        <BigSearch autoFocus />
      </div>
    )
  }
  // 다른 말로 다시 찾으면 탭과 쪽을 새로 시작한다(찾기 칸은 `q`만 담은 주소로 보낸다).
  return <Results key={query} query={query} />
}

const useSpaceName = () => {
  const { data: spaces = [] } = useWikiSpaces()
  return (scopeKey) => spaces.find((space) => space.scopeKey === scopeKey)?.name
}

// 고른 탭과 「물어보기」를 누른 것을 주소에 둔다. 찾은 위키를 보고 뒤로 왔을 때 그대로다(답은 캐시에서 다시 그린다).
const CONDITIONS = { tab: 'all', ask: '' }

function Results({ query }) {
  const [conditions, change] = useListConditions(CONDITIONS)

  return (
    <div className="mx-auto w-full max-w-[780px] pt-2">
      <h2 className="text-2xl leading-snug font-bold tracking-tight text-slate-900">{query}</h2>
      <Answer query={query} asked={conditions.ask === '1'} onAsk={() => change({ ask: '1' })} />
      <Hits query={query} tab={conditions.tab} onTab={(tab) => change({ tab })} />
    </div>
  )
}

function Answer({ query, asked, onAsk }) {
  const { data, error, isError, isFetching, refetch } = useAnswer(query, { enabled: asked })

  if (!asked) {
    return (
      <div className="mt-4 flex flex-wrap items-center gap-x-3 gap-y-2">
        <Button variant={isQuestion(query) ? 'primary' : 'outline'} onClick={onAsk}>
          <Sparkles className="size-4" />
          AI에게 물어보기
        </Button>
        <span className="text-sm text-slate-500">아래 위키로 모자라면 AI가 읽고 답을 정리해 줍니다.</span>
      </div>
    )
  }
  if (data) {
    const sources = data.sources ?? []
    return (
      <div className="mt-3">
        <div className="max-w-[42em] text-base text-slate-700 [&_li]:leading-[1.8] [&_p]:leading-[1.8] [&_strong]:text-slate-900">
          <ChatMarkdown markdown={data.answer} tone="agent" />
        </div>
        {sources.length > 0 ? (
          <>
            <div className="mt-3.5 flex gap-3 text-sm text-slate-500">
              <span className="shrink-0 pt-1.5">근거</span>
              <ul className="min-w-0 space-y-2">
                {sources.map((source) => (
                  <Source key={`${source.type}-${source.wikiId ?? source.scheduleId}`} source={source} />
                ))}
              </ul>
            </div>
            <p className="mt-3 text-sm text-slate-500">
              답이 부족하면 <AskPersonLink query={query} />
            </p>
          </>
        ) : (
          <p className="mt-3 text-sm text-slate-500">
            근거로 삼은 위키가 없습니다. <AskPersonLink query={query} />
          </p>
        )}
      </div>
    )
  }
  if (isError && !isFetching) {
    return (
      <div className="mt-4 text-sm text-slate-600">
        <p>답을 받지 못했습니다. {error?.message}</p>
        <Button variant="outline" size="sm" onClick={() => refetch()} className="mt-2.5">
          <RotateCw className="size-3.5" />
          다시 물어보기
        </Button>
      </div>
    )
  }
  return (
    <div className="mt-4" aria-live="polite">
      <div className="animate-pulse space-y-2.5">
        <div className="h-4 w-11/12 max-w-[40em] rounded bg-slate-100" />
        <div className="h-4 w-3/5 max-w-[40em] rounded bg-slate-100" />
      </div>
      <p className="mt-3 text-sm text-slate-500">AI가 위키와 일정을 읽고 있습니다. 찾은 자료는 아래에서 먼저 볼 수 있습니다.</p>
    </div>
  )
}

// 물어본 말을 문의 쓰기 화면에 채워 넘긴다. 같은 말을 다시 적지 않게 한다.
function AskPersonLink({ query }) {
  return (
    <Link
      to="/inquiries/new"
      state={inquiryDraftState(draftFromQuestion(query))}
      className="focus-ring rounded-sm font-semibold text-primary-700 hover:underline"
    >
      담당자에게 문의하기
    </Link>
  )
}

const CHIP =
  'focus-ring inline-flex max-w-full items-center gap-2 rounded-lg border border-slate-300 bg-white px-3 py-1.5 font-semibold text-slate-900 transition-colors hover:border-primary-400 hover:bg-primary-50'

function Source({ source }) {
  const isWiki = source.type === 'wiki' && source.wikiId
  const { data: wiki } = useWiki(isWiki ? source.wikiId : undefined)
  const spaceName = useSpaceName()(wiki?.scopeKey)
  const changed = dayLabel(wiki?.updatedAt)
  const Icon = isWiki ? BookOpen : CalendarDays

  return (
    <li className="flex flex-wrap items-center gap-x-2.5 gap-y-1">
      <Link to={isWiki ? `/wiki/${source.wikiId}` : '/calendar'} className={CHIP}>
        <Icon className="size-4 shrink-0 text-primary-600" />
        <span className="truncate">{source.title}</span>
      </Link>
      <span>
        {isWiki ? [spaceName && `${spaceName} 공간`, changed && `${changed}에 바뀜`].filter(Boolean).join(', ') : '일정'}
      </span>
      {isWiki && <SourceDocuments documents={source.evidenceDocuments} className="w-full" />}
    </li>
  )
}

const TABS = [
  { value: 'all', label: '전체' },
  { value: 'wiki', label: '위키' },
  { value: 'document', label: '원본 문서' },
]

const fromMatch = (match) => ({
  kind: 'wiki',
  id: match.wikiId,
  title: match.title,
  text: match.snippet,
  section: match.section,
  spaceName: match.spaceName,
  scopeKey: match.scopeKey,
  at: match.updatedAt,
})

function Hits({ query, tab, onTab }) {
  const terms = searchTerms(query)
  const wikis = useWikiMatches(terms.join(' '))
  const documents = useDocumentHits(terms)
  const [preview, setPreview] = useState(null)
  const nameOf = useSpaceName()

  const wikiHits = (wikis.data?.pages ?? []).flatMap((page) => page.items.map(fromMatch))
  const wikiCount = wikis.data?.pages?.[0]?.totalCount ?? wikiHits.length
  const counts = { all: wikiCount + documents.hits.length, wiki: wikiCount, document: documents.hits.length }
  const showWikis = tab !== 'document'
  const showDocuments = tab !== 'wiki'
  const isLoading = (showWikis && wikis.isLoading) || (showDocuments && documents.isLoading)
  // 보이는 쪽 하나라도 찾지 못했으면, 찾은 것이 없을 때 「없습니다」 대신 찾지 못했다고 알린다.
  const isError = (showWikis && wikis.isError) || (showDocuments && documents.isError)
  const retry = () => Promise.all([showWikis && wikis.refetch(), showDocuments && documents.refetch()])
  const shownWikis = showWikis ? wikiHits : []
  const shownDocuments = showDocuments ? documents.hits : []
  const item = (hit) => (
    <Hit
      key={`${hit.kind}-${hit.id}`}
      hit={hit}
      terms={terms}
      spaceName={hit.spaceName ?? nameOf(hit.scopeKey)}
      onPreview={setPreview}
    />
  )

  return (
    <section aria-label="찾은 자료" className="mt-9">
      <div className="flex gap-6 border-b border-slate-200 text-sm">
        {TABS.map(({ value, label }) => (
          <button
            key={value}
            type="button"
            aria-pressed={tab === value}
            onClick={() => onTab(value)}
            className={cn(
              'focus-ring -mb-px border-b-2 py-2.5 font-semibold transition-colors',
              tab === value ? 'border-primary-600 text-slate-900' : 'border-transparent text-slate-500 hover:text-slate-900',
            )}
          >
            {`${label} ${wikis.isLoading || documents.isLoading ? '' : counts[value]}`.trim()}
          </button>
        ))}
      </div>

      {isLoading ? (
        <div className="animate-pulse" aria-label="불러오는 중">
          {[60, 45, 52].map((width) => (
            <div key={width} className="space-y-2 border-b border-slate-200 py-4">
              <div className="h-4 rounded bg-slate-100" style={{ width: `${width / 2}%` }} />
              <div className="h-3.5 rounded bg-slate-100" style={{ width: `${width}%` }} />
            </div>
          ))}
        </div>
      ) : shownWikis.length + shownDocuments.length === 0 ? (
        <div className="py-8 text-sm leading-6 text-slate-600">
          <p className="font-semibold text-slate-900">
            {isError ? '자료를 찾는 중에 문제가 생겼습니다' : '찾은 자료가 없습니다'}
          </p>
          <p className="mt-1">
            {isError
              ? '잠시 뒤에 다시 찾아 주세요.'
              : '낱말을 줄이거나 다른 말로 찾아 보세요. 들어가 있는 공간에서만 찾습니다.'}
          </p>
          {isError ? (
            <Button variant="outline" size="sm" onClick={retry} loading={wikis.isFetching || documents.isFetching} className="mt-3">
              <RotateCw className="size-4" /> 다시 시도
            </Button>
          ) : (
            <p className="mt-2">
              <AskPersonLink query={query} />
            </p>
          )}
        </div>
      ) : (
        <>
          {shownWikis.length > 0 && <ul>{shownWikis.map(item)}</ul>}
          {showWikis && wikis.hasNextPage && (
            <Button
              variant="outline"
              size="sm"
              onClick={() => wikis.fetchNextPage()}
              loading={wikis.isFetchingNextPage}
              className="mt-3"
            >
              위키 더 보기
            </Button>
          )}
          {shownDocuments.length > 0 && <ul className={cn(shownWikis.length > 0 && 'mt-3')}>{shownDocuments.map(item)}</ul>}
          {isError && <LoadError compact onRetry={retry} title="일부 자료는 찾지 못했습니다." className="mt-3" />}
          <p className="pt-4 text-sm text-slate-500">
            찾는 내용이 없으면 <AskPersonLink query={query} />
          </p>
        </>
      )}
      {showDocuments && documents.truncated && !isLoading && (
        <p className="pt-4 text-xs text-slate-500">
          원본 문서가 많아 낱말마다 최근 것부터 50개씩만 보여 줍니다. 낱말을 더 적으면 줄어듭니다.
        </p>
      )}

      <WikiSourcePreviewModal open={Boolean(preview)} evidenceDocument={preview} onClose={() => setPreview(null)} />
    </section>
  )
}

const TITLE = 'focus-ring rounded-sm text-left text-base font-bold text-primary-700 hover:underline'

function Hit({ hit, terms, spaceName, onPreview }) {
  const isWiki = hit.kind === 'wiki'
  const title = <Marked text={hit.title} terms={terms} />

  return (
    <li className="border-b border-slate-200 py-3.5">
      {isWiki ? (
        <Link to={`/wiki/${hit.id}`} className={TITLE}>
          {title}
        </Link>
      ) : (
        <button
          type="button"
          onClick={() => onPreview({ documentId: hit.id, originalFileName: hit.title })}
          className={cn(TITLE, 'break-all')}
        >
          {title}
        </button>
      )}
      {hit.text && (
        <p className="mt-0.5 line-clamp-2 text-sm leading-6 text-slate-700">
          <Marked text={hit.text} terms={terms} />
        </p>
      )}
      <p className="mt-0.5 text-xs text-slate-500">
        {[isWiki ? '위키' : '원본 문서', spaceName, hit.section && `「${hit.section}」 부분`, dayLabel(hit.at)]
          .filter(Boolean)
          .join(', ')}
      </p>
    </li>
  )
}

function Marked({ text, terms }) {
  return markTerms(text, terms).map((part, index) =>
    part.hit ? (
      <mark key={index} className="evidence-mark">
        {part.text}
      </mark>
    ) : (
      part.text
    ),
  )
}

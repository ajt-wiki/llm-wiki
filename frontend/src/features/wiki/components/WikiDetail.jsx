import { Suspense, lazy, useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { EmptyState } from '@/components/ui'
import LoadError from '@/components/ui/LoadError'
import SpaceName from '@/components/ui/SpaceName'
import { dayLabel } from '@/shared/lib/dateLabel'
import { isMissing } from '@/shared/lib/loadError'
import { numberSources, quotesBySource } from '../evidence'
import { collectFootnotes } from '../footnotes'
import { extractHeadings, withoutTitleHeading } from '../headings'
import { useWiki, useWikis, useWikiSpaces } from '../queries'
import { EvidenceContext } from './EvidenceContext'
import WikiArticleBar from './WikiArticleBar'
import WikiEvidenceSections from './WikiEvidenceSections'
import WikiMarkdown from './WikiMarkdown'
import WikiSourcePreviewModal from './WikiSourcePreviewModal'

// 관계 그림을 그리는 코드가 커서(위키를 읽는 데는 필요 없다) 처음 열 때 받는다.
const WikiRelationGraphDialog = lazy(() => import('./WikiRelationGraphDialog'))

const NO_ITEMS = []

// 위키 한 건. 제목 → 한 줄 정보 → 본문 → 근거 문서. 본문을 읽으러 온 화면이라 앞에 아무것도 두지 않는다.
// 다른 위키로 넘어가면 고른 근거가 남지 않도록 부르는 쪽에서 key={wikiId} 를 준다.
export default function WikiDetail({ wikiId, onEdit }) {
  const articleRef = useRef(null)
  const sourcesRef = useRef(null)
  const [previewDoc, setPreviewDoc] = useState(null)
  const [relationsOpen, setRelationsOpen] = useState(false)
  const [activeId, setActiveId] = useState(null)
  const { data: wiki, isLoading, isError, error, refetch } = useWiki(wikiId)
  const { data: scopeWikiPage } = useWikis(wiki ? { scopeKey: wiki.scopeKey, size: 100 } : undefined)

  const { data: spaces = [] } = useWikiSpaces()
  const spaceName = spaces.find((space) => space.scopeKey === wiki?.scopeKey)?.name

  const currentListItem = (scopeWikiPage?.items ?? []).find(
    (item) => String(item.wikiId) === String(wikiId),
  )
  // 본문 내부 링크(`pages/{pageKey}.md`)의 마지막 세그먼트 → wikiId.
  // 에이전트 발급 주소는 pageKey, 구형 주소는 wikiId 라서 두 열쇠를 모두 넣는다. (S15P11B106-300)
  const wikiIdByPageKey = useMemo(() => {
    const map = new Map()
    const put = (item) => {
      if (!item?.wikiId) return
      const id = String(item.wikiId)
      map.set(id, id)
      if (item.pageKey) map.set(String(item.pageKey), id)
    }
    ;(scopeWikiPage?.items ?? []).forEach(put)
    ;(wiki?.relatedWikis ?? []).forEach(put)
    if (wiki) put(currentListItem ?? { wikiId: wiki.wikiId })
    return map
  }, [wiki, scopeWikiPage, currentListItem])

  const documents = wiki?.evidenceDocuments ?? NO_ITEMS
  const markdown = useMemo(() => withoutTitleHeading(wiki?.contentMarkdown, wiki?.title), [wiki])
  const headings = useMemo(() => extractHeadings(markdown), [markdown])
  const { byLabel, cited } = useMemo(
    () => numberSources(collectFootnotes(markdown), documents),
    [markdown, documents],
  )
  const { quotes, missing } = useMemo(() => quotesBySource(byLabel), [byLabel])
  const select = useCallback((documentId) => setActiveId((current) => (current === documentId ? null : documentId)), [])
  const evidence = useMemo(() => ({ byLabel, activeId, onSelect: select }), [byLabel, activeId, select])

  // 근거 문서 단추는 본문 아래에 있다. 칠한 문장이 모두 화면 밖이면 눌러도 아무 일이 없어 보이므로
  // 첫 문장으로 올려 준다. 하나라도 보이면 움직이지 않는다.
  useEffect(() => {
    if (!activeId) return
    const marks = [...(articleRef.current?.querySelectorAll('[data-active]') ?? [])]
    const visible = marks.some((mark) => {
      const { top, bottom } = mark.getBoundingClientRect()
      return top >= 100 && bottom <= window.innerHeight
    })
    if (!visible) marks[0]?.scrollIntoView({ behavior: 'smooth', block: 'center' })
  }, [activeId])

  // 실제 레이아웃(제목·한 줄 정보·본문 문단) 모양을 흉내낸다 — 빙글빙글 도는 스피너보다
  // "곧 이 모양으로 채워진다"는 정보를 더 준다.
  if (isLoading) {
    return (
      <div className="animate-pulse" aria-label="불러오는 중">
        <div className="h-8 w-2/5 rounded-lg bg-slate-100" />
        <div className="mt-3 h-4 w-3/5 rounded bg-slate-100" />
        <div className="mt-8 space-y-3">
          {['100%', '92%', '80%', '100%', '75%'].map((width, index) => (
            <div key={index} className="h-4 rounded bg-slate-100" style={{ width }} />
          ))}
        </div>
      </div>
    )
  }

  // 없거나 볼 수 없는 위키(403·404)만 「찾을 수 없다」고 한다. 잠깐 실패한 것은 다시 시도하게 한다.
  if (!wiki && isError && !isMissing(error)) {
    return <LoadError error={error} onRetry={refetch} title="위키를 불러오지 못했습니다." />
  }

  // 받아 둔 위키가 있으면 잠깐 실패해도 그대로 보인다.
  if (!wiki || isMissing(error)) {
    return (
      <EmptyState
        title="위키를 찾을 수 없습니다"
        description="삭제되었거나 접근 권한이 없는 문서일 수 있습니다."
      />
    )
  }

  // data-print-root: 「인쇄·PDF로 저장」을 누르면 이 칸만 찍힌다(index.css 의 인쇄 규칙).
  return (
    <div className="min-w-0" data-print-root>
      {/* 왼쪽 목록에서 다른 공간을 골라도 본문은 그대로라, 이 글이 어느 공간의 것인지 여기에 적는다. */}
      {spaceName && <SpaceName scopeKey={wiki.scopeKey} name={spaceName} className="mb-2 text-sm text-slate-600" />}
      <h1 className="text-[1.625rem] leading-tight font-extrabold tracking-tight text-slate-900 sm:text-[1.8125rem]">
        {wiki.title}
      </h1>
      {/* 화면에서는 아래 도구 줄에 적는다. 종이에는 도구 줄을 찍지 않으니 여기에 남긴다. */}
      <p className="mt-1 hidden text-sm print:block">{dayLabel(wiki.updatedAt)}에 바뀜</p>
      <WikiArticleBar
        wiki={wiki}
        headings={headings}
        onShowSources={() => sourcesRef.current?.scrollIntoView({ behavior: 'smooth', block: 'start' })}
        onShowRelations={() => setRelationsOpen(true)}
        onEdit={onEdit}
      />

      {/* 한 줄이 너무 길어지지 않게 하는 폭은 부르는 화면이 정한다. 여기서 또 줄이면 제목 줄보다 글이 좁아진다. */}
      <article ref={articleRef} className="min-w-0 pt-5 [&>:first-child]:mt-0">
        <EvidenceContext value={evidence}>
          <WikiMarkdown markdown={markdown} wikiIdByPageKey={wikiIdByPageKey} />
        </EvidenceContext>
      </article>

      <WikiEvidenceSections
        ref={sourcesRef}
        documents={documents}
        quotes={quotes}
        missing={missing}
        related={wiki.relatedWikis ?? NO_ITEMS}
        cited={cited}
        activeId={activeId}
        onSelect={select}
        onPreview={setPreviewDoc}
      />

      {relationsOpen && (
        <Suspense fallback={null}>
          <WikiRelationGraphDialog
            open
            onClose={() => setRelationsOpen(false)}
            wikiId={wikiId}
            onDocumentClick={({ documentId, fileName }) => {
              setRelationsOpen(false)
              setPreviewDoc({ documentId, originalFileName: fileName })
            }}
          />
        </Suspense>
      )}
      <WikiSourcePreviewModal
        open={Boolean(previewDoc)}
        evidenceDocument={previewDoc}
        onClose={() => setPreviewDoc(null)}
      />
    </div>
  )
}

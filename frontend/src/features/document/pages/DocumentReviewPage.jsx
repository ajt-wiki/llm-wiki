import { useState } from 'react'
import { useSearchParams } from 'react-router-dom'
import { ClipboardCheck } from 'lucide-react'
import { EmptyState, Select, Spinner } from '@/components/ui'
import LoadError from '@/components/ui/LoadError'
import { SpaceTab } from '@/components/ui/SpaceName'
import SplitView, { SplitList } from '@/components/layout/SplitView'
import { useAuth } from '@/hooks/useAuth'
import { dayLabel } from '@/shared/lib/dateLabel'
import { useDocuments } from '../queries'
import { PENDING_REVIEWS } from '../usePendingReviewCount'
import { DEFAULT_REVIEW_SORT, REVIEW_SORTS, groupReviews, nextReviewId, reviewSortOf } from '../reviewOrder'
import DocumentReviewPanel from '../components/DocumentReviewPanel'

// 자료 승인. 왼쪽에서 고른 순서대로 고르고, 오른쪽에서 내용을 보고 정한다.
export default function DocumentReviewPage() {
  const { canManageSpace } = useAuth()
  const [searchParams, setSearchParams] = useSearchParams()
  const sort = reviewSortOf(searchParams.get('sort'))
  const [selectedId, setSelectedId] = useState(null)
  const { data, isLoading, error, refetch } = useDocuments(PENDING_REVIEWS)
  // 목록에는 내가 다른 공간에 올리고 승인을 기다리는 자료도 섞여 온다.
  const documents = (data?.items ?? []).filter((document) => canManageSpace(document.scopeKey))
  // 한 번에 100건만 받는다. 서버에 더 있으면 개수가 전부인 것처럼 보이지 않게 한다.
  const more = Boolean(data && data.totalCount > data.items.length)
  const groups = groupReviews(documents, sort).map((group) =>
    sort === 'space' ? { ...group, mark: <SpaceTab scopeKey={group.key} className="h-3 w-2" /> } : group,
  )
  const ordered = groups.flatMap((group) => group.items)
  // 다른 관리자가 처리해 고른 자료가 빠지면 맨 위 자료를 보인다.
  const selected = ordered.find((document) => document.documentId === selectedId) ?? ordered[0]

  function changeSort(next) {
    // 보던 자료는 정렬을 바꿔도 그대로 연다. 아직 고른 적이 없으면 맨 위 자료가 열려 있으므로 그것을 붙잡는다.
    if (selected) setSelectedId(selected.documentId)
    const params = new URLSearchParams(searchParams)
    if (next === DEFAULT_REVIEW_SORT) params.delete('sort')
    else params.set('sort', next)
    setSearchParams(params, { replace: true })
  }

  // 처리하면 같은 순서에서 바로 다음 자료로 넘어간다. 묶어 볼 때 같은 묶음을 이어서 처리할 수 있다.
  function showNext() {
    setSelectedId(
      nextReviewId(
        ordered.map((document) => document.documentId),
        selected.documentId,
      ),
    )
  }

  if (isLoading) {
    return (
      <div className="flex justify-center py-24">
        <Spinner />
      </div>
    )
  }

  if (!data && error) return <LoadError error={error} onRetry={refetch} className="py-24" />

  if (!selected) {
    return (
      <EmptyState
        icon={ClipboardCheck}
        title="승인을 기다리는 자료가 없습니다"
        description="구성원이 관리하는 공간에 자료를 올리면 여기에 나타납니다."
        className="py-24"
      />
    )
  }

  return (
    <SplitView
      list={
        <>
          <div className="flex items-center gap-2 px-3 pb-2">
            <h2 className="sr-only">승인을 기다리는 자료</h2>
            <div className="w-36">
              <Select
                aria-label="정렬"
                value={sort}
                onChange={(event) => changeSort(event.target.value)}
                options={REVIEW_SORTS}
                className="h-8 py-0"
              />
            </div>
            <span className="text-xs font-semibold text-slate-500 tabular-nums">{documents.length}개{more && ' 이상'}</span>
          </div>
          <SplitList
            groups={groups}
            itemKey="documentId"
            selectedKey={selected.documentId}
            onSelect={setSelectedId}
            render={(document) => ({
              title: document.originalFileName,
              detail: (
                <>
                  {sort !== 'space' && <SpaceTab scopeKey={document.scopeKey} className="h-3 w-2" />}
                  <span className="min-w-0 truncate">{reviewDetail(document, sort)}</span>
                  <span className="ml-auto shrink-0 tabular-nums">{dayLabel(document.uploadedAt)}</span>
                </>
              ),
            })}
          />
        </>
      }
    >
      <DocumentReviewPanel key={selected.documentId} documentId={selected.documentId} onDecided={showNext} />
    </SplitView>
  )
}

// 줄 아래 보조 글. 묶음 제목에 이미 적힌 것은 다시 적지 않는다.
function reviewDetail(document, sort) {
  const uploader = document.uploadedBy?.name ?? '알 수 없음'
  if (sort === 'space') return uploader
  if (sort === 'uploader') return document.spaceName
  return `${document.spaceName}, ${uploader}`
}

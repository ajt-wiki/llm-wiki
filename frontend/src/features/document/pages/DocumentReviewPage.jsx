import { useState } from 'react'
import { useSearchParams } from 'react-router-dom'
import { ClipboardCheck } from 'lucide-react'
import { ConfirmDialog, EmptyState, Select, Spinner, useToast } from '@/components/ui'
import LoadError from '@/components/ui/LoadError'
import { SpaceTab } from '@/components/ui/SpaceName'
import SplitView, { SplitList } from '@/components/layout/SplitView'
import { useAuth } from '@/hooks/useAuth'
import { dayLabel } from '@/shared/lib/dateLabel'
import { useApproveDocuments, useDocuments } from '../queries'
import { checkedOf, toggleAll } from '../bulkApprove'
import { PENDING_REVIEWS } from '../usePendingReviewCount'
import { DEFAULT_REVIEW_SORT, REVIEW_SORTS, groupReviews, nextReviewId, reviewSortOf } from '../reviewOrder'
import DocumentReviewPanel from '../components/DocumentReviewPanel'
import { BulkApproveBar, BulkApproveFailures, BulkApproveNames } from '../components/ReviewBulkApprove'

// 자료 승인. 왼쪽에서 고른 순서대로 고르고, 오른쪽에서 내용을 보고 정한다.
export default function DocumentReviewPage() {
  const { canManageSpace } = useAuth()
  const [searchParams, setSearchParams] = useSearchParams()
  const sort = reviewSortOf(searchParams.get('sort'))
  const [selectedId, setSelectedId] = useState(null)
  // 한꺼번에 승인하려고 고른 자료. 반려는 이유를 적어야 해서 하나씩 한다.
  const [checkedIds, setCheckedIds] = useState(() => new Set())
  const [confirming, setConfirming] = useState(false)
  // 일부를 승인하지 못했거나 비슷한 자료가 있어 남겼을 때 그 결과. 실패한 자료는 목록에서 본 파일 내용 값을
  // 그대로 들고 있다가 다시 시도한다.
  const [bulkResult, setBulkResult] = useState(null)
  const toast = useToast()
  const approveMany = useApproveDocuments()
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
  const checked = checkedOf(ordered, checkedIds)

  function toggleChecked(documentId) {
    setCheckedIds((current) => {
      const next = new Set(current)
      if (next.has(documentId)) next.delete(documentId)
      else next.add(documentId)
      return next
    })
  }

  // 목록에서 본 파일 그대로 승인한다. 실패하거나 비슷한 자료가 있어 남긴 자료는 이유와 함께 보인다.
  // 다시 시도할 때는 앞서 남긴 자료(heldBefore)도 계속 보인다.
  function approveDocuments(targets, heldBefore = []) {
    setConfirming(false)
    approveMany.mutate(targets, {
      onSuccess: (done) => {
        const result = { ...done, held: [...heldBefore, ...done.held] }
        setCheckedIds(new Set())
        if (result.failed.length === 0 && result.held.length === 0) {
          setBulkResult(null)
          toast.success(`${result.approved.length}개 자료를 승인했습니다. AI가 위키에 반영합니다.`)
        } else {
          setBulkResult(result)
        }
      },
    })
  }

  // 다시 시도할 때 처음 본 파일 내용 값을 그대로 쓴다. 그사이 바뀐 파일을 열어 보지 않고 승인하지 않게 한다.
  function retryFailed() {
    approveDocuments(
      bulkResult.failed.map(({ document }) => document),
      bulkResult.held,
    )
  }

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
          <BulkApproveBar
            count={ordered.length}
            checkedCount={checked.length}
            pending={approveMany.isPending}
            onToggleAll={() => setCheckedIds((current) => toggleAll(current, ordered.map((document) => document.documentId)))}
            onApprove={() => setConfirming(true)}
          />
          {bulkResult && (
            <BulkApproveFailures
              result={bulkResult}
              pending={approveMany.isPending}
              onRetry={retryFailed}
              onOpen={setSelectedId}
              onDismiss={() => setBulkResult(null)}
            />
          )}
          <SplitList
            groups={groups}
            leading={(document) => (
              <input
                type="checkbox"
                aria-label={`${document.originalFileName} 고르기`}
                className="mt-2.5 ml-1 size-4 shrink-0 cursor-pointer accent-primary-600"
                checked={checkedIds.has(document.documentId)}
                disabled={approveMany.isPending}
                onChange={() => toggleChecked(document.documentId)}
              />
            )}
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
      <ConfirmDialog
        open={confirming}
        onClose={() => setConfirming(false)}
        onConfirm={() => approveDocuments(checked)}
        title={`선택한 ${checked.length}개 자료를 승인합니다`}
        description="승인하면 되돌릴 수 없고, 이미 있는 자료와 비슷한 자료는 하나씩 승인하도록 남겨 둡니다."
        confirmLabel={`${checked.length}개 승인`}
      >
        <BulkApproveNames documents={checked} />
      </ConfirmDialog>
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

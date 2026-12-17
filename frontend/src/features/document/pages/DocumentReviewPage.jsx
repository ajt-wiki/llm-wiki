import { useState } from 'react'
import { ClipboardCheck } from 'lucide-react'
import { EmptyState, Spinner } from '@/components/ui'
import { SpaceTab } from '@/components/ui/SpaceName'
import { useAuth } from '@/hooks/useAuth'
import { cn } from '@/shared/lib/cn'
import { dayLabel } from '@/shared/lib/dateLabel'
import { useDocuments } from '../queries'
import { PENDING_REVIEWS } from '../usePendingReviewCount'
import DocumentReviewPanel from '../components/DocumentReviewPanel'

// 자료 승인. 왼쪽에서 오래 기다린 순서로 고르고, 오른쪽에서 내용을 보고 정한다.
export default function DocumentReviewPage() {
  const { canManageSpace } = useAuth()
  const [selectedId, setSelectedId] = useState(null)
  const { data, isLoading } = useDocuments(PENDING_REVIEWS)
  // 목록에는 내가 다른 공간에 올리고 승인을 기다리는 자료도 섞여 온다.
  const documents = (data?.items ?? []).filter((document) => canManageSpace(document.scopeKey))
  // 처리한 자료는 목록에서 빠진다. 그러면 다음 자료를 이어서 보여 준다.
  const selected = documents.find((document) => document.documentId === selectedId) ?? documents[0]

  if (isLoading) {
    return (
      <div className="flex justify-center py-24">
        <Spinner />
      </div>
    )
  }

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
    <div className="-mx-6 -mt-6 grid items-start lg:min-h-[calc(100vh-60px)] lg:grid-cols-[17rem_minmax(0,1fr)]">
      <aside className="border-b border-slate-200 px-3 py-4 lg:sticky lg:top-0 lg:h-[calc(100vh-60px)] lg:overflow-y-auto lg:border-r lg:border-b-0">
        <h2 className="px-3 pb-2 text-xs font-semibold text-slate-500">
          오래 기다린 순서 <span className="tabular-nums">{documents.length}</span>
        </h2>
        <ul className="max-h-48 space-y-px overflow-y-auto lg:max-h-none lg:overflow-visible">
          {documents.map((document) => {
            const active = document.documentId === selected.documentId
            return (
              <li key={document.documentId}>
                <button
                  type="button"
                  aria-current={active}
                  onClick={() => setSelectedId(document.documentId)}
                  className={cn(
                    'focus-ring w-full rounded-lg px-3 py-2 text-left transition-colors',
                    active ? 'bg-primary-100' : 'hover:bg-slate-100',
                  )}
                >
                  <p
                    className={cn('truncate text-sm text-slate-900', active ? 'font-bold' : 'font-semibold')}
                    title={document.originalFileName}
                  >
                    {document.originalFileName}
                  </p>
                  <p className="mt-0.5 flex items-center gap-1.5 text-xs text-slate-600">
                    <SpaceTab scopeKey={document.scopeKey} className="h-3 w-2" />
                    <span className="min-w-0 truncate">
                      {document.spaceName}, {document.uploadedBy?.name ?? '알 수 없음'}
                    </span>
                    <span className="ml-auto shrink-0 tabular-nums">{dayLabel(document.uploadedAt)}</span>
                  </p>
                </button>
              </li>
            )
          })}
        </ul>
      </aside>
      <DocumentReviewPanel key={selected.documentId} documentId={selected.documentId} />
    </div>
  )
}

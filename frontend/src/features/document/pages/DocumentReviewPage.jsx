import { useState } from 'react'
import { ClipboardCheck } from 'lucide-react'
import { EmptyState, Spinner } from '@/components/ui'
import { SpaceTab } from '@/components/ui/SpaceName'
import SplitView, { SplitList } from '@/components/layout/SplitView'
import { useAuth } from '@/hooks/useAuth'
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
    <SplitView
      list={
        <>
          <h2 className="px-3 pb-2 text-xs font-semibold text-slate-500">
            오래 기다린 순서 <span className="tabular-nums">{documents.length}</span>
          </h2>
          <SplitList
            items={documents}
            itemKey="documentId"
            selectedKey={selected.documentId}
            onSelect={setSelectedId}
            render={(document) => ({
              title: document.originalFileName,
              detail: (
                <>
                  <SpaceTab scopeKey={document.scopeKey} className="h-3 w-2" />
                  <span className="min-w-0 truncate">
                    {document.spaceName}, {document.uploadedBy?.name ?? '알 수 없음'}
                  </span>
                  <span className="ml-auto shrink-0 tabular-nums">{dayLabel(document.uploadedAt)}</span>
                </>
              ),
            })}
          />
        </>
      }
    >
      <DocumentReviewPanel key={selected.documentId} documentId={selected.documentId} />
    </SplitView>
  )
}

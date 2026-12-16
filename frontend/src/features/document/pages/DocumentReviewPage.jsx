import { useState } from 'react'
import { ClipboardCheck } from 'lucide-react'
import { Card, EmptyState, Spinner } from '@/components/ui'
import { DOCUMENT_APPROVAL } from '@/shared/constants/enums'
import { useAuth } from '@/hooks/useAuth'
import { cn } from '@/shared/lib/cn'
import { useDocuments } from '../queries'
import DocumentReviewPanel from '../components/DocumentReviewPanel'

const formatDate = (iso) =>
  iso ? new Date(iso).toLocaleDateString('ko-KR', { month: 'long', day: 'numeric' }) : '-'

// 자료 승인. 왼쪽에서 오래 기다린 순서로 고르고, 오른쪽에서 내용을 보고 정한다.
export default function DocumentReviewPage() {
  const { canManageSpace } = useAuth()
  const [selectedId, setSelectedId] = useState(null)
  const { data, isLoading } = useDocuments({
    approvalStatus: DOCUMENT_APPROVAL.PENDING,
    size: 100,
    sort: 'createdAt,asc',
  })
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
      />
    )
  }

  return (
    <div className="grid items-start gap-5 lg:grid-cols-[18rem_minmax(0,1fr)]">
      <Card className="overflow-hidden">
        <h2 className="border-b border-slate-100 px-4 py-3 text-sm font-bold text-slate-900">
          승인 대기 <span className="ml-1 text-primary-600">{documents.length}</span>
        </h2>
        <ul className="max-h-[70vh] divide-y divide-slate-100 overflow-y-auto">
          {documents.map((document) => {
            const active = document.documentId === selected.documentId
            return (
              <li key={document.documentId}>
                <button
                  type="button"
                  aria-current={active}
                  onClick={() => setSelectedId(document.documentId)}
                  className={cn(
                    'focus-ring w-full px-4 py-3 text-left',
                    active ? 'bg-primary-50' : 'hover:bg-slate-50',
                  )}
                >
                  <p className="truncate text-sm font-semibold text-slate-800">{document.originalFileName}</p>
                  <p className="mt-0.5 truncate text-xs text-slate-500">
                    {document.spaceName} · {document.uploadedBy?.name ?? '알 수 없음'} · {formatDate(document.uploadedAt)}
                  </p>
                </button>
              </li>
            )
          })}
        </ul>
      </Card>
      <DocumentReviewPanel key={selected.documentId} documentId={selected.documentId} />
    </div>
  )
}

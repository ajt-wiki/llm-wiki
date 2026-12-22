import { useState } from 'react'
import { ConfirmDialog, DataTable, EmptyState, Button, useToast } from '@/components/ui'
import { dayLabel } from '@/shared/lib/dateLabel'
import DocumentSectionTabs from '../components/DocumentSectionTabs'
import { useDeletedDocuments, useEraseDeletedDocument, useRestoreDeletedDocument } from '../queries'
import { daysUntilPurge } from '../trash'

const NO_ITEMS = []

// 지운 자료. 30일 동안 남아 있고, 그 공간의 관리자가 되살리거나 바로 완전히 지울 수 있다.
export default function DeletedDocumentsPage() {
  const toast = useToast()
  const { data, isLoading, error, refetch } = useDeletedDocuments()
  const restoreMutation = useRestoreDeletedDocument()
  const eraseMutation = useEraseDeletedDocument()
  const [erasing, setErasing] = useState(null)
  const [restoringId, setRestoringId] = useState(null)

  function restore(document) {
    setRestoringId(document.documentId)
    restoreMutation.mutate(document.documentId, {
      onSuccess: () => toast.success(`「${document.originalFileName}」을(를) 되살렸습니다. AI가 다시 읽고 위키에 넣습니다.`),
      onError: (error) => toast.error(error?.message ?? '되살리지 못했습니다.'),
      onSettled: () => setRestoringId(null),
    })
  }

  function erase() {
    eraseMutation.mutate(erasing.documentId, {
      onSuccess: () => {
        toast.success(`「${erasing.originalFileName}」을(를) 완전히 지웠습니다.`)
        setErasing(null)
      },
      onError: (error) => toast.error(error?.message ?? '지우지 못했습니다.'),
    })
  }

  const columns = [
    {
      key: 'name',
      header: '파일 이름',
      className: 'cell-fill',
      render: (row) => (
        <div className="min-w-0">
          <p className="truncate font-semibold text-slate-900" title={row.originalFileName}>
            {row.originalFileName}
          </p>
          <p className="truncate text-xs text-slate-500">
            {[row.spaceName, row.documentCategoryName].filter(Boolean).join(' · ')}
          </p>
        </div>
      ),
    },
    { key: 'deletedBy', header: '지운 사람', className: 'whitespace-nowrap', render: (row) => row.deletedBy?.name ?? '-' },
    { key: 'deletedAt', header: '지운 날', className: 'whitespace-nowrap', render: (row) => dayLabel(row.deletedAt) },
    {
      key: 'left',
      header: '남은 기간',
      className: 'whitespace-nowrap tabular-nums',
      render: (row) => `${daysUntilPurge(row.purgeAt)}일 남음`,
    },
    {
      key: 'actions',
      header: <span className="sr-only">할 일</span>,
      className: 'whitespace-nowrap text-right',
      render: (row) => (
        <div className="flex justify-end gap-2">
          <Button
            variant="outline"
            size="sm"
            loading={restoringId === row.documentId}
            disabled={restoringId != null && restoringId !== row.documentId}
            onClick={() => restore(row)}
          >
            되살리기
          </Button>
          <Button variant="ghost" size="sm" className="text-rose-700" onClick={() => setErasing(row)}>
            완전히 지우기
          </Button>
        </div>
      ),
    },
  ]

  return (
    <section>
      <DocumentSectionTabs />
      <p className="mb-3 text-sm text-slate-600">지운 자료는 30일 동안 여기 남고, 그 뒤 지난 버전까지 완전히 지워집니다.</p>
      <DataTable
        columns={columns}
        rows={data?.items ?? NO_ITEMS}
        rowKey="documentId"
        loading={isLoading}
        error={error}
        onRetry={refetch}
        stackOnNarrow
        emptyState={<EmptyState title="지운 자료가 없습니다" description="자료를 지우면 30일 동안 여기서 되살릴 수 있습니다." />}
      />
      <ConfirmDialog
        open={Boolean(erasing)}
        onClose={() => setErasing(null)}
        onConfirm={erase}
        loading={eraseMutation.isPending}
        tone="danger"
        title="완전히 지울까요?"
        description={erasing ? `「${erasing.originalFileName}」을(를) 지난 버전까지 지웁니다. 되돌릴 수 없습니다.` : undefined}
        confirmLabel="완전히 지우기"
      />
    </section>
  )
}

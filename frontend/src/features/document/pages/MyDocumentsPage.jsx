import { useState } from 'react'
import { Badge, Button, ConfirmDialog, DataTable, EmptyState, Pagination, useToast } from '@/components/ui'
import { DOCUMENT_APPROVAL } from '@/shared/constants/enums'
import { useAuth } from '@/hooks/useAuth'
import { useDeleteDocument, useDocuments } from '../queries'
import DocumentReplaceDialog from '../components/DocumentReplaceDialog'
import SpaceUploadForm from '../components/SpaceUploadForm'
import { uploadStateOf } from '../uploadState'

const formatDate = (iso) =>
  iso ? new Date(iso).toLocaleDateString('ko-KR', { year: '2-digit', month: 'numeric', day: 'numeric' }) : '-'

// 내가 올린 자료. 승인 전까지는 올린 사람이 파일을 바꾸거나 거둘 수 있고, 승인된 뒤에는 공간의 자료가 된다.
export default function MyDocumentsPage() {
  const toast = useToast()
  const { user } = useAuth()
  const [page, setPage] = useState(1)
  const [replacing, setReplacing] = useState(null)
  const [withdrawing, setWithdrawing] = useState(null)
  const deleteMutation = useDeleteDocument()
  const { data, isLoading } = useDocuments({ uploaderId: user.userId, page, size: 20 })

  function withdraw() {
    deleteMutation.mutate(withdrawing.documentId, {
      onSuccess: () => toast.success('올린 자료를 거두었습니다.'),
      onError: (error) => toast.error(error?.message ?? '자료를 거두지 못했습니다.'),
      onSettled: () => setWithdrawing(null),
    })
  }

  const columns = [
    {
      key: 'name',
      header: '파일명',
      width: '25%',
      render: (document) => (
        <p className="truncate font-semibold text-slate-800" title={document.originalFileName}>
          {document.originalFileName}
        </p>
      ),
    },
    {
      key: 'space',
      header: '공간 · 카테고리',
      width: '19%',
      render: (document) =>
        document.spaceName ? `${document.spaceName} · ${document.documentCategoryName}` : '-',
    },
    {
      key: 'state',
      header: '상태',
      width: '24%',
      render: (document) => {
        const state = uploadStateOf(document)
        return (
          <div className="min-w-0 whitespace-normal">
            <Badge tone={state.tone}>{state.label}</Badge>
            {state.detail && <p className="mt-1 text-xs leading-5 break-keep text-slate-500">{state.detail}</p>}
          </div>
        )
      },
    },
    { key: 'uploadedAt', header: '올린 날', width: '11%', render: (document) => formatDate(document.uploadedAt) },
    {
      key: 'actions',
      header: '',
      width: '21%',
      render: (document) =>
        document.approvalStatus !== DOCUMENT_APPROVAL.APPROVED && (
          <div className="flex justify-center gap-1">
            <Button size="sm" variant="outline" onClick={() => setReplacing(document)}>
              {document.approvalStatus === DOCUMENT_APPROVAL.REJECTED ? '고쳐서 다시 올리기' : '파일 바꾸기'}
            </Button>
            <Button size="sm" variant="ghost" onClick={() => setWithdrawing(document)}>
              거두기
            </Button>
          </div>
        ),
    },
  ]

  return (
    <section className="space-y-5">
      <SpaceUploadForm />
      <DataTable
        columns={columns}
        rows={data?.items ?? []}
        rowKey="documentId"
        loading={isLoading}
        tableClassName="min-w-[920px]"
        emptyState={<EmptyState title="아직 올린 자료가 없습니다" />}
      />
      <Pagination page={page} totalPages={data?.totalPages ?? 1} onChange={setPage} />

      <DocumentReplaceDialog
        open={Boolean(replacing)}
        document={replacing}
        onClose={() => setReplacing(null)}
        onStarted={() => setReplacing(null)}
      />
      <ConfirmDialog
        open={Boolean(withdrawing)}
        onClose={() => setWithdrawing(null)}
        onConfirm={withdraw}
        title="올린 자료를 거둘까요?"
        description={`「${withdrawing?.originalFileName}」이 지워집니다. 다시 쓰려면 새로 올려야 합니다.`}
        confirmLabel="거두기"
        tone="danger"
        loading={deleteMutation.isPending}
      />
    </section>
  )
}

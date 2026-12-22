import { useState } from 'react'
import { Upload } from 'lucide-react'
import { Button, ConfirmDialog, EmptyState, Pagination, useToast } from '@/components/ui'
import SearchField from '@/components/ui/SearchField'
import { SectionTabs } from '@/components/layout/SectionBar'
import { DOCUMENT_APPROVAL } from '@/shared/constants/enums'
import { useListConditions } from '@/shared/lib/listAddress'
import { useAuth } from '@/hooks/useAuth'
import { useSeeRejections } from '@/features/notice/useNotices'
import { useDeleteDocument, useDocuments } from '../queries'
import DocumentReplaceDialog from '../components/DocumentReplaceDialog'
import MyDocumentTable from '../components/MyDocumentTable'
import SpaceUploadDialog from '../components/SpaceUploadDialog'

const NO_ITEMS = []
const CONDITIONS = { status: '', keyword: '', page: 1 }

// 내가 올린 자료. 승인 전까지는 올린 사람이 파일을 바꾸거나 거둘 수 있고, 승인된 뒤에는 공간의 자료가 된다.
export default function MyDocumentsPage() {
  const toast = useToast()
  const { user, canManageSpace } = useAuth()
  const [{ status: approvalStatus, keyword, page }, change] = useListConditions(CONDITIONS)
  const [uploading, setUploading] = useState(false)
  const [replacing, setReplacing] = useState(null)
  const [withdrawing, setWithdrawing] = useState(null)
  const deleteMutation = useDeleteDocument()
  // 이 화면을 열면 메뉴의 「반려된 자료」 숫자를 지운다. 반려 이유는 목록에서 본다.
  useSeeRejections()

  const mine = { uploaderId: user.userId }
  const { data, isLoading, error, refetch } = useDocuments(
    {
      ...mine,
      approvalStatus: approvalStatus || undefined,
      keyword: keyword || undefined,
      page,
      size: 20,
    },
    { followReading: true },
  )
  const all = useDocuments({ ...mine, page: 1, size: 1 })
  const pending = useDocuments({ ...mine, approvalStatus: DOCUMENT_APPROVAL.PENDING, page: 1, size: 1 })
  const rejected = useDocuments({ ...mine, approvalStatus: DOCUMENT_APPROVAL.REJECTED, page: 1, size: 1 })

  function withdraw() {
    deleteMutation.mutate(withdrawing.documentId, {
      onSuccess: () => toast.success('올린 자료를 거두었습니다.'),
      onError: (error) => toast.error(error?.message ?? '자료를 거두지 못했습니다.'),
      onSettled: () => setWithdrawing(null),
    })
  }

  return (
    <section>
      <SectionTabs
        label="내 자료 거르기"
        value={approvalStatus}
        onChange={(status) => change({ status })}
        tabs={[
          { value: '', label: '모두', count: all.data?.totalCount },
          { value: DOCUMENT_APPROVAL.PENDING, label: '승인 대기', count: pending.data?.totalCount },
          { value: DOCUMENT_APPROVAL.REJECTED, label: '반려됨', count: rejected.data?.totalCount },
        ]}
      />
      <div className="mb-3 flex items-center gap-2.5">
        <SearchField label="파일 이름으로 찾기" value={keyword} onSearch={(next) => change({ keyword: next })} />
        <Button className="h-9 shrink-0 font-semibold" onClick={() => setUploading(true)}>
          <Upload className="size-4" /> 자료 올리기
        </Button>
      </div>
      <MyDocumentTable
        documents={data?.items ?? NO_ITEMS}
        loading={isLoading}
        error={error}
        onRetry={refetch}
        canManageSpace={canManageSpace}
        onReplace={setReplacing}
        onWithdraw={setWithdrawing}
        emptyState={
          keyword || approvalStatus ? (
            <EmptyState title="조건에 맞는 자료가 없습니다" />
          ) : (
            <EmptyState
              title="아직 올린 자료가 없습니다"
              description="업무에 쓰는 문서를 올리면 AI가 읽고 위키로 정리합니다."
            />
          )
        }
      />
      <Pagination page={page} totalPages={data?.totalPages ?? 1} onChange={(next) => change({ page: next })} className="py-4" />

      {uploading && <SpaceUploadDialog onClose={() => setUploading(false)} />}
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
        description={`「${withdrawing?.originalFileName}」 파일이 지워집니다. 다시 쓰려면 새로 올려야 합니다.`}
        confirmLabel="거두기"
        tone="danger"
        loading={deleteMutation.isPending}
      />
    </section>
  )
}

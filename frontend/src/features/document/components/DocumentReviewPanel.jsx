import { useState } from 'react'
import { Link } from 'react-router-dom'
import { Check, X } from 'lucide-react'
import { Button, Spinner, useToast } from '@/components/ui'
import LoadError from '@/components/ui/LoadError'
import SpaceName from '@/components/ui/SpaceName'
import { DOCUMENT_APPROVAL } from '@/shared/constants/enums'
import { dayLabel } from '@/shared/lib/dateLabel'
import { isMissing } from '@/shared/lib/loadError'
import { DocumentPreview } from '../preview'
import {
  useApproveDocument,
  useDocument,
  useMergeDocumentAsVersion,
  useRejectDocument,
  useSimilarDocuments,
} from '../queries'
import DocumentRejectDialog from './DocumentRejectDialog'

// 승인을 기다리는 자료 하나. 내용과 이미 있는 비슷한 자료를 함께 보고 정한다.
// 승인·새 버전·반려가 끝나면 onDecided로 알려 화면이 다음 자료를 열게 한다.
export default function DocumentReviewPanel({ documentId, onDecided = () => {} }) {
  const toast = useToast()
  const [rejecting, setRejecting] = useState(false)
  const { data: document, isError, error, refetch } = useDocument(documentId)
  const { data: similar = [], isLoading: comparing } = useSimilarDocuments(documentId, document?.scopeKey)
  const approveMutation = useApproveDocument()
  const mergeMutation = useMergeDocumentAsVersion()
  const rejectMutation = useRejectDocument()
  const pending = approveMutation.isPending || mergeMutation.isPending || rejectMutation.isPending

  // 처리한 자료는 곧 목록에서 빠진다. 그때까지 버튼을 다시 누를 수 없게 한다.
  const done = approveMutation.isSuccess || mergeMutation.isSuccess || rejectMutation.isSuccess

  // 없는 자료면 다른 관리자가 처리했거나 거둔 것이다. 잠깐 실패한 것이면 다시 시도하게 한다.
  if (isError && !done && (!document || isMissing(error))) {
    return (
      <LoadError
        error={error}
        onRetry={refetch}
        title="자료를 불러오지 못했습니다."
        missingTitle="다른 관리자가 처리했거나 올린 사람이 거둔 자료입니다."
        className="py-24"
      />
    )
  }
  if (!document || done) {
    return (
      <div className="flex justify-center py-24">
        <Spinner />
      </div>
    )
  }

  const onError = (error) => toast.error(error?.message ?? '처리하지 못했습니다. 다시 시도해주세요.')

  function approve() {
    approveMutation.mutate(
      { documentId, contentHash: document.contentHash },
      {
        onSuccess: () => {
          toast.success('승인했습니다. AI가 위키에 반영합니다.')
          onDecided()
        },
        onError,
      },
    )
  }

  function mergeInto(existing) {
    mergeMutation.mutate(
      {
        documentId: existing.documentId,
        uploadedDocumentId: documentId,
        contentHash: document.contentHash,
      },
      {
        onSuccess: () => {
          toast.success(`「${existing.originalFileName}」의 새 버전으로 올렸습니다. AI가 위키를 맞춥니다.`)
          onDecided()
        },
        onError,
      },
    )
  }

  function reject(reason) {
    rejectMutation.mutate(
      { documentId, reason },
      {
        onSuccess: () => {
          toast.success('반려했습니다. 올린 사람이 이유를 볼 수 있습니다.')
          onDecided()
        },
        onError,
        onSettled: () => setRejecting(false),
      },
    )
  }

  return (
    <div className="min-w-0">
      {/* 긴 문서를 끝까지 읽고 나서도 바로 정할 수 있게 위에 붙여 둔다. */}
      <header className="z-10 flex flex-wrap items-center justify-between gap-x-6 gap-y-3 border-b border-slate-200 bg-ground px-6 py-4 lg:sticky lg:top-0">
        <div className="min-w-0">
          <h2 className="truncate text-xl font-bold tracking-tight text-slate-900" title={document.originalFileName}>
            {document.originalFileName}
          </h2>
          <p className="mt-1 flex flex-wrap items-center gap-x-4 gap-y-1 text-sm text-slate-600">
            <SpaceName scopeKey={document.scopeKey} name={document.spaceName} />
            <span className="min-w-0 truncate">{document.documentCategoryName}</span>
            <span>
              {document.uploadedBy?.name ?? '알 수 없음'}님이 {dayLabel(document.uploadedAt)}에 올림
            </span>
          </p>
        </div>
        <div className="flex gap-2">
          <Button variant="outline" disabled={pending} onClick={() => setRejecting(true)}>
            <X className="size-4" /> 반려
          </Button>
          {/* 비슷한 자료를 찾기 전에는 누를 수 없게 하고 폭을 고정한다. 글자가 바뀌며 반려 자리로 밀려와 잘못 누르기 쉽다. */}
          <Button className="min-w-36" loading={approveMutation.isPending} disabled={pending || comparing} onClick={approve}>
            <Check className="size-4" /> {similar.length > 0 ? '새 자료로 승인' : '승인'}
          </Button>
        </div>
      </header>

      {similar.length > 0 && <SimilarDocuments similar={similar} pending={pending} onMerge={mergeInto} />}

      <div className="px-6 py-5">
        <DocumentPreview
          documentId={documentId}
          contentHash={document.contentHash}
          fileName={document.originalFileName}
          mimeType={document.mimeType}
        />
      </div>

      {rejecting && (
        <DocumentRejectDialog
          document={document}
          pending={rejectMutation.isPending}
          onClose={() => setRejecting(false)}
          onReject={reject}
        />
      )}
    </div>
  )
}

function similarTitle(similar) {
  if (similar.some(({ match }) => match === 'same_file')) return '내용이 같은 자료가 이미 있습니다'
  return similar.length === 1 ? '이 자료의 새 버전인가요?' : '이 가운데 하나의 새 버전인가요?'
}

// 이미 있는 비슷한 자료. 물음 하나와 고를 것만 둔다. 내용이 궁금하면 이름을 눌러 새 탭에서 견준다.
export function SimilarDocuments({ similar, pending, onMerge }) {
  return (
    <section className="border-b border-slate-200 bg-primary-50 px-6 py-4">
      <h3 className="text-[0.9375rem] font-bold text-slate-900">{similarTitle(similar)}</h3>
      <ul className="mt-1">
        {similar.map((existing) => {
          const approved = existing.approvalStatus === DOCUMENT_APPROVAL.APPROVED
          return (
            <li key={existing.documentId} className="flex min-h-9 flex-wrap items-center justify-between gap-x-6 gap-y-2">
              <p className="flex min-w-0 flex-wrap items-baseline gap-x-2.5 text-sm">
                <Link
                  to={`/admin/documents/source/${existing.documentId}`}
                  target="_blank"
                  rel="noreferrer"
                  className="focus-ring truncate rounded-sm font-semibold text-primary-700 hover:underline"
                >
                  {existing.originalFileName}
                </Link>
                <span className="text-xs text-slate-600">
                  {approved ? `${dayLabel(existing.updatedAt)}에 바뀜` : '승인 대기 중'}
                </span>
              </p>
              {approved && existing.match !== 'same_file' && (
                <Button size="sm" variant="outline" disabled={pending} onClick={() => onMerge(existing)}>
                  새 버전으로 올리기
                </Button>
              )}
            </li>
          )
        })}
      </ul>
    </section>
  )
}

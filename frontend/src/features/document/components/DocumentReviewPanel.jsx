import { useState } from 'react'
import { Link } from 'react-router-dom'
import { Check, X } from 'lucide-react'
import { Badge, Button, Card, Spinner, useToast } from '@/components/ui'
import { DOCUMENT_APPROVAL } from '@/shared/constants/enums'
import { DocumentPreview } from '../preview'
import {
  useApproveDocument,
  useDocument,
  useMergeDocumentAsVersion,
  useRejectDocument,
  useSimilarDocuments,
} from '../queries'
import DocumentRejectDialog from './DocumentRejectDialog'

const MATCH_LABELS = {
  same_file: '내용이 같음',
  same_name: '이름이 같음',
  similar_name: '이름이 비슷함',
}

const formatDateTime = (iso) =>
  iso ? new Date(iso).toLocaleString('ko-KR', { dateStyle: 'medium', timeStyle: 'short' }) : '-'

// 승인을 기다리는 자료 하나. 내용과 이미 있는 비슷한 자료를 함께 보고 정한다.
export default function DocumentReviewPanel({ documentId }) {
  const toast = useToast()
  const [rejecting, setRejecting] = useState(false)
  const { data: document, isError } = useDocument(documentId)
  const { data: similar = [] } = useSimilarDocuments(documentId, document?.scopeKey)
  const approveMutation = useApproveDocument()
  const mergeMutation = useMergeDocumentAsVersion()
  const rejectMutation = useRejectDocument()
  const pending = approveMutation.isPending || mergeMutation.isPending || rejectMutation.isPending

  // 처리한 자료는 곧 목록에서 빠진다. 그때까지 버튼을 다시 누를 수 없게 한다.
  const done = approveMutation.isSuccess || mergeMutation.isSuccess || rejectMutation.isSuccess

  if (isError && !done) {
    return (
      <Card className="p-8 text-center text-sm text-slate-500">
        다른 관리자가 처리했거나 올린 사람이 거둔 자료입니다.
      </Card>
    )
  }
  if (!document || done) {
    return (
      <Card className="flex justify-center p-16">
        <Spinner />
      </Card>
    )
  }

  const onError = (error) => toast.error(error?.message ?? '처리하지 못했습니다. 다시 시도해주세요.')

  function approve() {
    approveMutation.mutate(
      { documentId, contentHash: document.contentHash },
      { onSuccess: () => toast.success('승인했습니다. AI가 위키에 반영합니다.'), onError },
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
        onSuccess: () =>
          toast.success(`「${existing.originalFileName}」의 새 버전으로 올렸습니다. AI가 위키를 맞춥니다.`),
        onError,
      },
    )
  }

  function reject(reason) {
    rejectMutation.mutate(
      { documentId, reason },
      {
        onSuccess: () => toast.success('반려했습니다. 올린 사람이 이유를 볼 수 있습니다.'),
        onError,
        onSettled: () => setRejecting(false),
      },
    )
  }

  return (
    <div className="space-y-4">
      <Card className="p-5">
        <div className="flex flex-wrap items-start justify-between gap-4">
          <div className="min-w-0">
            <h2 className="truncate text-lg font-bold text-slate-900" title={document.originalFileName}>
              {document.originalFileName}
            </h2>
            <p className="mt-1 text-sm text-slate-500">
              {document.uploadedBy?.name ?? '알 수 없음'} · {document.spaceName} · {document.documentCategoryName} ·{' '}
              {formatDateTime(document.uploadedAt)}
            </p>
          </div>
          <div className="flex gap-2">
            <Button variant="outline" disabled={pending} onClick={() => setRejecting(true)}>
              <X className="size-4" /> 반려
            </Button>
            <Button loading={approveMutation.isPending} disabled={pending} onClick={approve}>
              <Check className="size-4" /> {similar.length > 0 ? '새 자료로 승인' : '승인'}
            </Button>
          </div>
        </div>
      </Card>

      {similar.length > 0 && (
        <Card className="border-primary-200 bg-primary-50/50 p-5">
          <h3 className="font-bold text-slate-900">이 공간에 이미 있는 비슷한 자료</h3>
          <p className="mt-1 text-xs leading-5 text-slate-500">
            같은 자료의 개정본이면 새 버전으로 올려 주세요. 위키가 새 내용으로 바뀌고, 지난 버전은 기록에 남습니다.
            새 자료로 승인하면 두 자료가 모두 위키의 근거가 됩니다.
          </p>
          <ul className="mt-3 space-y-2">
            {similar.map((existing) => (
              <SimilarItem
                key={existing.documentId}
                existing={existing}
                pending={pending}
                onMerge={() => mergeInto(existing)}
              />
            ))}
          </ul>
        </Card>
      )}

      <Card className="p-5">
        <div className="rounded-xl bg-slate-50 p-5">
          <DocumentPreview
            documentId={documentId}
            contentHash={document.contentHash}
            fileName={document.originalFileName}
            mimeType={document.mimeType}
          />
        </div>
      </Card>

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

function SimilarItem({ existing, pending, onMerge }) {
  const approved = existing.approvalStatus === DOCUMENT_APPROVAL.APPROVED
  return (
    <li className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-slate-200 bg-white px-4 py-3">
      <div className="min-w-0">
        <p className="flex flex-wrap items-center gap-2 text-sm font-semibold text-slate-800">
          <span className="truncate">{existing.originalFileName}</span>
          <Badge tone="warning">{MATCH_LABELS[existing.match]}</Badge>
          {!approved && <Badge tone="neutral">승인 대기</Badge>}
        </p>
        <p className="mt-1 text-xs text-slate-500">
          {existing.versionNo}번째 버전 · {formatDateTime(existing.updatedAt)}
          {existing.relatedWikis.length > 0 && (
            <>
              {' · 관련 위키 '}
              {existing.relatedWikis.map((wiki, index) => (
                <span key={wiki.wikiId}>
                  {index > 0 && ', '}
                  <Link
                    to={`/wiki/${wiki.wikiId}`}
                    target="_blank"
                    rel="noreferrer"
                    className="focus-ring rounded font-medium text-primary-600 hover:underline"
                  >
                    {wiki.title}
                  </Link>
                </span>
              ))}
            </>
          )}
        </p>
      </div>
      {approved && (
        <Button size="sm" variant="outline" disabled={pending} onClick={onMerge}>
          이 자료의 새 버전으로 올리기
        </Button>
      )}
    </li>
  )
}

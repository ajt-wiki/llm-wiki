import { useState } from 'react'
import { Link } from 'react-router-dom'
import { Check, X } from 'lucide-react'
import { Button, Spinner, useToast } from '@/components/ui'
import SpaceName from '@/components/ui/SpaceName'
import { DOCUMENT_APPROVAL } from '@/shared/constants/enums'
import { dayLabel } from '@/shared/lib/dateLabel'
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

// 승인을 기다리는 자료 하나. 내용과 이미 있는 비슷한 자료를 함께 보고 정한다.
export default function DocumentReviewPanel({ documentId }) {
  const toast = useToast()
  const [rejecting, setRejecting] = useState(false)
  const { data: document, isError } = useDocument(documentId)
  const { data: similar = [], isLoading: comparing } = useSimilarDocuments(documentId, document?.scopeKey)
  const approveMutation = useApproveDocument()
  const mergeMutation = useMergeDocumentAsVersion()
  const rejectMutation = useRejectDocument()
  const pending = approveMutation.isPending || mergeMutation.isPending || rejectMutation.isPending

  // 처리한 자료는 곧 목록에서 빠진다. 그때까지 버튼을 다시 누를 수 없게 한다.
  const done = approveMutation.isSuccess || mergeMutation.isSuccess || rejectMutation.isSuccess

  if (isError && !done) {
    return (
      <p className="px-6 py-24 text-center text-sm text-slate-600">
        다른 관리자가 처리했거나 올린 사람이 거둔 자료입니다.
      </p>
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

      {similar.length > 0 && (
        <section className="border-b border-slate-200 bg-primary-50 px-6 py-4">
          <h3 className="text-[0.9375rem] font-bold text-slate-900">이 공간에 비슷한 자료가 이미 있습니다</h3>
          <p className="mt-1 max-w-[70ch] text-sm text-slate-600">
            같은 자료의 개정본이면 새 버전으로 올려 주세요. 위키가 새 내용으로 바뀌고 지난 버전은 기록에 남습니다.
            새 자료로 승인하면 두 자료가 모두 위키의 근거가 됩니다.
          </p>
          <ul className="mt-3 divide-y divide-primary-200 border-t border-primary-200">
            {similar.map((existing) => (
              <SimilarItem
                key={existing.documentId}
                existing={existing}
                pending={pending}
                onMerge={() => mergeInto(existing)}
              />
            ))}
          </ul>
        </section>
      )}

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

function SimilarItem({ existing, pending, onMerge }) {
  const approved = existing.approvalStatus === DOCUMENT_APPROVAL.APPROVED
  return (
    <li className="flex flex-wrap items-center justify-between gap-x-6 gap-y-2 py-3">
      <div className="min-w-0">
        <p className="flex flex-wrap items-center gap-x-2.5 text-sm">
          <span className="truncate font-semibold text-slate-900">{existing.originalFileName}</span>
          <span className="text-xs font-semibold text-amber-700">
            {MATCH_LABELS[existing.match]}
            {!approved && ', 승인 대기 중'}
          </span>
        </p>
        <p className="mt-0.5 text-xs text-slate-600">
          {existing.versionNo}번째 버전, {dayLabel(existing.updatedAt)}에 바뀜
          {existing.relatedWikis.length > 0 && (
            <>
              {'. 관련 위키 '}
              {existing.relatedWikis.map((wiki, index) => (
                <span key={wiki.wikiId}>
                  {index > 0 && ', '}
                  <Link
                    to={`/wiki/${wiki.wikiId}`}
                    target="_blank"
                    rel="noreferrer"
                    className="focus-ring rounded font-semibold text-primary-700 hover:underline"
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

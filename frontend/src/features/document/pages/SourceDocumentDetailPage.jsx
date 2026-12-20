import { useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { ArrowLeftRight, Download, Trash2 } from 'lucide-react'
import { Button, Spinner, useToast } from '@/components/ui'
import FactList from '@/components/ui/FactList'
import LoadError from '@/components/ui/LoadError'
import SpaceName from '@/components/ui/SpaceName'
import StateText from '@/components/ui/StateText'
import SectionBar, { BackLink } from '@/components/layout/SectionBar'
import { dayLabel } from '@/shared/lib/dateLabel'
import { fileSizeLabel } from '@/shared/lib/fileLabel'
import { useAuth } from '@/hooks/useAuth'
import { failureText } from '../failureText'
import { fileErrorText } from '../fileErrorText'
import { fetchDocumentFile } from '../api'
import { useDocument, useRetryDocument } from '../queries'
import { pendingRemovalNoticeOf, uploadStateOf } from '../uploadState'
import DocumentDeleteDialog from '../components/DocumentDeleteDialog'
import DocumentReplaceDialog from '../components/DocumentReplaceDialog'
import DocumentVersionHistory from '../components/DocumentVersionHistory'
import { DocumentPreview } from '../preview'
import { readPreviewSourceDocuments, removePreviewDocument } from '../previewStorage'

export default function SourceDocumentDetailPage() {
  const { documentId } = useParams()
  const navigate = useNavigate()
  const toast = useToast()
  const { user, canManageSpace } = useAuth()
  const [downloading, setDownloading] = useState(false)
  const [deleteOpen, setDeleteOpen] = useState(false)
  const [replaceOpen, setReplaceOpen] = useState(false)
  const retryMutation = useRetryDocument()

  const [previewDocument] = useState(() =>
    readPreviewSourceDocuments().find((document) => document.documentId === documentId),
  )
  const { data: serverDocument, isLoading, isError, error, refetch } = useDocument(previewDocument ? undefined : documentId)
  const doc = previewDocument ?? serverDocument
  // 자료를 바꾸거나 지우면 위키까지 바뀐다. 그 공간의 관리자만 할 수 있다.
  const canManage = Boolean(doc) && (doc.previewOnly || canManageSpace(doc.scopeKey))
  const removalNotice = doc ? pendingRemovalNoticeOf(doc, canManageSpace) : null

  async function handleDownload() {
    setDownloading(true)
    try {
      if (doc?.previewOnly) {
        let url = doc.downloadUrl
        let temporaryUrl = false
        if (!url && doc.previewContent != null) {
          url = URL.createObjectURL(new Blob([doc.previewContent], { type: doc.mimeType || 'text/plain' }))
          temporaryUrl = true
        }
        if (!url) {
          toast.error('이 문서의 원본 파일을 다시 찾을 수 없습니다. 다시 올려 주세요.')
          return
        }
        const anchor = document.createElement('a')
        anchor.href = url
        anchor.download = doc.originalFileName ?? 'document'
        anchor.click()
        if (temporaryUrl) URL.revokeObjectURL(url)
        return
      }
      const { blob, fileName } = await fetchDocumentFile(documentId)
      const url = URL.createObjectURL(blob)
      const anchor = document.createElement('a')
      anchor.href = url
      anchor.download = fileName ?? doc?.originalFileName ?? 'document'
      anchor.click()
      URL.revokeObjectURL(url)
    } catch (error) {
      toast.error(fileErrorText(error, { forbidden: '이 파일을 내려받을 권한이 없습니다.', fallback: '파일을 내려받지 못했습니다.' }))
    } finally {
      setDownloading(false)
    }
  }

  if (!doc && isError) {
    return (
      <LoadError
        error={error}
        onRetry={refetch}
        title="자료를 불러오지 못했습니다."
        missingTitle="없거나 볼 수 없는 자료입니다."
        backTo="/admin/documents/source"
        backLabel="원본 문서 목록으로"
      />
    )
  }
  if (isLoading || !doc) {
    return (
      <div className="flex justify-center py-16">
        <Spinner />
      </div>
    )
  }

  const state = uploadStateOf(doc)

  return (
    <section>
      <SectionBar>
        <BackLink to="/admin/documents/source">원본 문서</BackLink>
      </SectionBar>
      <div className="mb-5 flex flex-wrap items-center justify-between gap-x-6 gap-y-3">
        <h2 className="min-w-0 text-xl font-bold tracking-tight break-words text-slate-900">{doc.originalFileName}</h2>
        <div className="flex flex-wrap gap-2">
          {canManage && (
            <>
              <Button variant="ghost" className="h-9" onClick={() => setDeleteOpen(true)}>
                <Trash2 className="size-4" /> 지우기
              </Button>
              <Button variant="outline" className="h-9" onClick={() => setReplaceOpen(true)}>
                <ArrowLeftRight className="size-4" /> 새 파일로 바꾸기
              </Button>
            </>
          )}
          <Button className="h-9" onClick={handleDownload} loading={downloading}>
            {!downloading && <Download className="size-4" />} 내려받기
          </Button>
        </div>
      </div>

      {/* 위키가 왜 없는지 이 화면에서 알 수 있어야 한다. 단계별 기록은 요약 목록에서 본다. */}
      {doc.status === 'failed' && (
        <p className="mb-5 rounded-lg bg-rose-50 px-4 py-3 text-sm leading-6 text-slate-900">
          AI가 이 자료를 읽지 못해 위키에 반영되지 않았습니다. {doc.failureReason && failureText(doc.failureReason)}{' '}
          <Link to="/admin/documents/summaries" className="focus-ring rounded-sm font-semibold text-primary-700 underline">
            작업 기록에서 다시 읽기
          </Link>
        </p>
      )}
      {removalNotice && (
        <div className="mb-5 flex flex-wrap items-center justify-between gap-x-4 gap-y-2 rounded-lg bg-rose-50 px-4 py-3 text-sm leading-6 text-slate-900">
          <p>{removalNotice.message}</p>
          {removalNotice.canRetry && (
            <Button
              variant="outline"
              className="h-8 shrink-0"
              loading={retryMutation.isPending}
              onClick={() =>
                retryMutation.mutate(doc.documentId, {
                  onSuccess: () => toast.success(`「${doc.pendingRemovalSpaceName}」 위키에서 이 자료 내용을 다시 빼고 있습니다.`),
                  onError: (error) => toast.error(error?.message ?? '다시 시도하지 못했습니다.'),
                })
              }
            >
              다시 시도
            </Button>
          )}
        </div>
      )}
      <div className="grid items-start gap-x-8 gap-y-8 lg:grid-cols-[minmax(0,1fr)_18rem]">
        <DocumentPreview
          documentId={doc.documentId}
          contentHash={doc.contentHash}
          fileName={doc.originalFileName}
          mimeType={doc.mimeType}
          sourceFile={doc.sourceFile}
          localOnly={Boolean(doc.previewOnly)}
        />

        <aside className="min-w-0 space-y-7">
          <FactList
            labelClassName="w-16"
            items={[
              ['공간', doc.spaceName && <SpaceName key="space" scopeKey={doc.scopeKey} name={doc.spaceName} />],
              ['카테고리', doc.documentCategoryName],
              ['상태', <StateText key="state" tone={state.tone}>{state.label}</StateText>],
              ['올린 사람', doc.previewOnly ? user?.name : doc.uploadedBy?.name],
              ['올린 날', dayLabel(doc.uploadedAt)],
              ...(doc.reviewedBy ? [['승인', `${doc.reviewedBy.name}, ${dayLabel(doc.reviewedAt)}`]] : []),
              ['크기', fileSizeLabel(doc.fileSize)],
            ]}
          />

          <section>
            <h2 className="mb-2 text-sm font-bold text-slate-900">이 자료로 만든 위키</h2>
            {doc.relatedWikis?.length > 0 ? (
              <ul className="divide-y divide-slate-200 border-y border-slate-200 text-sm">
                {doc.relatedWikis.map((wiki) => (
                  <li key={wiki.wikiId}>
                    <Link
                      to={`/wiki/${wiki.wikiId}`}
                      className="focus-ring block truncate rounded-sm py-2 font-semibold text-primary-700 hover:underline"
                    >
                      {wiki.title}
                    </Link>
                  </li>
                ))}
              </ul>
            ) : (
              <p className="text-sm text-slate-600">아직 없습니다.</p>
            )}
          </section>

          {!doc.previewOnly && (
            <DocumentVersionHistory
              documentId={doc.documentId}
              canManage={canManage}
              onRestoreStarted={(result) => {
                if (result?.jobId) navigate(`/admin/documents/jobs/${result.jobId}/progress`)
              }}
            />
          )}
        </aside>
      </div>

      <DocumentDeleteDialog
        open={deleteOpen}
        document={doc}
        onClose={() => setDeleteOpen(false)}
        onDeletePreview={() => {
          removePreviewDocument(doc.documentId)
          setDeleteOpen(false)
          toast.success('자료를 지웠습니다.')
          navigate('/admin/documents/source')
        }}
        onBackground={() => {
          setDeleteOpen(false)
          navigate('/admin/documents/source')
        }}
        onViewWiki={(wikiId) => {
          setDeleteOpen(false)
          navigate(`/wiki/${wikiId}`)
        }}
        onGoToList={() => {
          setDeleteOpen(false)
          navigate('/admin/documents/source')
        }}
      />
      <DocumentReplaceDialog
        open={replaceOpen}
        document={doc}
        onClose={() => setReplaceOpen(false)}
        onStarted={(result) => {
          setReplaceOpen(false)
          if (result?.jobId) navigate(`/admin/documents/jobs/${result.jobId}/progress`)
        }}
      />
    </section>
  )
}

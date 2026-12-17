import { useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { ArrowLeftRight, Download, Trash2 } from 'lucide-react'
import { Button, Spinner, useToast } from '@/components/ui'
import FactList from '@/components/ui/FactList'
import SpaceName from '@/components/ui/SpaceName'
import SectionBar, { BackLink } from '@/components/layout/SectionBar'
import { dayLabel } from '@/shared/lib/dateLabel'
import { fileSizeLabel } from '@/shared/lib/fileLabel'
import { useAuth } from '@/hooks/useAuth'
import { fetchDocumentFile } from '../api'
import { useDocument } from '../queries'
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

  const [previewDocument] = useState(() =>
    readPreviewSourceDocuments().find((document) => document.documentId === documentId),
  )
  const { data: serverDocument, isLoading } = useDocument(previewDocument ? undefined : documentId)
  const doc = previewDocument ?? serverDocument
  // 자료를 바꾸거나 지우면 위키까지 바뀐다. 그 공간의 관리자만 할 수 있다.
  const canManage = Boolean(doc) && (doc.previewOnly || canManageSpace(doc.scopeKey))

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
          toast.error('이 문서의 원본 파일을 다시 찾을 수 없습니다. 다시 업로드해주세요.')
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
      if (error?.response?.status === 403) toast.error('이 문서를 다운로드할 권한이 없습니다.')
      else toast.error('다운로드에 실패했습니다.')
    } finally {
      setDownloading(false)
    }
  }

  if (isLoading || !doc) {
    return (
      <div className="flex justify-center py-16">
        <Spinner />
      </div>
    )
  }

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

      {/* 처리 상태와 실패 사유는 여기 두지 않는다(S15P11B106-248). 요약 목록에서 보고, 이 화면은 자료 자체를 본다. */}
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
          toast.success('원본 문서를 삭제했습니다.')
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

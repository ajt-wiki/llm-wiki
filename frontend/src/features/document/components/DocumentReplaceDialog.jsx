import { useEffect, useState } from 'react'
import { X } from 'lucide-react'
import { Button, Modal, useToast } from '@/components/ui'
import DropArea from '@/components/ui/DropArea'
import ProgressBar from '@/components/ui/ProgressBar'
import { DOCUMENT_APPROVAL, FILE_MIME_TYPES } from '@/shared/constants/enums'
import { useReplaceDocumentFile } from '../queries'
import FileCell from './FileCell'

const ALLOWED_EXTENSIONS = ['pdf', 'docx', 'txt', 'md', 'csv', 'xlsx']
const MAX_FILE_SIZE = 20 * 1024 * 1024

function fileExtension(name) {
  return name?.includes('.') ? name.split('.').pop().toLowerCase() : ''
}

export default function DocumentReplaceDialog({ open, document, onClose, onStarted }) {
  const toast = useToast()
  const [file, setFile] = useState(null)
  // progress=null이면 아직 업로드 전. 값이 있으면 axios가 보고한 실제 전송률(%)이다.
  const [progress, setProgress] = useState(null)
  const replaceMutation = useReplaceDocumentFile(document?.documentId)
  const uploading = replaceMutation.isPending

  useEffect(() => {
    if (!open) {
      setFile(null)
      setProgress(null)
    }
  }, [open])

  function selectFile(nextFile) {
    if (!nextFile) return
    const extension = fileExtension(nextFile.name)
    if (!ALLOWED_EXTENSIONS.includes(extension)) {
      toast.error('PDF, DOCX, TXT, MD, CSV, XLSX 파일만 선택할 수 있습니다.')
      return
    }
    // 확장자만 바꿔치기한 파일 차단. 브라우저가 type을 비워 보낼 수 있어 값이 있을 때만 본다.
    const allowedMimeTypes = FILE_MIME_TYPES[extension] ?? []
    if (nextFile.type && !allowedMimeTypes.includes(nextFile.type)) {
      toast.error('확장자와 실제 파일 형식이 다릅니다.')
      return
    }
    if (nextFile.size > MAX_FILE_SIZE) {
      toast.error('파일은 최대 20MB까지 선택할 수 있습니다.')
      return
    }
    setFile(nextFile)
    setProgress(null)
  }

  function handleClose() {
    if (uploading) return
    setFile(null)
    setProgress(null)
    onClose?.()
  }

  function handleReplace() {
    if (!file || uploading) return
    setProgress(0)
    const payload = {
      file,
      onUploadProgress: (event) => {
        const total = event.total ?? file.size
        if (!total) return
        setProgress(Math.min(100, Math.round((event.loaded / total) * 100)))
      },
    }
    replaceMutation.mutate(payload, {
      onSuccess: (result) => {
        toast.success(result?.jobId ? '원본 문서 교체 작업을 시작했습니다.' : '파일을 바꿨습니다.')
        setFile(null)
        setProgress(null)
        onStarted?.(result)
      },
      // api/client.js 가 에러를 { status, code, message } 로 정규화해 reject 하므로
      // error.response 가 아니라 error.status 를 본다.
      onError: (error) => {
        setProgress(null)
        if (error?.status === 409) {
          // 처리 중이거나 같은 파일이 이미 있는 경우다. 어느 쪽인지는 서버 안내에 있다.
          toast.error(error?.message ?? '현재 처리 중인 문서는 교체할 수 없습니다.')
        } else if (error?.status === 400) {
          toast.error(error?.message ?? '교체할 파일의 형식이나 용량을 확인해주세요.')
        } else {
          toast.error(error?.message ?? '원본 문서를 교체하지 못했습니다.')
        }
      },
    })
  }

  if (!document) return null

  // 승인 전 자료는 AI가 읽은 적이 없다. 파일만 바꾸고 버전도 남기지 않는다.
  const approved = document.approvalStatus === DOCUMENT_APPROVAL.APPROVED

  return (
    <Modal
      open={open}
      onClose={handleClose}
      closeOnOverlay={!uploading}
      size="lg"
      title="새 파일로 바꾸기"
      description={
        approved
          ? 'AI가 새 파일을 읽고 위키를 고칩니다. 그때까지는 지금 파일이 그대로 쓰이고, 그 뒤에도 버전 기록에서 되돌릴 수 있습니다.'
          : '아직 승인 전이라 파일만 바뀝니다. 공간 관리자가 새 파일을 보고 승인합니다.'
      }
      footer={
        <>
          <Button variant="outline" onClick={handleClose} disabled={uploading}>
            취소
          </Button>
          <Button onClick={handleReplace} disabled={!file} loading={uploading}>
            바꾸기
          </Button>
        </>
      }
    >
      <h3 className="mb-2 text-sm font-bold text-slate-900">지금 파일</h3>
      <FileCell document={document} />

      <h3 className="mt-5 mb-2 text-sm font-bold text-slate-900">새 파일</h3>
      {file ? (
        <>
          <div className="flex items-center gap-3">
            <div className="min-w-0 flex-1">
              <FileCell document={{ originalFileName: file.name, fileSize: file.size }} />
            </div>
            {uploading ? (
              <span className="text-sm text-slate-600 tabular-nums">{progress ?? 0}%</span>
            ) : (
              <button
                type="button"
                onClick={() => setFile(null)}
                className="focus-ring grid size-8 place-items-center rounded-lg text-slate-500 hover:bg-slate-100 hover:text-slate-900"
                aria-label="다른 파일 고르기"
              >
                <X className="size-4" />
              </button>
            )}
          </div>
          {progress !== null && <ProgressBar percent={progress} label="올리는 중" className="mt-2" />}
        </>
      ) : (
        <DropArea
          accept={ALLOWED_EXTENSIONS}
          multiple={false}
          hint="PDF, DOCX, TXT, MD, CSV, XLSX. 20MB까지"
          onFiles={(files) => selectFile(files?.[0])}
        />
      )}
      <p className="mt-3 text-xs text-slate-600">
        공간({document.spaceName ?? '없음'})과 카테고리({document.documentCategoryName ?? '없음'})는 그대로입니다.
      </p>
    </Modal>
  )
}

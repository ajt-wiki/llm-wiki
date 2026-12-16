import { useEffect, useRef, useState } from 'react'
import { ArrowDown, ArrowLeftRight, FileText, History, Info, Upload, X } from 'lucide-react'
import { Button, Modal, useToast } from '@/components/ui'
import { DOCUMENT_APPROVAL, FILE_MIME_TYPES } from '@/shared/constants/enums'
import { useReplaceDocumentFile } from '../queries'

const ALLOWED_EXTENSIONS = ['pdf', 'docx', 'txt', 'md', 'csv', 'xlsx']
const MAX_FILE_SIZE = 20 * 1024 * 1024

function formatBytes(bytes) {
  if (!bytes && bytes !== 0) return '-'
  const mb = bytes / (1024 * 1024)
  return mb >= 1 ? `${mb.toFixed(1)} MB` : `${Math.max(1, Math.round(bytes / 1024))} KB`
}

function fileExtension(name) {
  return name?.includes('.') ? name.split('.').pop().toLowerCase() : ''
}

export default function DocumentReplaceDialog({ open, document, onClose, onStarted }) {
  const toast = useToast()
  const fileInputRef = useRef(null)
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

  const spaceName = document.spaceName ?? '미지정'
  // 승인 전 자료는 AI가 읽은 적이 없다. 파일만 바꾸고 버전도 남기지 않는다.
  const approved = document.approvalStatus === DOCUMENT_APPROVAL.APPROVED

  return (
    <Modal
      open={open}
      onClose={handleClose}
      closeOnOverlay={!uploading}
      showClose={false}
      size="lg"
      footerClassName="grid grid-cols-2 gap-3 bg-slate-50 px-6 py-4"
      footer={
        <>
          <Button variant="outline" onClick={handleClose} disabled={uploading} fullWidth>
            취소
          </Button>
          <Button
            variant="primary"
            onClick={handleReplace}
            disabled={!file}
            loading={uploading}
            fullWidth
          >
            교체
          </Button>
        </>
      }
    >
      <span className="flex size-12 items-center justify-center rounded-2xl bg-primary-50 text-primary-600">
        <ArrowLeftRight className="size-6" />
      </span>
      <h2 className="mt-4 text-xl font-bold text-slate-900">원본 문서를 교체할까요?</h2>
      <p className="mt-1.5 text-sm text-slate-500">
        {approved
          ? '새로 올린 문서가 AI 작업을 거쳐 위키에 반영되고, 지금 원본은 지난 버전으로 남습니다.'
          : '아직 승인 전이라 파일만 바뀝니다. 공간 관리자가 새 파일을 보고 승인합니다.'}
      </p>

      <p className="mt-5 text-xs font-semibold text-slate-400">{approved ? '지난 버전이 되는 문서' : '지금 파일'}</p>
      <div className="mt-2 rounded-xl border border-slate-200 bg-slate-50 px-3 py-3">
        <div className="flex items-center gap-3">
          <span className="flex size-9 shrink-0 items-center justify-center rounded-lg bg-white text-slate-500">
            <FileText className="size-4" />
          </span>
          <div className="min-w-0 flex-1">
            <p className="truncate text-sm font-bold text-slate-800">{document.originalFileName}</p>
            <p className="mt-0.5 text-xs text-slate-400">
              {fileExtension(document.originalFileName).toUpperCase()} · {formatBytes(document.fileSize)}
            </p>
          </div>
          <span className="rounded-lg bg-slate-200 px-2 py-1 text-[11px] font-semibold text-slate-600">
            {approved ? '지금 버전' : '승인 전'}
          </span>
        </div>
        <div className="mt-2 flex flex-wrap gap-1.5 text-[11px]">
          <span className="rounded-md border border-slate-200 bg-white px-2 py-1 text-slate-600">
            공간&nbsp; <strong>{spaceName}</strong>
          </span>
          <span className="rounded-md border border-slate-200 bg-white px-2 py-1 text-slate-600">
            카테고리&nbsp; <strong>{document.documentCategoryName ?? '미분류'}</strong>
          </span>
        </div>
      </div>

      <div className="flex justify-center py-2 text-slate-400">
        <ArrowDown className="size-4" />
      </div>

      <p className="text-xs font-semibold text-slate-400">
        새로 등록되는 문서{uploading ? ' · 업로드 중' : ''}
      </p>
      {!file ? (
        <button
          type="button"
          onClick={() => fileInputRef.current?.click()}
          onDragOver={(event) => event.preventDefault()}
          onDrop={(event) => {
            event.preventDefault()
            selectFile(event.dataTransfer.files?.[0])
          }}
          className="focus-ring mt-2 flex w-full flex-col items-center rounded-xl border border-dashed border-primary-300 bg-primary-50/50 px-4 py-5 text-center hover:bg-primary-50"
        >
          <span className="flex size-9 items-center justify-center rounded-xl border border-primary-200 bg-white text-primary-500">
            <Upload className="size-4" />
          </span>
          <span className="mt-2 text-sm font-semibold text-slate-700">
            파일을 끌어다 놓거나 클릭해서 선택
          </span>
          <span className="mt-1 text-xs text-slate-400">
            PDF · DOCX · TXT · MD · CSV · XLSX · 최대 20MB
          </span>
        </button>
      ) : (
        <div className="mt-2 rounded-xl border border-primary-200 bg-white px-3 py-3">
          <div className="flex items-center gap-3">
            <span className="flex size-9 shrink-0 items-center justify-center rounded-lg bg-primary-50 text-primary-500">
              <FileText className="size-4" />
            </span>
            <div className="min-w-0 flex-1">
              <p className="truncate text-sm font-bold text-slate-800">{file.name}</p>
              <p className="mt-0.5 text-xs text-slate-400">
                {fileExtension(file.name).toUpperCase()} · {formatBytes(file.size)}
              </p>
            </div>
            {progress !== null ? (
              <span className="text-xs font-bold text-primary-600">{progress}%</span>
            ) : (
              <>
                <span className="rounded-lg bg-primary-50 px-2 py-1 text-[11px] font-semibold text-primary-600">
                  선택 완료
                </span>
                <button
                  type="button"
                  onClick={() => {
                    setFile(null)
                    setProgress(null)
                  }}
                  className="focus-ring rounded-md p-1 text-slate-400 hover:bg-slate-100"
                  aria-label="선택 파일 변경"
                >
                  <X className="size-4" />
                </button>
              </>
            )}
          </div>
          {progress !== null && (
            <div className="mt-2 h-1.5 overflow-hidden rounded-full bg-slate-100">
              <div
                className="h-full rounded-full bg-gradient-to-r from-blue-500 to-violet-600 transition-[width]"
                style={{ width: `${progress}%` }}
              />
            </div>
          )}
        </div>
      )}
      <input
        ref={fileInputRef}
        type="file"
        accept=".pdf,.docx,.txt,.md,.csv,.xlsx"
        className="hidden"
        onChange={(event) => {
          selectFile(event.target.files?.[0])
          event.target.value = ''
        }}
      />

      <div className="mt-3 grid grid-cols-2 gap-3">
        <MetadataField label="공간" value={spaceName} />
        <MetadataField label="카테고리" value={document.documentCategoryName ?? '미분류'} />
      </div>
      <p className="mt-2 text-xs text-slate-400">
        기존 문서의 분류가 그대로 적용됩니다.
      </p>

      {approved && (
        <>
          <div className="mt-3 flex items-center gap-2 rounded-xl bg-primary-50 px-3 py-2.5 text-xs text-slate-500">
            <Info className="size-4 shrink-0 text-primary-500" />
            새 문서는 AI 작업을 거쳐 기존 위키 문서에 반영됩니다.
          </div>
          <div className="mt-2 flex items-center gap-2 rounded-xl bg-slate-50 px-3 py-2.5 text-xs text-slate-500">
            <History className="size-4 shrink-0 text-slate-400" />
            위키 반영이 끝날 때까지는 지금 원본이 그대로 쓰이고, 그 뒤에도 버전 기록에서 되돌릴 수 있습니다.
          </div>
        </>
      )}
    </Modal>
  )
}

function MetadataField({ label, value }) {
  return (
    <div>
      <p className="mb-1.5 text-xs font-medium text-slate-500">{label}</p>
      <div className="flex min-h-10 items-center rounded-lg border border-slate-200 bg-slate-50 px-3 text-sm font-semibold text-slate-700">
        <span className="truncate">{value}</span>
      </div>
    </div>
  )
}

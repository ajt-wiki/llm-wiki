import { useEffect, useRef, useState } from 'react'
import { useToast } from '@/components/ui'
import DropArea from '@/components/ui/DropArea'
import StateText from '@/components/ui/StateText'
import { fileSizeLabel } from '@/shared/lib/fileLabel'
import { checkUploadFiles } from '../uploadFileChecks'
import { uploadFileStateOf } from '../uploadFileState'

const NO_FILES = []

// 파일을 놓는 칸. 파일을 고르면 그 자리에 하나씩 처리되는 모습을 보여 준다.
export default function UploadArea({
  title,
  description,
  accept,
  selectedFiles = NO_FILES,
  onFilesSelected,
  onUploadComplete,
  onUploadFile,
  onUploaded,
  onUploadFailed,
  validateFileContent,
  queuedCount = 0,
  queuedBytes = 0,
}) {
  const toast = useToast()
  const handlersRef = useRef({})
  const [currentIndex, setCurrentIndex] = useState(0)
  // 진행 중인 파일의 실제 전송률(%). 서버로 보내지 않는 카드에서는 null이다.
  const [progress, setProgress] = useState(null)
  const [failedNames, setFailedNames] = useState([])
  // 이 카드가 파일을 서버로 직접 보내는지. 보내는 카드만 실제 전송률을 표시한다.
  const uploadsToServer = Boolean(onUploadFile)

  useEffect(() => {
    handlersRef.current = { onUploadComplete, onUploadFile, onUploaded, onUploadFailed }
  }, [onUploadComplete, onUploadFile, onUploaded, onUploadFailed])

  // 고른 파일을 하나씩 처리한다.
  //
  // onUploadFile이 있으면 그 파일을 실제로 서버에 보내고 전송률을 그대로 보여준다
  // (S15P11B106-276). 없으면(일정 파일) 예전처럼 로컬 대기 목록에 담기만 한다 —
  // POST /schedule-sources가 공개 범위를 필수로 받아 분류 전에 올릴 수 없다.
  useEffect(() => {
    if (!selectedFiles.length) {
      setCurrentIndex(0)
      setProgress(null)
      setFailedNames([])
      return undefined
    }

    let cancelled = false
    setCurrentIndex(0)
    setFailedNames([])
    ;(async () => {
      const uploaded = []
      const failed = []
      for (let index = 0; index < selectedFiles.length; index += 1) {
        if (cancelled) return
        const file = selectedFiles[index]
        setCurrentIndex(index)
        const handlers = handlersRef.current
        if (handlers.onUploadFile) {
          setProgress(0)
          try {
            await handlers.onUploadFile(file, {
              onProgress: (percent) => {
                if (!cancelled) setProgress(percent)
              },
            })
            uploaded.push(file)
          } catch (error) {
            // 한 건이 실패해도 나머지는 계속 올린다. 실패한 파일만 알려준다.
            failed.push(file.name)
            setFailedNames((current) => [...current, file.name])
            handlers.onUploadFailed?.(file, error)
          }
        } else {
          await handlers.onUploadComplete?.([file], {
            index,
            isLast: index === selectedFiles.length - 1,
            files: selectedFiles,
          })
          uploaded.push(file)
        }
      }
      if (cancelled) return
      setProgress(null)
      setCurrentIndex(selectedFiles.length)
      if (uploaded.length) handlersRef.current.onUploaded?.(uploaded)
      // 실패한 파일이 있으면 목록을 남겨 무엇이 안 올라갔는지 보이게 한다.
      if (failed.length === 0) onFilesSelected([])
    })()

    return () => {
      cancelled = true
    }
  }, [selectedFiles, onFilesSelected])

  async function selectFiles(fileList) {
    const { accepted, errorMessage } = await checkUploadFiles(fileList, {
      accept,
      validateFileContent,
      queuedCount,
      queuedBytes,
    })
    if (errorMessage) toast.error(errorMessage)
    if (accepted.length) onFilesSelected(accepted)
  }

  function cancelSelection() {
    setCurrentIndex(0)
    setProgress(null)
    setFailedNames([])
    onFilesSelected([])
  }

  if (!selectedFiles.length) {
    return (
      <DropArea accept={accept} hint={description} onFiles={selectFiles}>
        {title}
      </DropArea>
    )
  }

  // 실패한 파일이 있을 때만 다 끝난 뒤에도 목록이 남는다.
  const finished = currentIndex >= selectedFiles.length

  return (
    <section className="rounded-lg border border-slate-300 bg-white px-4 py-3">
      <div className="flex items-center justify-between gap-3">
        <h2 className="text-sm font-bold text-slate-900">
          {title}{' '}
          <span className="font-normal text-slate-600 tabular-nums">
            {finished
              ? `${selectedFiles.length}개 중 ${failedNames.length}개를 올리지 못했습니다`
              : `${selectedFiles.length}개 중 ${currentIndex + 1}번째`}
          </span>
        </h2>
        <button
          type="button"
          onClick={cancelSelection}
          className="focus-ring rounded-sm px-1 text-sm text-slate-600 hover:text-slate-900 hover:underline"
        >
          {finished ? '닫기' : '그만두기'}
        </button>
      </div>
      <ul className="mt-2 max-h-56 divide-y divide-slate-200 overflow-y-auto" aria-live="polite">
        {selectedFiles.map((file, index) => {
          const { tone, label } = uploadFileStateOf({
            index,
            currentIndex,
            failed: failedNames.includes(file.name),
            progress,
            uploadsToServer,
          })
          return (
            <li key={`${file.name}-${file.lastModified}-${index}`} className="flex items-center gap-3 py-1.5 text-sm">
              <span className="min-w-0 flex-1 truncate" title={file.name}>
                {file.name}
              </span>
              <span className="shrink-0 text-xs text-slate-500 tabular-nums">{fileSizeLabel(file.size)}</span>
              <StateText tone={tone} className="shrink-0 tabular-nums">
                {label}
              </StateText>
            </li>
          )
        })}
      </ul>
    </section>
  )
}

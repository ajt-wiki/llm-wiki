import { useEffect, useRef, useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { Trash2 } from 'lucide-react'
import { Button, ConfirmDialog, EmptyState, useToast } from '@/components/ui'
import { useAuth } from '@/hooks/useAuth'
import {
  DOCUMENT_APPROVAL,
  FILE_ACCEPT,
  SCHEDULE_VISIBILITY,
} from '@/shared/constants/enums'
import {
  useCreateAiJob,
  useDeleteDocument,
  useDocuments,
  useUploadDocuments,
  useUploadScheduleSource,
} from '../queries'
import DocumentTable from '../components/DocumentTable'
import DocumentSectionTabs from '../components/DocumentSectionTabs'
import UploadArea from '../components/UploadArea'
import { useAiJobQueue } from '../useAiJobQueue'
import { inUploadOrder } from '../waitingOrder'
import AiJobStartDialog from '../components/AiJobStartDialog'
import AiJobProgressDialog from '../components/AiJobProgressDialog'
import ScheduleExtractionDialog from '../components/ScheduleExtractionDialog'
import { sortExtractionResults } from '../scheduleExtraction'
import { validateScheduleSourceFile, validateWikiSourceFile } from '../validateWikiSourceFile'

// Figma 4R — 문서 관리 목록. 업로드·처리 현황을 관리자가 확인하는 화면.
// AI 작업을 시작할 수 있을 만큼 정해진 문서인지.
function isAssigned(document) {
  if (document.uploadKind === 'schedule') {
    return document.visibilityType === SCHEDULE_VISIBILITY.ALL || (document.scopeKeys ?? []).length > 0
  }
  return Boolean(document.scopeKey && document.documentCategoryId)
}

export default function DocumentListPage() {
  const toast = useToast()
  const { user } = useAuth()
  const navigate = useNavigate()
  const [previewUploadFiles, setPreviewUploadFiles] = useState([])
  const [previewScheduleFiles, setPreviewScheduleFiles] = useState([])
  const [startOpen, setStartOpen] = useState(false)
  const [progressOpen, setProgressOpen] = useState(false)
  const [progressJobIds, setProgressJobIds] = useState([])
  const [progressJobRefs, setProgressJobRefs] = useState([])
  const [progressDocumentCount, setProgressDocumentCount] = useState(0)
  const [scheduleDialogOpen, setScheduleDialogOpen] = useState(false)
  const [scheduleResult, setScheduleResult] = useState(undefined)
  const [removing, setRemoving] = useState(null)
  const mountedRef = useRef(true)
  useEffect(() => {
    mountedRef.current = true
    return () => {
      mountedRef.current = false
    }
  }, [])
  // 문서 파일 대기 목록은 서버에서 읽는다 (S15P11B106-276). 파일을 고르는 즉시 업로드하므로
  // 새로고침해도 남아 있다.
  //
  // 기준은 status=uploaded다 — 업로드는 끝났고 아직 AI 작업이 시작되지 않은 문서. classified로
  // 거르면 분류를 지정하는 순간 목록에서 사라져 「지정 후 시작」을 할 수 없다. 작업이 시작되면
  // 문서가 parsing으로 넘어가면서 자연히 빠진다.
  //
  // 승인을 기다리는 자료는 여기 두지 않는다(「자료 승인」에서 본다). 그래서 승인된 것과 아직 공간을
  // 고르지 않은 것을 나눠 부른다 — 한 번에 부르면 승인 대기가 많을 때 앞자리를 차지해 밀려난다.
  const approvedQuery = useDocuments({
    status: 'uploaded',
    approvalStatus: DOCUMENT_APPROVAL.APPROVED,
    size: 100,
  })
  const unclassifiedQuery = useDocuments({ status: 'uploaded', classified: false, size: 100 })
  // 공간을 정하지 않은 자료는 올리거나 파일을 바꾼 지 30일이 지나면 서버가 알리지 않고 지운다.
  const unclassifiedCount = unclassifiedQuery.data?.items?.length ?? 0
  const pendingDocuments = [
    ...(unclassifiedQuery.data?.items ?? []),
    ...(approvedQuery.data?.items ?? []),
  ]
  // 일정 파일은 아직 로컬 대기다. POST /schedule-sources가 공개 범위를 필수로 받아
  // 분류 전에 올릴 수 없다 — 일정 쪽 초안 지원은 별건이다.
  const {
    queueDocuments: previewQueueDocuments,
    queueMetadata,
    addDocuments,
    updateMetadata,
    removeDocuments,
    extractingSchedules,
    startScheduleExtraction,
    finishScheduleExtraction,
  } = useAiJobQueue()
  // 일정 추출 진행 상태는 셸이 들고 있다 — 문서 관리를 떠나도 유지돼야 일정 관리에서 이어 볼 수
  // 있다(S15P11B106-287). 진행 중인 파일은 시작 대상에서 빼고 삭제도 막는다(S15P11B106-284).
  const processingScheduleIds = new Set(extractingSchedules.map((file) => file.documentId))
  const scheduleUploadCount = processingScheduleIds.size
  const uploadDocumentsMutation = useUploadDocuments()
  const uploadScheduleMutation = useUploadScheduleSource()
  const createAiJobMutation = useCreateAiJob()
  const deleteDocumentMutation = useDeleteDocument()
  // 모달의 「시작 중…」은 작업 생성만 기다린다. 일정 파일 전송은 모달을 닫은 뒤 진행한다 —
  // 파싱·추출이 동기라 오래 걸려서, 기다리면 화면이 붙잡힌다.
  const isStarting = createAiJobMutation.isPending || scheduleUploadCount > 0
  // 오버레이(queueMetadata)는 서버 문서에도 씌운다. 공간만 먼저 고른 상태는 아직
  // 서버에 저장할 수 없어(카테고리와 함께 보내야 한다) 화면에만 담아 둔다.
  const withOverlay = (document) => ({ ...document, ...queueMetadata[document.documentId] })
  const scheduleDocuments = previewQueueDocuments.map(withOverlay)
  const waitingDocuments = inUploadOrder([...pendingDocuments.map(withOverlay), ...scheduleDocuments])
  // 전송 중인 일정 파일은 시작 대상에서 뺀다 — 버튼을 잠그긴 했지만 중복 전송의 유일한 방어선을
  // 화면 상태 하나에 걸지 않는다.
  const readyDocuments = waitingDocuments
    .filter(isAssigned)
    .filter((document) => !processingScheduleIds.has(document.documentId))
  const allAssigned = waitingDocuments.length > 0 && readyDocuments.length === waitingDocuments.length
  const unassignedCount = waitingDocuments.filter((document) => !isAssigned(document)).length
  // 업로드 카드가 개수·총합 제한을 판단할 때 쓴다.
  const queuedBytes = waitingDocuments.reduce(
    (total, document) => total + (document.fileSize ?? 0),
    0,
  )

  // 일정 파일은 병렬로 보낸다. 서로 독립적인 요청이라 순차로 돌리면 파일 수만큼 시간이
  // 곱해진다(3개면 최장 9분). 실패한 파일만 대기 목록에 남긴다.
  async function extractSchedules(documents) {
    startScheduleExtraction(documents)
    setScheduleDialogOpen(true)
    const results = await Promise.allSettled(
      documents.map((document) =>
        uploadScheduleMutation.mutateAsync({
          file: document.sourceFile,
          visibilityType: document.visibilityType,
          scopeKeys: document.scopeKeys,
        }),
      ),
    )
    finishScheduleExtraction()

    // 일정이 하나도 없다는 답(no_schedule)도 못 찾은 것으로 세어 파일을 남긴다.
    const { found, failed } = sortExtractionResults(documents, results)
    setScheduleResult({ found: found.length, failed })
    removeDocuments(found.map((document) => document.documentId))
    // 다른 화면으로 옮겨 창을 볼 수 없으면 알림으로 알린다.
    if (!mountedRef.current) {
      if (found.length > 0) toast.success(`${found.length}개 파일에서 일정을 찾았습니다. 일정 관리에서 승인해 주세요.`)
      if (failed.length > 0) toast.error(`${failed.length}개 파일에서 일정을 찾지 못했습니다. 파일은 문서 관리에 남아 있습니다.`)
    } else if (failed.length === 0) {
      toast.success(`${found.length}개 파일에서 일정을 찾았습니다.`)
    }
    return mountedRef.current && failed.length === 0
  }

  async function removeWaiting() {
    const document = removing
    if (document.previewOnly) {
      removeDocuments([document.documentId])
      setRemoving(null)
      return
    }
    // 서버에 올라간 문서다. 위키에 반영된 적이 없으므로 서버가 바로 지운다. 공간을 정한 자료는 「지운 자료」로 간다.
    try {
      await deleteDocumentMutation.mutateAsync(document.documentId)
    } catch (error) {
      toast.error(error?.message ?? '파일을 지우지 못했습니다.')
    }
    setRemoving(null)
  }

  return (
    <section>
      <DocumentSectionTabs />

      <div className="grid gap-3 lg:grid-cols-2">
        <UploadArea
          title="위키로 만들 자료"
          description="PDF, DOCX, TXT, MD"
          accept={FILE_ACCEPT.WIKI_SOURCE}
          validateFileContent={validateWikiSourceFile}
          selectedFiles={previewUploadFiles}
          onFilesSelected={setPreviewUploadFiles}
          queuedCount={waitingDocuments.length}
          queuedBytes={queuedBytes}
          // 파일을 고르는 즉시 서버로 보낸다. 분류는 대기 목록에서 지정한다(S15P11B106-276).
          // 파일별로 요청을 나누는 이유: 진행률을 파일 단위로 보여주고, 한 건이 실패해도
          // 나머지는 올라가게 하려는 것이다.
          onUploadFile={async (file, { onProgress }) => {
            await uploadDocumentsMutation.mutateAsync({
              files: [file],
              onUploadProgress: (event) => {
                const total = event.total ?? file.size
                if (total) onProgress(Math.min(100, Math.round((event.loaded / total) * 100)))
              },
            })
          }}
          onUploaded={(uploadedFiles) => {
            const extraCount = uploadedFiles.length - 1
            toast.success(
              extraCount > 0
                ? `「${uploadedFiles[0].name}」 외 ${extraCount}개 파일을 올렸습니다. 공간과 카테고리를 골라 주세요.`
                : `「${uploadedFiles[0].name}」 파일을 올렸습니다. 공간과 카테고리를 골라 주세요.`,
            )
          }}
          onUploadFailed={(file, error) => {
            toast.error(`${shortFileName(file.name)}: ${uploadErrorMessage(error)}`)
          }}
        />
        <UploadArea
          title="달력에 넣을 일정 파일"
          description="XLSX, CSV, PDF, DOCX, TXT, MD"
          accept={FILE_ACCEPT.SCHEDULE}
          validateFileContent={validateScheduleSourceFile}
          selectedFiles={previewScheduleFiles}
          onFilesSelected={setPreviewScheduleFiles}
          queuedCount={waitingDocuments.length}
          queuedBytes={queuedBytes}
          onUploadComplete={async (files, batch) => {
            const documents = await createPreviewDocuments(files, user, 'schedule')
            addDocuments(documents)
            if (batch.isLast) {
              const extraCount = batch.files.length - 1
              toast.success(
                extraCount > 0
                  ? `「${batch.files[0].name}」 외 ${extraCount}개 일정 파일을 담았습니다. 누구에게 보일지 골라 주세요.`
                  : `「${batch.files[0].name}」 파일을 담았습니다. 누구에게 보일지 골라 주세요.`,
              )
            }
          }}
        />
      </div>

      <section className="mt-7">
        <div className="mb-3 flex flex-wrap items-center justify-between gap-x-6 gap-y-2">
          <div>
            <h2 className="text-[0.9375rem] font-bold text-slate-900">
              AI가 읽을 차례 <span className="tabular-nums">{waitingDocuments.length}</span>
            </h2>
            <p className={`mt-0.5 text-sm ${unassignedCount ? 'text-amber-700' : 'text-slate-600'}`}>
              {unassignedCount
                ? `${unassignedCount}개는 아직 공간이나 카테고리를 고르지 않았습니다. ${
                    unclassifiedCount
                      ? '30일 안에 공간을 정하지 않으면 지워집니다.'
                      : '모두 골라야 시작할 수 있습니다.'
                  }`
                : '올린 파일의 공간과 카테고리를 고르고 시작하면 AI가 읽고 위키에 반영합니다.'}
            </p>
          </div>
          <Button className="h-9 font-semibold" disabled={!allAssigned} onClick={() => setStartOpen(true)}>
            AI 작업 시작
          </Button>
        </div>

        <DocumentTable
          documents={waitingDocuments}
          loading={approvedQuery.isLoading || unclassifiedQuery.isLoading}
          error={approvedQuery.error ?? unclassifiedQuery.error}
          onRetry={() => Promise.all([approvedQuery.refetch(), unclassifiedQuery.refetch()])}
          // 서버에 있는 문서는 지정 즉시 PATCH로 저장한다 — 그래야 새로고침해도 남는다.
          // 일정 파일은 아직 로컬 대기라 화면 상태만 바꾼다.
          // 지정값은 화면 오버레이에 담는다. 서버 저장은 필드 컴포넌트가 한다 —
          // 카테고리를 고르는 시점에 공간까지 함께 PATCH로 보낸다.
          onQueueMetadataChange={(documentId, changes) => updateMetadata(documentId, changes)}
          renderAction={(doc) => (
            <button
              type="button"
              aria-label={`${doc.originalFileName} 지우기`}
              title={processingScheduleIds.has(doc.documentId) ? '일정을 찾는 중에는 지울 수 없습니다' : '지우기'}
              disabled={processingScheduleIds.has(doc.documentId)}
              onClick={() => setRemoving(doc)}
              className="focus-ring grid size-8 place-items-center rounded-lg text-slate-500 hover:bg-slate-100 hover:text-slate-900 disabled:cursor-not-allowed disabled:opacity-40"
            >
              <Trash2 className="size-4" />
            </button>
          )}
          emptyState={
            <EmptyState title="읽을 차례를 기다리는 파일이 없습니다" />
          }
        />
      </section>

      <AiJobStartDialog
        open={startOpen}
        documents={readyDocuments}
        pending={isStarting}
        onClose={() => {
          if (!isStarting) setStartOpen(false)
        }}
        onConfirm={async () => {
          // 문서 파일은 이미 서버에 있다. 작업 생성만 하면 된다 — 공간이 섞여 있어도
          // 서버가 공간별로 작업을 나눈다(POST /ai-jobs).
          const serverDocuments = readyDocuments.filter((document) => !document.previewOnly)
          // 일정 파일은 아직 로컬 대기다. 여기서 처음 전송된다.
          const scheduleDocuments = readyDocuments.filter(
            (document) => document.previewOnly && document.sourceFile,
          )

          // 1) 위키 작업을 먼저 만들고 진행 모달을 띄운다.
          //
          // 일정 업로드를 기다린 뒤에 띄우면 화면이 「시작 중…」에 오래 머문다 —
          // POST /schedule-sources는 파싱·추출까지 동기로 끝내 파일당 최대 180초다.
          // 위키 작업은 이미 백그라운드에서 돌고 있으니 그 진행부터 보여준다.
          let startedJobIds = []
          if (serverDocuments.length > 0) {
            try {
              const result = await createAiJobMutation.mutateAsync(
                serverDocuments.map((document) => Number(document.documentId)),
              )
              const jobs = result.jobs ?? []
              startedJobIds = jobs.map((job) => job.jobId)
              setProgressJobRefs(jobs.map((job) => ({
                jobId: job.jobId,
                scopeLabel: scopeLabelForJob(job, serverDocuments),
              })))
            } catch (error) {
              toast.error(uploadErrorMessage(error))
              return
            }
          }

          setStartOpen(false)
          if (startedJobIds.length > 0) {
            toast.success(`${serverDocuments.length}개 문서의 AI 작업을 시작했습니다.`)
            setProgressJobIds(startedJobIds)
            setProgressDocumentCount(serverDocuments.length)
            setProgressOpen(true)
          }

          if (scheduleDocuments.length === 0) {
            if (startedJobIds.length === 0) navigate('/admin/documents/source')
            return
          }

          // 2) 찾은 일정만 있으면 바로 승인하러 간다. 실패한 파일이 있으면 창에서 이유를 본다.
          const allFound = await extractSchedules(scheduleDocuments)
          if (startedJobIds.length === 0 && allFound) navigate('/admin/schedules?tab=drafts')
        }}
      />

      <ScheduleExtractionDialog
        // 위키 작업 창과 겹쳐 뜨지 않게 그 창을 닫은 뒤에 보여 준다.
        open={scheduleDialogOpen && !progressOpen}
        files={extractingSchedules}
        result={scheduleResult}
        onRetry={extractSchedules}
        onClose={() => setScheduleDialogOpen(false)}
        onOpenSchedules={() => {
          setScheduleDialogOpen(false)
          navigate('/admin/schedules?tab=drafts')
        }}
      />

      <AiJobProgressDialog
        open={progressOpen}
        jobIds={progressJobIds}
        jobRefs={progressJobRefs}
        documentCount={progressDocumentCount}
        onBackground={() => setProgressOpen(false)}
        onDone={() => {
          setProgressOpen(false)
          navigate('/admin/documents/summaries')
        }}
      />

      <ConfirmDialog
        open={Boolean(removing)}
        onClose={() => setRemoving(null)}
        onConfirm={removeWaiting}
        title="올린 파일을 지울까요?"
        description={
          removing?.documentCategoryId && !removing.previewOnly
            ? `「${removing.originalFileName ?? ''}」 파일을 지웁니다. 30일 동안 「지운 자료」에서 되살릴 수 있습니다.`
            : `「${removing?.originalFileName ?? ''}」 파일을 지웁니다. 다시 쓰려면 새로 올려야 합니다.`
        }
        confirmLabel="지우기"
        tone="danger"
        loading={deleteDocumentMutation.isPending}
      />
    </section>
  )
}

function scopeLabelForJob(job, documents) {
  const jobDocumentIds = new Set((job.documentIds ?? []).map(String))
  const document = documents.find((item) => jobDocumentIds.has(String(item.documentId)))
  return document?.spaceName ?? job.scopeKey
}

// 실패 원인을 그대로 보여준다.
//
// api/client.js 의 응답 인터셉터가 axios 에러를 { status, code, message, fieldErrors } 로
// 정규화해 reject 한다 — `error.response` 는 없다. 그걸 읽으려 하면 서버가 준 이유가
// 가려지고 매번 기본 문구만 뜬다.
function uploadErrorMessage(error) {
  const fieldMessage = error?.fieldErrors?.[0]?.message
  if (fieldMessage) return fieldMessage
  if (error?.message) return error.message
  return '서버에 연결하지 못했습니다.'
}

// 토스트가 파일명으로 가득 차지 않게 줄인다. 긴 회의록 파일명이 흔하다.
function shortFileName(fileName) {
  return fileName.length > 40 ? `${fileName.slice(0, 37)}…` : fileName
}

async function createPreviewDocuments(files, uploader, uploadKind) {
  const createdAt = new Date().toISOString()
  const batchId = Date.now()

  return Promise.all(
    files.map(async (file, index) => ({
      documentId: `preview-${batchId}-${index}`,
      originalFileName: file.name,
      fileSize: file.size,
      mimeType: file.type,
      sourceFile: file,
      uploadKind,
      previewContent: file.name.toLowerCase().endsWith('.md') ? await file.text() : null,
      downloadUrl: URL.createObjectURL(file),
      documentCategoryId: null,
      documentCategoryName: null,
      visibilityType: null,
      scopeKeys: [],
      status: 'uploaded',
      uploadedAt: createdAt,
      uploadedBy: uploader
        ? { userId: uploader.userId, name: uploader.name }
        : null,
      previewOnly: true,
    })),
  )
}

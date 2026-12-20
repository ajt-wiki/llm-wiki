import { useEffect, useState } from 'react'
import { useNavigate, useParams } from 'react-router-dom'
import { Button, DataTable, ConfirmDialog, Spinner, useToast } from '@/components/ui'
import ProgressBar from '@/components/ui/ProgressBar'
import StateText from '@/components/ui/StateText'
import SectionBar, { BackLink } from '@/components/layout/SectionBar'
import { useAiJobPolling } from '../hooks/useAiJobPolling'
import { useDocumentDetails } from '../hooks/useDocumentDetails'
import { useRetryDocument } from '../queries'
import AiJobDocumentSummaryModal from '../components/AiJobDocumentSummaryModal'
import { resultFile } from '../aiJobResultPresentation'
import FileCell from '../components/FileCell'
import { DOC_STATUS_TONE, DOC_STATUS_LABEL, STAGE_LABEL } from '../status'

// 결과가 확정된 문서 상태. 이때만 요약을 열 수 있다.
const SETTLED = new Set(['completed', 'failed', 'cancelled'])

// Figma 4-5R — AI 작업 처리 중. useAiJobPolling으로 2초 폴링하며 문서별 진행을 order 순으로 표시한다.
// 개별 문서 실패는 작업 전체 실패가 아니다(FR-AI-005) — 문서 단위로만 실패를 표시한다.
export default function AiJobProgressPage() {
  const { jobId } = useParams()
  const navigate = useNavigate()
  const toast = useToast()
  const [cancelOpen, setCancelOpen] = useState(false)
  // 끝난 문서의 요약·실패 사유를 여기서도 볼 수 있게 한다(S15P11B106-300). 예전에는 작업이
  // 전부 끝나 요약 화면으로 넘어갈 때까지 기다려야 했다 — 7건 중 1건이 실패했는데 왜 실패했는지
  // 확인할 방법이 없었다.
  const [selectedResult, setSelectedResult] = useState(null)
  const { job, documentResults, progress, isFinished, cancel } = useAiJobPolling(jobId)

  // 종료 상태(completed/failed/cancelled)에 도달하면 요약 화면으로 자동 이동한다.
  useEffect(() => {
    if (isFinished) navigate(`/admin/documents/jobs/${jobId}/summary`, { replace: true })
  }, [isFinished, jobId, navigate])

  const docById = useDocumentDetails(documentResults.map((r) => r.documentId))
  const retryMutation = useRetryDocument()

  const columns = [
    {
      key: 'fileName',
      header: '파일',
      className: 'cell-fill py-2',
      render: (r) => (
        <FileCell
          document={resultFile(r, docById[r.documentId])}
          // 아직 읽는 중인 자료는 보여줄 결과가 없다. 끝난 것만 열 수 있다.
          onOpen={SETTLED.has(r.status) ? () => setSelectedResult(r) : undefined}
        />
      ),
    },
    {
      key: 'stage',
      header: '지금 하는 일',
      render: (r) =>
        SETTLED.has(r.status) || !r.currentStage ? null : (STAGE_LABEL[r.currentStage] ?? r.currentStage),
    },
    {
      key: 'status',
      header: '상태',
      className: 'min-w-28',
      render: (r) => <StateText tone={DOC_STATUS_TONE[r.status]}>{DOC_STATUS_LABEL[r.status] ?? r.status}</StateText>,
    },
  ]

  if (!job) {
    return (
      <div className="flex justify-center py-16">
        <Spinner />
      </div>
    )
  }

  const percent = progress.total ? Math.round((progress.completed / progress.total) * 100) : 0

  return (
    <section>
      {/* 화면을 떠나도 작업은 서버에서 계속 돌고, 요약 목록에서 다시 열 수 있다(S15P11B106-300). */}
      <SectionBar>
        <BackLink to="/admin/documents/summaries">요약 목록</BackLink>
        <Button size="sm" variant="ghost" className="-mr-3 ml-auto" onClick={() => setCancelOpen(true)}>
          작업 중단
        </Button>
      </SectionBar>

      <div className="mb-5">
        <h2 className="text-xl font-bold tracking-tight text-slate-900">
          {progress.total}개 중 {progress.completed}개를 읽었습니다
        </h2>
        <p className="mt-1 text-sm text-slate-600">
          올린 순서대로 하나씩 읽습니다. 다른 화면으로 가도 계속 읽습니다.
          {progress.failed > 0 && (
            <span className="ml-2 font-semibold text-rose-700">{progress.failed}개는 읽지 못했습니다.</span>
          )}
        </p>
        <ProgressBar percent={percent} label="읽은 자료" className="mt-3" />
      </div>

      <DataTable columns={columns} rows={documentResults} rowKey="documentId" tableClassName="min-w-[520px]" />

      <ConfirmDialog
        open={cancelOpen}
        onClose={() => setCancelOpen(false)}
        onConfirm={() => {
          cancel()
          setCancelOpen(false)
        }}
        title="작업을 중단할까요?"
        confirmLabel="작업 중단"
        tone="danger"
      >
        <p className="text-sm text-slate-600">
          이미 처리 중인 문서는 즉시 멈추지 않고 완료된 뒤 중단됩니다. 아직 시작하지 않은 문서만 취소됩니다.
        </p>
      </ConfirmDialog>

      <AiJobDocumentSummaryModal
        open={Boolean(selectedResult)}
        onClose={() => setSelectedResult(null)}
        job={job}
        result={selectedResult}
        document={selectedResult ? docById[selectedResult.documentId] : undefined}
        onRetry={(documentId) =>
          retryMutation.mutate(documentId, {
            onSuccess: () => setSelectedResult(null),
            onError: (error) => toast.error(error?.message ?? '다시 읽지 못했습니다.'),
          })
        }
        retrying={retryMutation.isPending}
      />
    </section>
  )
}

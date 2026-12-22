import { useEffect, useState } from 'react'
import { useNavigate, useParams } from 'react-router-dom'
import { Button, DataTable, Spinner, useToast } from '@/components/ui'
import LoadError from '@/components/ui/LoadError'
import SpaceName from '@/components/ui/SpaceName'
import SectionBar, { BackLink } from '@/components/layout/SectionBar'
import { useAiJob, useCancelAiJob, useStartAiJob } from '../queries'
import { useDocumentDetails } from '../hooks/useDocumentDetails'
import AiJobStartDialog from '../components/AiJobStartDialog'
import AiJobStopButton from '../components/AiJobStopButton'
import { resultFile } from '../aiJobResultPresentation'
import FileCell from '../components/FileCell'

const TERMINAL_STATUSES = new Set(['completed', 'failed', 'cancelled'])

// Figma 4-2R / 4-3R — AI 작업 대기. 작업(jobId)에 담긴 문서를 처리 순서대로 보여준다.
// 작업에 들어간 문서는 공간을 옮길 수 없다(서버가 막는다). 옮기려면 작업이 끝난 뒤에 한다.
export default function AiJobQueuePage() {
  const { jobId } = useParams()
  const navigate = useNavigate()
  const toast = useToast()
  const [startOpen, setStartOpen] = useState(false)
  const { data: job, isLoading, isError, error, refetch } = useAiJob(jobId)
  const startAiJob = useStartAiJob()
  const cancelAiJob = useCancelAiJob()

  // 이미 종료된 작업으로 대기 라우트에 진입하면 요약으로 보낸다(document-state.md 규칙).
  // 처리 중(processing)에는 튕기지 않는다 — 다른 관리자가 먼저 시작했거나 이 화면의 시작 요청이
  // 반영된 직후일 수 있어서다. 진행 화면 이동은 "AI 작업 시작" 버튼이 담당한다.
  useEffect(() => {
    if (job && TERMINAL_STATUSES.has(job.status)) {
      navigate(`/admin/documents/jobs/${jobId}/summary`, { replace: true })
    }
  }, [job, jobId, navigate])

  const results = [...(job?.documentResults ?? [])].sort((a, b) => a.order - b.order)

  // 표시용 필드(파일명·카테고리·공간)는 작업 응답에 없으므로 문서 상세로 채운다.
  const docById = useDocumentDetails(results.map((r) => r.documentId))

  const loaded = results.length > 0 && results.every((r) => Boolean(docById[r.documentId]))

  const columns = [
    {
      key: 'fileName',
      header: '파일',
      className: 'cell-fill py-2',
      render: (r) => <FileCell document={resultFile(r, docById[r.documentId])} />,
    },
    { key: 'category', header: '카테고리', render: (r) => docById[r.documentId]?.documentCategoryName },
    {
      key: 'space',
      header: '공간',
      render: (r) => {
        const document = docById[r.documentId]
        return document && <SpaceName scopeKey={document.scopeKey} name={document.spaceName} />
      },
    },
  ]

  if (!job && isError) {
    return (
      <LoadError
        error={error}
        onRetry={refetch}
        title="AI가 읽을 자료를 불러오지 못했습니다."
        missingTitle="없거나 볼 수 없는 작업입니다."
        backTo="/admin/documents/summaries"
        backLabel="요약 목록으로"
      />
    )
  }
  if (isLoading) {
    return (
      <div className="flex justify-center py-16">
        <Spinner />
      </div>
    )
  }

  return (
    <section>
      <SectionBar>
        <BackLink to="/admin/documents/summaries">요약 목록</BackLink>
        {/* 멈추면 작업이 끝난 것이 되어 위의 이동 규칙대로 요약 화면으로 넘어간다. */}
        <AiJobStopButton
          job={job}
          stop={(callbacks) => cancelAiJob.mutate(jobId, callbacks)}
          className="-mr-3 ml-auto"
        />
      </SectionBar>
      <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
        <div>
          <h2 className="text-xl font-bold tracking-tight text-slate-900">AI가 읽을 자료 {results.length}개</h2>
          <p className="mt-1 text-sm text-slate-600">올린 순서대로 하나씩 읽습니다.</p>
        </div>
        <Button className="h-9 font-semibold" onClick={() => setStartOpen(true)} disabled={!loaded}>
          AI 작업 시작
        </Button>
      </div>
      <DataTable columns={columns} rows={results} rowKey="documentId" tableClassName="sm:min-w-[520px]" stackOnNarrow />

      <AiJobStartDialog
        open={startOpen}
        documents={results.map((r) => docById[r.documentId]).filter(Boolean)}
        onClose={() => setStartOpen(false)}
        pending={startAiJob.isPending}
        onConfirm={() => {
          // 작업자를 깨우기만 한다. 이미 처리 중이어도 오류가 아니라 진행 화면으로 넘어간다.
          startAiJob.mutate(jobId, {
            onSuccess: () => {
              setStartOpen(false)
              navigate(`/admin/documents/jobs/${jobId}/progress`)
            },
            onError: (error) => toast.error(error?.message ?? 'AI 작업을 시작하지 못했습니다.'),
          })
        }}
      />
    </section>
  )
}

import { useState } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { ChevronRight, Loader2 } from 'lucide-react'
import { EmptyState, Pagination, useToast } from '@/components/ui'
import StateText from '@/components/ui/StateText'
import { useAiJobs, useRetryDocument } from '../queries'
import { useDocumentDetails } from '../hooks/useDocumentDetails'
import AiJobDocumentSummaryModal from '../components/AiJobDocumentSummaryModal'
import AiJobResultTable from '../components/AiJobResultTable'
import DocumentSectionTabs from '../components/DocumentSectionTabs'
import { resultFile } from '../aiJobResultPresentation'

// 끝난 작업만 요약이 있다. 진행 중인 작업은 위쪽에 따로 묶어 진행 화면으로 보낸다.
const TERMINAL_STATUSES = new Set(['completed', 'failed', 'cancelled'])
const NO_ITEMS = []

export default function AiJobSummaryListPage() {
  const navigate = useNavigate()
  const toast = useToast()
  const [page, setPage] = useState(1)
  const [selected, setSelected] = useState(null)
  // 진행 중인 작업이 있으면 짧게 다시 읽고, 모두 끝나면 멈춘다(useAiJobs).
  const { data, isLoading, error, refetch } = useAiJobs({ page, size: 20 })
  const retryMutation = useRetryDocument()

  const jobs = data?.items ?? NO_ITEMS
  const runningJobs = jobs.filter((job) => !TERMINAL_STATUSES.has(job.status))
  const finishedJobs = jobs.filter((job) => TERMINAL_STATUSES.has(job.status))
  const rows = finishedJobs.flatMap((job) => job.documentResults.map((result) => ({ job, result })))
  // 자료 상세는 한 번에 모아 요청한다. AI 작업 응답에는 공간과 크기가 없다.
  const docById = useDocumentDetails([
    ...new Set(jobs.flatMap((job) => job.documentResults.map((result) => result.documentId))),
  ])
  // 중단은 아직 시작하지 않은 자료만 멈춘다. 이미 시작한 자료는 끝까지 처리되고 위키에도 반영된다(AiJob.cancel).
  // 작업은 멈췄는데 결과가 「처리 중」인 까닭을 말로 적는다.
  const finishingCount = rows.filter(
    ({ job, result }) => job.status === 'cancelled' && !TERMINAL_STATUSES.has(result.status),
  ).length

  function retry(documentId) {
    retryMutation.mutate(documentId, {
      // 다시 하기는 새 작업을 만든다. 그 작업의 진행 화면으로 옮겨간다.
      onSuccess: (created) => {
        setSelected(null)
        if (created?.jobId) navigate(`/admin/documents/jobs/${created.jobId}/progress`)
      },
      onError: (error) => toast.error(error?.message ?? '다시 읽지 못했습니다.'),
    })
  }

  return (
    <section>
      <DocumentSectionTabs />
      {runningJobs.length > 0 && <RunningJobs jobs={runningJobs} docById={docById} />}
      {finishingCount > 0 && (
        <StateText tone="warning" className="mb-3 items-start whitespace-normal">
          중단했습니다. 이미 읽기 시작한 자료 {finishingCount}개는 마저 읽고 위키에 반영한 뒤 멈춥니다.
        </StateText>
      )}
      <AiJobResultTable
        rows={rows}
        docById={docById}
        loading={isLoading}
        error={error}
        onRetry={refetch}
        onOpen={setSelected}
        emptyState={
          <EmptyState title="끝난 AI 작업이 없습니다" description="자료를 올리면 AI가 읽은 결과가 여기에 남습니다." />
        }
      />
      <Pagination page={page} totalPages={data?.totalPages ?? 1} onChange={setPage} className="py-4" />

      <AiJobDocumentSummaryModal
        open={Boolean(selected)}
        onClose={() => setSelected(null)}
        job={selected?.job}
        result={selected?.result}
        document={selected ? docById[selected.result.documentId] : undefined}
        onRetry={retry}
        retrying={retryMutation.isPending}
      />
    </section>
  )
}

/** 아직 끝나지 않은 작업. 누르면 자료마다 어디까지 읽었는지 보여 주는 화면으로 간다. */
function RunningJobs({ jobs, docById }) {
  return (
    <section className="mb-5">
      <h2 className="mb-2 flex items-center gap-2 text-sm font-bold text-slate-900">
        <Loader2 className="size-4 animate-spin text-primary-600" /> AI가 읽는 중
      </h2>
      <ul className="divide-y divide-slate-200 border-y border-slate-200">
        {jobs.map((job) => {
          const [first, ...rest] = job.documentResults
          const done = job.documentResults.filter((result) => result.status === 'completed').length
          return (
            <li key={job.jobId}>
              <Link
                to={`/admin/documents/jobs/${job.jobId}/progress`}
                className="focus-ring flex items-center gap-4 rounded-sm py-2.5 text-sm hover:text-primary-700"
              >
                <span className="min-w-0 flex-1 truncate font-semibold">
                  {first && resultFile(first, docById[first.documentId]).originalFileName}
                  {rest.length > 0 && ` 외 ${rest.length}개`}
                </span>
                <span className="shrink-0 text-slate-600 tabular-nums">
                  {job.documentResults.length}개 중 {done}개 읽음
                </span>
                <ChevronRight className="size-4 shrink-0 text-slate-400" />
              </Link>
            </li>
          )
        })}
      </ul>
    </section>
  )
}

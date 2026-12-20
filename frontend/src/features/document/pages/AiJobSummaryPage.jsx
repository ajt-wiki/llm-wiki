import { useEffect } from 'react'
import { useNavigate, useParams } from 'react-router-dom'
import { Button, Spinner, useToast } from '@/components/ui'
import { RotateCcw } from 'lucide-react'
import LoadError from '@/components/ui/LoadError'
import StateText from '@/components/ui/StateText'
import SectionBar, { BackLink } from '@/components/layout/SectionBar'
import { dayTimeLabel } from '@/shared/lib/dateLabel'
import { failureText } from '../failureText'
import { useAiJob, useRetryDocument } from '../queries'
import { useDocumentDetails } from '../hooks/useDocumentDetails'
import { DOC_STATUS_TONE, DOC_STATUS_LABEL } from '../status'
import { affectedWikisFor, resultFile } from '../aiJobResultPresentation'
import { AffectedWikiTitle } from '../components/AffectedWikiDisplay'
import SummaryMarkdown from '../components/SummaryMarkdown'

const TERMINAL_STATUSES = new Set(['completed', 'failed', 'cancelled'])
const RETRYABLE = new Set(['failed', 'cancelled'])

// Figma 4-6R — AI 작업 요약. 종료된 작업의 문서별 결과(요약/실패 사유)를 보여주고,
// 실패·취소 문서는 재처리한다. 요구사항상 변환 전 승인 절차가 없으므로 승인/검수 UI는 두지 않는다.
export default function AiJobSummaryPage() {
  const { jobId } = useParams()
  const navigate = useNavigate()
  const toast = useToast()
  const { data: job, isLoading, isError, error, refetch } = useAiJob(jobId)
  const retryMutation = useRetryDocument()

  // 아직 종료되지 않은 작업이면 진행 화면으로 돌려보낸다(document-state.md 규칙).
  useEffect(() => {
    if (job && !TERMINAL_STATUSES.has(job.status)) {
      navigate(`/admin/documents/jobs/${jobId}/progress`, { replace: true })
    }
  }, [job, jobId, navigate])

  const results = [...(job?.documentResults ?? [])].sort((a, b) => a.order - b.order)
  const docById = useDocumentDetails(results.map((r) => r.documentId))

  function handleRetry(documentId) {
    retryMutation.mutate(documentId, {
      // 재처리는 새 작업을 생성하므로 그 작업의 진행 화면으로 이동한다.
      onSuccess: (data) => {
        if (data?.jobId) navigate(`/admin/documents/jobs/${data.jobId}/progress`)
      },
      onError: (error) => toast.error(error?.message ?? '다시 읽지 못했습니다.'),
    })
  }

  if (!job && isError) {
    return (
      <LoadError
        error={error}
        onRetry={refetch}
        title="요약을 불러오지 못했습니다."
        missingTitle="없거나 볼 수 없는 작업입니다."
        backTo="/admin/documents/summaries"
        backLabel="요약 목록으로"
      />
    )
  }
  if (isLoading || !job) {
    return (
      <div className="flex justify-center py-16">
        <Spinner />
      </div>
    )
  }

  const completed = results.filter((r) => r.status === 'completed').length
  const failed = results.filter((r) => r.status === 'failed').length
  const cancelled = results.filter((r) => r.status === 'cancelled').length

  return (
    <section>
      <SectionBar>
        <BackLink to="/admin/documents/summaries">요약 목록</BackLink>
      </SectionBar>
      <div className="max-w-3xl">
        <h2 className="text-xl font-bold tracking-tight text-slate-900">
          {results.length}개 중 {completed}개를 위키에 반영했습니다
        </h2>
        <p className="mt-1 text-sm text-slate-600">
          {dayTimeLabel(job.createdAt)}에 시작한 작업
          {failed > 0 && <span className="ml-3 font-semibold text-rose-700">실패 {failed}개</span>}
          {cancelled > 0 && <span className="ml-3">취소 {cancelled}개</span>}
        </p>

        <ul className="mt-5 divide-y divide-slate-200 border-t border-slate-200">
          {results.map((r) => {
            const doc = docById[r.documentId]
            const wikis = affectedWikisFor(r, doc)
            return (
              <li key={r.documentId} className="py-5">
                <div className="flex items-start justify-between gap-4">
                  <h3 className="min-w-0 text-[0.9375rem] font-bold break-words text-slate-900">
                    {resultFile(r, doc).originalFileName}
                  </h3>
                  <div className="flex shrink-0 items-center gap-3">
                    <StateText tone={DOC_STATUS_TONE[r.status]}>{DOC_STATUS_LABEL[r.status] ?? r.status}</StateText>
                    {RETRYABLE.has(r.status) && (
                      <Button
                        size="sm"
                        variant="outline"
                        loading={retryMutation.isPending && retryMutation.variables === r.documentId}
                        onClick={() => handleRetry(r.documentId)}
                      >
                        <RotateCcw className="size-4" /> 다시 읽기
                      </Button>
                    )}
                  </div>
                </div>
                {/* 요약은 표·목록이 섞인 마크다운이다. 원문 그대로 두면 표 기호가 그대로 보인다. */}
                {r.summary && (
                  <div className="mt-2">
                    <SummaryMarkdown markdown={r.summary} />
                  </div>
                )}
                {r.status === 'failed' && r.failureReason && (
                  <p className="mt-2 text-sm leading-6 text-rose-700">{failureText(r.failureReason)}</p>
                )}
                {wikis.length > 0 && (
                  <p className="mt-3 flex flex-wrap items-center gap-x-4 gap-y-1 text-sm">
                    <span className="text-slate-600">바뀐 위키</span>
                    {wikis.map((wiki) => (
                      <AffectedWikiTitle key={wiki.wikiId} wiki={wiki} />
                    ))}
                  </p>
                )}
              </li>
            )
          })}
        </ul>
      </div>
    </section>
  )
}

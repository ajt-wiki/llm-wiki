import { RotateCcw } from 'lucide-react'
import { Button, Modal } from '@/components/ui'
import StateText from '@/components/ui/StateText'
import { dayTimeLabel } from '@/shared/lib/dateLabel'
import { failureDetail, failureText } from '../failureText'
import { affectedWikisFor, resultFile } from '../aiJobResultPresentation'
import { DOC_STATUS_LABEL, DOC_STATUS_TONE, FAILURE_STAGE_LABEL } from '../status'
import { AffectedWikiTitle } from './AffectedWikiDisplay'
import SummaryMarkdown from './SummaryMarkdown'

const RETRYABLE = new Set(['failed', 'cancelled'])

// 작업의 시작~종료 간격. 백엔드는 두 시각만 주고 소요 시간은 주지 않는다.
function formatDuration(startedAt, finishedAt) {
  if (!startedAt || !finishedAt) return null
  const seconds = Math.round((new Date(finishedAt) - new Date(startedAt)) / 1000)
  if (!Number.isFinite(seconds) || seconds < 0) return null
  if (seconds < 60) return `${seconds}초`
  const minutes = Math.floor(seconds / 60)
  const rest = seconds % 60
  return rest === 0 ? `${minutes}분` : `${minutes}분 ${rest}초`
}

/**
 * 자료 하나의 작업 결과(S15P11B106-192·193). 잘 끝났으면 무엇이 바뀌었는지와 바뀐 위키를,
 * 아니면 왜 안 됐는지를 보여 준다. 요약은 작업마다 따로 남으므로 job과 result를 함께 받는다.
 */
export default function AiJobDocumentSummaryModal({ open, onClose, job, result, document, onRetry, retrying }) {
  if (!result) return null

  const succeeded = result.status === 'completed'
  const duration = formatDuration(job?.startedAt, job?.finishedAt)
  const workedAt = dayTimeLabel(job?.createdAt)
  const wikis = affectedWikisFor(result, document)

  return (
    <Modal
      open={open}
      onClose={onClose}
      size="xl"
      title={resultFile(result, document).originalFileName}
      footer={
        <>
          <Button variant="outline" onClick={onClose}>
            닫기
          </Button>
          {RETRYABLE.has(result.status) && onRetry && (
            <Button loading={retrying} onClick={() => onRetry(result.documentId)}>
              <RotateCcw className="size-4" /> 다시 읽기
            </Button>
          )}
        </>
      }
    >
      <p className="-mt-2 flex flex-wrap items-center gap-x-4 gap-y-1 text-sm text-slate-600">
        <StateText tone={DOC_STATUS_TONE[result.status]}>{DOC_STATUS_LABEL[result.status] ?? result.status}</StateText>
        {workedAt && <span>{workedAt}</span>}
        {duration && <span>{duration} 걸림</span>}
      </p>

      {succeeded ? (
        <>
          <div className="mt-5">
            {/* 요약은 표·목록·링크가 섞인 마크다운으로 온다. 원문 그대로 두면 표 기호가 그대로 보인다. */}
            {result.summary ? (
              <SummaryMarkdown markdown={result.summary} />
            ) : (
              <p className="text-sm leading-7 text-slate-700">이 작업에 기록된 요약이 없습니다.</p>
            )}
          </div>
          {wikis.length > 0 && (
            <div className="mt-5 border-t border-slate-200 pt-4">
              <h3 className="text-sm font-bold text-slate-900">바뀐 위키</h3>
              <ul className="mt-2 space-y-1.5 text-sm">
                {wikis.map((wiki) => (
                  <li key={wiki.wikiId ?? wiki.title} className="flex min-w-0">
                    <AffectedWikiTitle wiki={wiki} />
                  </li>
                ))}
              </ul>
            </div>
          )}
        </>
      ) : (
        <div className="mt-5 text-sm leading-7">
          <p className="text-slate-900">{failureText(result.failureReason)}</p>
          {/* currentStage 를 쓰지 않는다 — 문서 상태에서 역산한 값이라 어디서 죽었든
              parsing 으로 온다. 실패 지점을 아는 것은 failureStage 뿐이고, 그마저
              없으면 아는 척하지 않고 줄을 지운다. */}
          {result.failureStage && (
            <p className="text-slate-600">
              멈춘 곳: {FAILURE_STAGE_LABEL[result.failureStage] ?? result.failureStage}
            </p>
          )}
          {failureDetail(result.failureReason) && (
            <details className="mt-3 text-slate-600">
              <summary className="focus-ring w-max cursor-pointer rounded-sm">서버를 관리하는 사람에게 보여 줄 내용</summary>
              <p className="mt-1 text-xs leading-5 break-all">{failureDetail(result.failureReason)}</p>
            </details>
          )}
        </div>
      )}
    </Modal>
  )
}

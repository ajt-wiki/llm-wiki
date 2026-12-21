import { Button, Modal } from '@/components/ui'
import LoadError from '@/components/ui/LoadError'
import ProgressBar from '@/components/ui/ProgressBar'
import StepList from '@/components/ui/StepList'
import { useAiJobsPolling } from '../hooks/useAiJobPolling'
import { buildAiJobProgress, documentStagesFor } from '../aiJobProgress'

// GET /ai-jobs/:jobId 를 다시 읽어 실제 진행 단계를 보여 준다.
// 공간이 섞여 있으면 작업이 여러 개로 나뉘므로 jobIds 여러 개를 한 창에 합쳐 보여 준다.
export default function AiJobProgressDialog({ open, jobIds, jobRefs = [], documentCount = 0, onBackground, onDone }) {
  // 닫혀 있는 동안에는 폴링하지 않는다.
  const { jobs, documentResults, progress, isFinished, error, refetch } = useAiJobsPolling(open ? jobIds : [])
  const { current, groups } = buildAiJobProgress(jobs, jobRefs)
  const total = documentResults.length || documentCount
  const percent = total ? Math.round((progress.completed / total) * 100) : 0

  return (
    <Modal
      open={open}
      onClose={isFinished ? onDone : onBackground}
      closeOnOverlay={false}
      size="md"
      title={isFinished ? 'AI가 자료를 다 읽었습니다' : 'AI가 자료를 읽고 있습니다'}
      description={isFinished ? undefined : '창을 닫아도 계속 읽고, 끝나면 알려 드립니다.'}
      footer={
        isFinished ? (
          <Button onClick={onDone}>결과 보기</Button>
        ) : (
          <Button variant="outline" onClick={onBackground}>
            닫기
          </Button>
        )
      }
    >
      <p className="flex justify-between text-sm text-slate-600 tabular-nums">
        <span>
          {total}개 중 {progress.completed}개 읽음
        </span>
        {progress.failed > 0 && <span className="font-semibold text-rose-700">{progress.failed}개 실패</span>}
      </p>
      <ProgressBar percent={percent} label="읽은 자료" className="mt-2" />
      {error && <LoadError compact error={error} onRetry={refetch} title="진행 상황을 불러오지 못했습니다." className="mt-3" />}

      {current && (
        <div className="mt-5">
          <p className="truncate text-sm font-bold text-slate-900">{current.originalFileName ?? '이름 없는 자료'}</p>
          <p className="text-xs text-slate-600">{current.scopeLabel}</p>
          <StepList steps={documentStagesFor(current)} className="mt-2" />
        </div>
      )}

      {groups.length > 1 && (
        <section className="mt-5">
          <h3 className="text-sm font-bold text-slate-900">공간별</h3>
          <ul className="mt-2 space-y-1.5 text-sm">
            {groups.map((group) => (
              <li key={group.jobId} className="flex justify-between gap-3">
                <span className="truncate">{group.label}</span>
                <span className={group.failed ? 'shrink-0 text-rose-700 tabular-nums' : 'shrink-0 text-slate-600 tabular-nums'}>
                  {group.total}개 중 {group.completed}개
                  {group.failed > 0 && `, ${group.failed}개 실패`}
                </span>
              </li>
            ))}
          </ul>
        </section>
      )}
    </Modal>
  )
}

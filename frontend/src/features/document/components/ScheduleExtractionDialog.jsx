import { RotateCcw } from 'lucide-react'
import { Button, Modal, Spinner } from '@/components/ui'
import { extractionMessage } from '../scheduleExtraction'

const NO_RESULT = { found: 0, failed: [] }

/**
 * 일정 파일을 읽는 동안과 읽은 결과를 보여 주는 창(S15P11B106-287).
 *
 * 위키 작업과 달리 얼마나 했는지 그리지 않는다. `POST /schedule-sources`는 읽기부터 추출까지 한 요청에서
 * 끝내므로 중간 상태를 물어볼 곳이 없다. 무엇을 읽는지와 어디서 결과를 볼지만 알린다.
 * 다른 화면으로 가도 셸(AiJobQueueProvider)이 상태를 들고 있어 일정 관리에서 이어 본다.
 *
 * files: 읽고 있는 파일, result: { found: 찾은 파일 수, failed: [{ document, reason }] }
 */
export default function ScheduleExtractionDialog({ open, files = [], result = NO_RESULT, onClose, onOpenSchedules, onRetry }) {
  const running = files.length > 0
  const failed = running ? [] : result.failed
  const { title, description } = extractionMessage({
    running: files.length,
    found: result.found,
    failed: failed.length,
  })
  const canOpen = running || result.found > 0 || failed.length === 0

  return (
    <Modal
      open={open}
      onClose={onClose}
      size="md"
      title={title}
      description={description}
      footer={
        <>
          <Button variant="outline" onClick={onClose}>
            닫기
          </Button>
          {failed.length > 0 && (
            <Button variant={canOpen ? 'outline' : 'primary'} onClick={() => onRetry(failed.map((item) => item.document))}>
              <RotateCcw className="size-4" /> 다시 찾기
            </Button>
          )}
          {canOpen && <Button onClick={onOpenSchedules}>일정 관리로 가기</Button>}
        </>
      }
    >
      {(running || failed.length > 0) && (
        <ul className="divide-y divide-slate-200 border-y border-slate-200">
          {files.map((file) => (
            <li key={file.documentId} className="flex items-center gap-3 py-2.5 text-sm">
              <span className="min-w-0 flex-1 truncate font-semibold text-slate-900">{file.originalFileName}</span>
              <Spinner size="sm" />
            </li>
          ))}
          {failed.map(({ document, reason }) => (
            <li key={document.documentId} className="py-2.5 text-sm">
              <p className="truncate font-semibold text-slate-900" title={document.originalFileName}>
                {document.originalFileName}
              </p>
              <p className="mt-0.5 text-rose-700">{reason}</p>
            </li>
          ))}
        </ul>
      )}
    </Modal>
  )
}

import { Button, Modal, Spinner } from '@/components/ui'

/**
 * 일정 파일을 읽는 동안 띄우는 창(S15P11B106-287).
 *
 * 위키 작업과 달리 얼마나 했는지 그리지 않는다. `POST /schedule-sources`는 읽기부터 추출까지 한 요청에서
 * 끝내므로 중간 상태를 물어볼 곳이 없다. 무엇을 읽는지와 어디서 결과를 볼지만 알린다.
 * 다른 화면으로 가도 셸(AiJobQueueProvider)이 상태를 들고 있어 일정 관리에서 이어 본다.
 */
export default function ScheduleExtractionDialog({ open, files = [], onClose, onOpenSchedules }) {
  const done = files.length === 0

  return (
    <Modal
      open={open}
      onClose={onClose}
      size="md"
      title={done ? '일정을 다 찾았습니다' : '파일에서 일정을 찾고 있습니다'}
      description={
        done
          ? '찾은 일정은 일정 관리의 승인 대기에 있습니다. 승인하면 달력에 보입니다.'
          : '몇 분 걸릴 수 있습니다. 다른 화면으로 가도 되지만, 새로고침하거나 탭을 닫으면 멈춥니다.'
      }
      footer={
        <>
          <Button variant="outline" onClick={onClose}>
            닫기
          </Button>
          <Button onClick={onOpenSchedules}>일정 관리로 가기</Button>
        </>
      }
    >
      {!done && (
        <ul className="divide-y divide-slate-200 border-y border-slate-200">
          {files.map((file) => (
            <li key={file.documentId} className="flex items-center gap-3 py-2.5 text-sm">
              <span className="min-w-0 flex-1 truncate font-semibold text-slate-900">{file.originalFileName}</span>
              <Spinner size="sm" />
            </li>
          ))}
        </ul>
      )}
    </Modal>
  )
}

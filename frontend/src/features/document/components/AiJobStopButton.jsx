import { useState } from 'react'
import { Button, ConfirmDialog, useToast } from '@/components/ui'

// 서버(AiJobCancelService)가 멈출 수 있게 하는 작업 상태. 끝났거나 이미 멈춘 작업에는 단추를 보이지 않는다.
const STOPPABLE = new Set(['waiting', 'processing'])

/**
 * AI가 읽을 차례를 기다리거나 읽고 있는 작업을 멈추는 단추. 누르면 먼저 묻는다.
 * 아직 읽지 않은 자료만 멈추고, 지금 읽고 있는 자료는 마저 읽어 위키에 반영한다(AiJob.cancel).
 *
 * stop({ onSuccess, onError }): POST /ai-jobs/{jobId}/cancel 을 보내는 함수
 */
export default function AiJobStopButton({ job, stop, className }) {
  const toast = useToast()
  const [open, setOpen] = useState(false)
  if (!STOPPABLE.has(job?.status)) return null

  return (
    <>
      <Button size="sm" variant="ghost" className={className} onClick={() => setOpen(true)}>
        멈추기
      </Button>
      <ConfirmDialog
        open={open}
        onClose={() => setOpen(false)}
        onConfirm={() => {
          stop({
            onSuccess: () => toast.success('멈췄습니다. 지금 읽고 있는 자료는 마저 읽고 끝납니다.'),
            onError: (error) => toast.error(error?.message ?? '멈추지 못했습니다.'),
          })
          setOpen(false)
        }}
        title="AI가 읽는 것을 멈출까요?"
        confirmLabel="멈추기"
        tone="danger"
      >
        <p className="text-sm text-slate-600">
          아직 읽지 않은 자료만 멈춥니다. 지금 읽고 있는 자료는 마저 읽고 위키에 반영합니다.
        </p>
      </ConfirmDialog>
    </>
  )
}

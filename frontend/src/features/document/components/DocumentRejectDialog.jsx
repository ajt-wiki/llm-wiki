import { useState } from 'react'
import { Button, Modal, Textarea } from '@/components/ui'

// 반려. 이유는 올린 사람에게 그대로 보인다.
export default function DocumentRejectDialog({ document, pending, onClose, onReject }) {
  const [reason, setReason] = useState('')

  return (
    <Modal
      open
      onClose={pending ? undefined : onClose}
      title="이 자료를 반려할까요?"
      description={`${document.uploadedBy?.name ?? '올린 사람'} 님이 이유를 보고 고쳐서 다시 올릴 수 있습니다.`}
      footer={
        <>
          <Button variant="outline" onClick={onClose} disabled={pending}>
            취소
          </Button>
          <Button variant="danger" loading={pending} disabled={!reason.trim()} onClick={() => onReject(reason.trim())}>
            반려
          </Button>
        </>
      }
    >
      <Textarea
        label="반려 이유"
        required
        rows={4}
        maxLength={500}
        value={reason}
        onChange={(event) => setReason(event.target.value)}
        placeholder="예: 작년 규정입니다. 올해 개정본으로 올려 주세요."
      />
    </Modal>
  )
}

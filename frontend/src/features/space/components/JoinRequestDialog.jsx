import { useState } from 'react'
import { Button, Input, Modal } from '@/components/ui'

export const REASON_MAX_LENGTH = 200

// 들어가기 요청. 관리자에게 보여 줄 이유는 적지 않아도 된다.
export default function JoinRequestDialog({ space, pending, onClose, onConfirm }) {
  const [reason, setReason] = useState('')

  return (
    <Modal
      open
      onClose={pending ? undefined : onClose}
      title={`${space.name}에 들어가기 요청`}
      description="관리자가 승인하거나 거절하면 이 화면에 알려 드립니다."
      onSubmit={() => !pending && onConfirm(reason.trim())}
      footer={
        <>
          <Button variant="outline" onClick={onClose} disabled={pending}>
            취소
          </Button>
          <Button type="submit" loading={pending}>
            요청하기
          </Button>
        </>
      }
    >
      <Input
        label="관리자에게 남길 말 (적지 않아도 됩니다)"
        maxLength={REASON_MAX_LENGTH}
        value={reason}
        onChange={(event) => setReason(event.target.value)}
        placeholder="예: 견적서를 같이 봐야 합니다."
      />
    </Modal>
  )
}

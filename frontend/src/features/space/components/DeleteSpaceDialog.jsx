import { useState } from 'react'
import { Button, Input, Modal } from '@/components/ui'

// 자료와 위키까지 함께 사라지고 되돌릴 수 없다. 이름을 그대로 적어야 지울 수 있다.
export default function DeleteSpaceDialog({ space, pending, onClose, onConfirm }) {
  const [typed, setTyped] = useState('')
  return (
    <Modal
      open
      onClose={pending ? undefined : onClose}
      title={`「${space.name}」 공간을 지울까요?`}
      onSubmit={() => typed === space.name && !pending && onConfirm()}
      footer={
        <>
          <Button variant="outline" onClick={onClose} disabled={pending}>
            취소
          </Button>
          <Button variant="danger" loading={pending} disabled={typed !== space.name} type="submit">
            지우기
          </Button>
        </>
      }
    >
      <div className="space-y-4">
        <p className="text-sm leading-6 text-slate-600">
          이 공간의 원본 자료와 지난 버전, 위키가 모두 지워지고 되돌릴 수 없습니다. 이 공간에만 공개한 일정도 함께
          지워집니다.
        </p>
        <Input
          label={`계속하려면 공간 이름 「${space.name}」을 적어 주세요`}
          value={typed}
          onChange={(event) => setTyped(event.target.value)}
        />
      </div>
    </Modal>
  )
}

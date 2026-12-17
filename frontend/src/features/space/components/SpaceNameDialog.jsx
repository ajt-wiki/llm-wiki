import { useState } from 'react'
import { Button, Input, Modal } from '@/components/ui'

// 공간 만들기와 이름 바꾸기.
export default function SpaceNameDialog({ title, initialName = '', confirmLabel, pending, onClose, onConfirm }) {
  const [name, setName] = useState(initialName)
  const trimmed = name.trim()
  const canSave = Boolean(trimmed) && trimmed !== initialName && !pending

  return (
    <Modal
      open
      onClose={pending ? undefined : onClose}
      title={title}
      onSubmit={() => canSave && onConfirm(trimmed)}
      footer={
        <>
          <Button variant="outline" onClick={onClose} disabled={pending}>
            취소
          </Button>
          <Button type="submit" loading={pending} disabled={!canSave}>
            {confirmLabel}
          </Button>
        </>
      }
    >
      <Input
        label="공간 이름"
        required
        maxLength={50}
        value={name}
        onChange={(event) => setName(event.target.value)}
        placeholder="예: 인사팀, 신제품 준비"
      />
    </Modal>
  )
}

import { Button, Modal } from '@/components/ui'
import FileCell from './FileCell'

// AI 작업 시작 확인. 파일은 이미 서버에 있으므로 여기서 보내는 것은 없다(S15P11B106-276).
export default function AiJobStartDialog({ open, onClose, onConfirm, documents = [], pending = false }) {
  return (
    <Modal
      open={open}
      onClose={pending ? undefined : onClose}
      closeOnOverlay={!pending}
      size="lg"
      title={`파일 ${documents.length}개를 AI가 읽게 할까요?`}
      description="읽은 내용으로 위키와 일정을 만듭니다. 고른 공간에 들어가 있는 사람에게 보입니다."
      footer={
        <>
          <Button variant="outline" onClick={onClose} disabled={pending}>
            취소
          </Button>
          <Button onClick={onConfirm} loading={pending}>
            AI 작업 시작
          </Button>
        </>
      }
    >
      <ul className="divide-y divide-slate-200 border-y border-slate-200">
        {documents.map((doc) => (
          <li key={doc.documentId} className="py-2">
            <FileCell
              document={doc}
              detail={
                doc.uploadKind === 'schedule'
                  ? '일정 파일'
                  : [doc.spaceName, doc.documentCategoryName].filter(Boolean).join(', ')
              }
            />
          </li>
        ))}
      </ul>
    </Modal>
  )
}

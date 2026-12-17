import { Pencil } from 'lucide-react'
import { Modal, Button } from '@/components/ui'
import FactList from '@/components/ui/FactList'
import { audienceLabel, whenLabel } from '@/features/schedule/scheduleView'
import { SCHEDULE_VISIBILITY } from '@/shared/constants/enums'

// 일정을 읽는 창. 내 일정만 여기서 고치러 간다.
export default function ScheduleDetailModal({ open, onClose, event, spaces, onEdit }) {
  if (!event) return null
  const editable = Boolean(onEdit) && event.visibilityType === SCHEDULE_VISIBILITY.PERSONAL

  return (
    <Modal
      open={open}
      onClose={onClose}
      title={event.title}
      size="md"
      footer={
        <>
          <Button variant="outline" onClick={onClose}>
            닫기
          </Button>
          {editable && (
            <Button onClick={() => onEdit(event)}>
              <Pencil className="size-4" /> 고치기
            </Button>
          )}
        </>
      }
    >
      <FactList
        labelClassName="w-20"
        items={[
          ['언제', whenLabel(event)],
          ['어디서', event.location || undefined],
          ['누구에게', audienceLabel(event, spaces)],
        ]}
      />
      {event.content && (
        <p className="mt-4 text-sm leading-6 whitespace-pre-line text-slate-900">{event.content}</p>
      )}
    </Modal>
  )
}

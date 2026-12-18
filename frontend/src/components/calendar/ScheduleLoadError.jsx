import { RotateCw } from 'lucide-react'
import { Button, EmptyState } from '@/components/ui'

export default function ScheduleLoadError({ onRetry, retrying }) {
  return (
    <EmptyState
      title="일정을 불러오지 못했습니다"
      description="잠시 뒤에 다시 시도해 주세요."
      action={
        <Button variant="outline" onClick={onRetry} loading={retrying}>
          <RotateCw className="size-4" /> 다시 시도
        </Button>
      }
    />
  )
}

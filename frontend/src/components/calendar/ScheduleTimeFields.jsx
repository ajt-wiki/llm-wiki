import { useRef } from 'react'
import { Input } from '@/components/ui'
import { endFollowing } from '@/features/schedule/scheduleTime'

// 일정의 시작과 종료. 좁은 화면에서는 위아래로 놓아 분까지 다 보이게 한다.
export default function ScheduleTimeFields({ register, getValues, setValue, errors }) {
  const startRef = useRef('')
  return (
    <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
      <Input
        label="시작"
        required
        type="datetime-local"
        error={errors.startAt?.message}
        onFocus={() => {
          startRef.current = getValues('startAt')
        }}
        {...register('startAt', {
          onChange: (event) => {
            const start = event.target.value
            const end = endFollowing({ previousStart: startRef.current, start, end: getValues('endAt') })
            setValue('endAt', end, { shouldDirty: true })
            if (start) startRef.current = start
          },
        })}
      />
      <Input label="종료" required type="datetime-local" error={errors.endAt?.message} {...register('endAt')} />
    </div>
  )
}

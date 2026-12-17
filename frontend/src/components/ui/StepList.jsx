import { Check, Circle, Loader2 } from 'lucide-react'
import { cn } from '@/shared/lib/cn'

const STEP = {
  completed: { icon: Check, word: '끝남', className: 'text-emerald-700' },
  processing: { icon: Loader2, word: '하는 중', className: 'text-primary-700' },
  waiting: { icon: Circle, word: '기다림', className: 'text-slate-500' },
}

/** 차례대로 진행하는 일. steps=[{ label, status: 'completed' | 'processing' | 'waiting' }] */
export default function StepList({ steps, className }) {
  return (
    <ol className={cn('divide-y divide-slate-200 border-y border-slate-200', className)}>
      {steps.map(({ label, status }) => {
        const { icon: Icon, word, className: tone } = STEP[status]
        return (
          <li key={label} className={cn('flex items-center gap-2.5 py-2.5 text-sm', tone)}>
            <Icon className={cn('size-4 shrink-0', status === 'processing' && 'animate-spin')} />
            <span className={cn('flex-1', status === 'waiting' ? 'text-slate-500' : 'font-semibold text-slate-900')}>
              {label}
            </span>
            <span className="text-[0.8125rem] font-semibold">{word}</span>
          </li>
        )
      })}
    </ol>
  )
}

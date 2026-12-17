import { cn } from '@/shared/lib/cn'

/** 얼마나 했는지 보이는 얇은 막대. percent 는 0~100. */
export default function ProgressBar({ percent, label, className }) {
  return (
    <div
      role="progressbar"
      aria-valuenow={percent}
      aria-valuemin={0}
      aria-valuemax={100}
      aria-label={label}
      className={cn('h-1.5 w-full overflow-hidden rounded-full bg-slate-200', className)}
    >
      <div className="h-full rounded-full bg-primary-600 transition-[width]" style={{ width: `${percent}%` }} />
    </div>
  )
}

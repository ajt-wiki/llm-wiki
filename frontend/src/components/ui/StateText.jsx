import { Check, CircleAlert, CircleMinus, Clock, History } from 'lucide-react'
import { cn } from '@/shared/lib/cn'

const STYLE = {
  success: { icon: Check, className: 'text-emerald-700' },
  info: { icon: History, className: 'text-slate-700' },
  warning: { icon: Clock, className: 'text-amber-700' },
  danger: { icon: CircleAlert, className: 'text-rose-700' },
  neutral: { icon: CircleMinus, className: 'text-slate-500' },
}

/** 목록의 상태. 색만으로 구분하지 않게 아이콘과 글자를 함께 둔다. */
export default function StateText({ tone = 'neutral', icon, title, className, children }) {
  const style = STYLE[tone] ?? STYLE.neutral
  const Icon = icon ?? style.icon
  return (
    <span
      title={title}
      className={cn(
        'flex w-fit items-center gap-1.5 text-[0.8125rem] font-semibold whitespace-nowrap',
        style.className,
        className,
      )}
    >
      <Icon className="size-4 shrink-0" />
      {children}
    </span>
  )
}

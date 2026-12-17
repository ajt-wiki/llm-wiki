import { cn } from '@/shared/lib/cn'

// 빈 목록/결과 없음 안내. 표나 목록 안에 놓이므로 따로 테두리를 두르지 않는다.
export default function EmptyState({
  icon: Icon,
  title = '표시할 내용이 없습니다',
  description,
  action,
  className,
}) {
  return (
    <div
      className={cn(
        'flex flex-col items-center justify-center gap-3 px-6 py-12 text-center',
        className,
      )}
    >
      {Icon && <Icon className="size-6 text-slate-400" />}
      <div className="space-y-1">
        <p className="text-[0.9375rem] font-semibold text-slate-900">{title}</p>
        {description && <p className="text-sm text-slate-500">{description}</p>}
      </div>
      {action}
    </div>
  )
}

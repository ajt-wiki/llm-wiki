import { cn } from '@/shared/lib/cn'

/** 이름과 값을 나란히 적는 목록. items=[[이름, 값]]. 값이 없으면 「없음」으로 적는다. */
export default function FactList({ items, className, labelClassName = 'w-28' }) {
  return (
    <dl className={cn('divide-y divide-slate-200 border-y border-slate-200 text-sm', className)}>
      {items.map(([label, value]) => (
        <div key={label} className="flex gap-4 py-2.5">
          <dt className={cn('shrink-0 text-slate-600', labelClassName)}>{label}</dt>
          <dd className="min-w-0 flex-1 font-medium break-words text-slate-900">
            {value ?? <span className="font-normal text-slate-500">없음</span>}
          </dd>
        </div>
      ))}
    </dl>
  )
}

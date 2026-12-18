import { cn } from '@/shared/lib/cn'
import { spaceColor } from '@/shared/lib/spaceColor'

/** 서류철의 색인 탭 조각. 공간 이름 바로 앞에만 쓴다. */
export function SpaceTab({ scopeKey, className }) {
  return (
    <span
      aria-hidden="true"
      className={cn('inline-block h-3.5 w-[9px] shrink-0 rounded-l-[2px]', className)}
      style={{ backgroundColor: spaceColor(scopeKey) }}
    />
  )
}

export default function SpaceName({ scopeKey, name, className }) {
  return (
    <span className={cn('inline-flex max-w-full min-w-0 items-center gap-2', className)}>
      <SpaceTab scopeKey={scopeKey} />
      <span className="truncate" title={name}>
        {name}
      </span>
    </span>
  )
}

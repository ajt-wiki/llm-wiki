import { Link } from 'react-router-dom'
import { ChevronRight } from 'lucide-react'
import StateText from '@/components/ui/StateText'

/**
 * 승인을 기다리는 자료가 있는데 관리자가 남지 않게 되어 막혔을 때(SPACE_MANAGER_REQUIRED) 보여 준다.
 * spaces = 서버가 알려 준 공간들 [{ scopeKey, name, pendingCount }]. 누르면 그 공간에서 관리자를 정한다.
 */
export default function SpacesNeedingManager({ spaces, className }) {
  if (!spaces?.length) return null
  return (
    <div role="alert" className={className}>
      <StateText tone="warning" className="mb-2 items-start whitespace-normal">
        아래 공간에 다른 관리자를 정한 뒤 다시 저장해 주세요.
      </StateText>
      <ul className="divide-y divide-slate-200 border-y border-slate-200">
        {spaces.map((space) => (
          <li key={space.scopeKey}>
            <Link
              to={`/spaces/${space.scopeKey}`}
              className="focus-ring flex items-center gap-4 rounded-sm py-2.5 text-sm hover:text-primary-700"
            >
              <span className="min-w-0 flex-1 truncate font-semibold">{space.name}</span>
              <span className="shrink-0 text-slate-600 tabular-nums">승인 대기 {space.pendingCount}건</span>
              <ChevronRight className="size-4 shrink-0 text-slate-400" />
            </Link>
          </li>
        ))}
      </ul>
    </div>
  )
}

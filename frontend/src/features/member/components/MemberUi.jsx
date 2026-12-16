import { UserRound } from 'lucide-react'
import Badge from '@/components/ui/Badge'
import Card from '@/components/ui/Card'
import {
  ACCOUNT_STATUS,
  ACCOUNT_STATUS_LABELS,
  ROLE_LABELS,
  ROLES,
  SIGNUP_STATUS,
  SIGNUP_STATUS_LABELS,
  SPACE_ROLES,
} from '@/shared/constants/enums'
import { cn } from '@/shared/lib/cn'

const AVATAR_COLORS = [
  'bg-blue-100 text-blue-700',
  'bg-rose-100 text-rose-700',
  'bg-emerald-100 text-emerald-700',
  'bg-amber-100 text-amber-700',
  'bg-violet-100 text-violet-700',
  'bg-cyan-100 text-cyan-700',
]

export function EmployeeAvatar({ employee, large = false }) {
  const seed = Number(employee?.userId ?? 0)
  return (
    <span
      className={cn(
        'inline-flex shrink-0 items-center justify-center rounded-xl font-bold',
        AVATAR_COLORS[seed % AVATAR_COLORS.length],
        large ? 'size-14 text-xl' : 'size-8 text-sm',
      )}
    >
      {employee?.name?.slice(0, 1) ?? <UserRound className="size-4" />}
    </span>
  )
}

export function RoleBadge({ role }) {
  return <Badge tone={role === ROLES.SUPER_ADMIN ? 'primary' : 'neutral'}>{ROLE_LABELS[role] ?? role}</Badge>
}

// 들어가 있는 공간. 관리하는 공간은 색으로 구분한다.
export function SpaceBadges({ spaces = [] }) {
  if (spaces.length === 0) return <span className="text-slate-400">없음</span>
  return (
    <span className="flex flex-wrap gap-1">
      {spaces.map((space) => {
        const manages = space.role === SPACE_ROLES.MANAGER
        return (
          <Badge key={space.scopeKey} tone={manages ? 'primary' : 'neutral'}>
            {space.name}
            {manages && ' 관리자'}
          </Badge>
        )
      })}
    </span>
  )
}

export function AccountBadge({ status }) {
  return (
    <Badge tone={status === ACCOUNT_STATUS.ACTIVE ? 'success' : 'neutral'}>
      {ACCOUNT_STATUS_LABELS[status] ?? status}
    </Badge>
  )
}

export function SignupBadge({ status }) {
  const tone = {
    [SIGNUP_STATUS.PENDING]: 'warning',
    [SIGNUP_STATUS.APPROVED]: 'success',
    [SIGNUP_STATUS.REJECTED]: 'neutral',
  }[status]
  return <Badge tone={tone}>{SIGNUP_STATUS_LABELS[status] ?? status}</Badge>
}

// onClick을 주면 카드가 필터 버튼처럼 동작한다. active면 선택 상태로 강조한다.
export function StatCard({ label, value, suffix = '명', tone = 'primary', caption, onClick, active = false }) {
  const toneClass = {
    primary: 'bg-primary-50 text-primary-600',
    blue: 'bg-blue-50 text-blue-600',
    amber: 'bg-amber-50 text-amber-600',
    slate: 'bg-slate-100 text-slate-500',
  }[tone]
  const clickable = typeof onClick === 'function'
  return (
    <Card
      className={cn(
        'p-5 text-left transition',
        clickable && 'cursor-pointer hover:border-primary-300 hover:shadow-md',
        active &&
          'scale-[1.03] border-primary-500 bg-primary-50 shadow-xl ring-2 ring-primary-500 ring-offset-2 ring-offset-white',
      )}
      {...(clickable
        ? {
            onClick,
            onKeyDown: (event) => {
              if (event.key === 'Enter' || event.key === ' ') {
                event.preventDefault()
                onClick()
              }
            },
            role: 'button',
            tabIndex: 0,
            'aria-pressed': active,
          }
        : {})}
    >
      <div
        className={cn(
          'mb-4 flex size-9 items-center justify-center rounded-xl',
          active ? 'bg-primary-600 text-white' : toneClass,
        )}
      >
        <span className="size-3 rounded bg-current" />
      </div>
      <p className={cn('text-sm text-slate-500', active && 'font-semibold text-primary-700')}>{label}</p>
      <p className={cn('mt-2 text-3xl font-bold text-slate-900', active && 'text-primary-700')}>
        {value}<span className="ml-1 text-sm font-medium text-slate-400">{suffix}</span>
      </p>
      {caption && <p className="mt-3 text-xs text-slate-400">{caption}</p>}
    </Card>
  )
}

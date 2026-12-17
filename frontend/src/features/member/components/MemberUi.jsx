import { SpaceTab } from '@/components/ui/SpaceName'
import StateText from '@/components/ui/StateText'
import { cn } from '@/shared/lib/cn'
import {
  ACCOUNT_STATUS,
  ACCOUNT_STATUS_LABELS,
  ROLE_LABELS,
  ROLES,
  SIGNUP_STATUS,
  SIGNUP_STATUS_LABELS,
  SPACE_ROLES,
} from '@/shared/constants/enums'

/** 목록의 이름 칸. 이메일을 아래에 작게 적는다. */
export function PersonName({ name, email }) {
  return (
    <>
      <span className="block truncate font-semibold text-slate-900" title={name}>
        {name}
      </span>
      <span className="block truncate text-xs text-slate-500" title={email}>
        {email}
      </span>
    </>
  )
}

export function RoleText({ role }) {
  return (
    <span className={role === ROLES.SUPER_ADMIN ? 'font-semibold text-slate-900' : undefined}>
      {ROLE_LABELS[role] ?? role}
    </span>
  )
}

// 들어가 있는 공간. 관리하는 공간을 앞에 두고 「관리자」를 붙인다.
// 목록에서는 limit 을 주어 줄 높이를 지킨다. 나머지는 수로 적고, 그 사람의 화면에서 모두 본다.
export function MemberSpaces({ spaces, limit = Infinity }) {
  if (!spaces?.length) return <span className="font-normal text-slate-500">없음</span>
  const manages = (space) => space.role === SPACE_ROLES.MANAGER
  const ordered = [...spaces.filter(manages), ...spaces.filter((space) => !manages(space))]
  // 하나만 남을 때는 「외 1개」라고 적는 자리에 이름을 적는 편이 낫다.
  const shown = ordered.length > limit + 1 ? ordered.slice(0, limit) : ordered
  const rest = ordered.slice(shown.length)
  return (
    <span className="flex flex-wrap gap-x-3.5 gap-y-1">
      {shown.map((space) => (
        <span key={space.scopeKey} className="inline-flex max-w-full items-center gap-1.5 whitespace-nowrap">
          <SpaceTab scopeKey={space.scopeKey} />
          <span className={cn('truncate', limit < Infinity && 'max-w-32')} title={space.name}>
            {space.name}
          </span>
          {manages(space) && <span className="text-xs font-normal text-slate-500">관리자</span>}
        </span>
      ))}
      {rest.length > 0 && (
        <span className="text-slate-500" title={rest.map((space) => space.name).join(', ')}>
          외 {rest.length}개
        </span>
      )}
    </span>
  )
}

// 대부분의 계정은 활성이라 강조하지 않는다. 막힌 계정만 눈에 띄면 된다.
export function AccountText({ status }) {
  if (status === ACCOUNT_STATUS.ACTIVE) return ACCOUNT_STATUS_LABELS[status]
  return <StateText tone="danger">{ACCOUNT_STATUS_LABELS[status] ?? status}</StateText>
}

const SIGNUP_TONE = {
  [SIGNUP_STATUS.PENDING]: 'warning',
  [SIGNUP_STATUS.APPROVED]: 'success',
  [SIGNUP_STATUS.REJECTED]: 'neutral',
}

export function SignupText({ status }) {
  return <StateText tone={SIGNUP_TONE[status]}>{SIGNUP_STATUS_LABELS[status] ?? status}</StateText>
}

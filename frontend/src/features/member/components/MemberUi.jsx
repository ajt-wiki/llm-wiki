import { SpaceTab } from '@/components/ui/SpaceName'
import StateText from '@/components/ui/StateText'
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

// 들어가 있는 공간. 관리하는 공간에는 「관리자」를 붙인다.
export function MemberSpaces({ spaces = [] }) {
  if (!spaces?.length) return <span className="font-normal text-slate-500">없음</span>
  return (
    <span className="flex flex-wrap gap-x-3.5 gap-y-1">
      {spaces.map((space) => (
        <span key={space.scopeKey} className="inline-flex max-w-full items-center gap-1.5 whitespace-nowrap">
          <SpaceTab scopeKey={space.scopeKey} />
          <span className="truncate" title={space.name}>
            {space.name}
          </span>
          {space.role === SPACE_ROLES.MANAGER && <span className="text-xs font-normal text-slate-500">관리자</span>}
        </span>
      ))}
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

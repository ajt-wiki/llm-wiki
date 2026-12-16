import { ALL_SCOPE_KEY, ROLES, SPACE_ROLES } from '@/shared/constants/enums'

// 로그인한 사람이 무엇을 고칠 수 있는지. 서버의 SpaceAccess와 같은 규칙이다.
//
//   - 공간은 그 공간의 관리자만 고친다. 최고관리자라도 관리자로 들어가 있지 않으면 고치지 못한다.
//   - 전체 공개(ALL)는 최고관리자가 고친다.
//
// 여기 값은 메뉴와 버튼을 감추는 데만 쓴다. 실제로 막는 것은 서버다.
export function spaceAccessOf(user) {
  const spaces = user?.spaces ?? []
  const isSuperAdmin = user?.role === ROLES.SUPER_ADMIN
  const managed = new Set(
    spaces.filter((space) => space.role === SPACE_ROLES.MANAGER).map((space) => space.scopeKey),
  )
  return {
    isSuperAdmin,
    managesAnySpace: isSuperAdmin || managed.size > 0,
    canManageSpace: (scopeKey) => (scopeKey === ALL_SCOPE_KEY ? isSuperAdmin : managed.has(scopeKey)),
  }
}

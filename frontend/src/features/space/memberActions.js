import { SPACE_ROLES } from '@/shared/constants/enums'

/**
 * 공간 구성원 한 사람에게 내가 할 수 있는 일. 서버의 SpaceService와 같은 규칙이다.
 *   - 관리자를 정하고 내리는 것은 최고관리자만 한다.
 *   - 공간 관리자는 구성원을 뺄 수 있지만 다른 관리자는 빼지 못한다.
 *   - 스스로 나가는 것은 누구나 할 수 있다.
 */
export function memberActionsFor(member, { userId, isSuperAdmin, isManager }) {
  const self = String(member.userId) === String(userId)
  const memberIsManager = member.role === SPACE_ROLES.MANAGER
  return {
    canChangeRole: isSuperAdmin,
    canLeave: self,
    canRemove: !self && (isSuperAdmin || (isManager && !memberIsManager)),
  }
}

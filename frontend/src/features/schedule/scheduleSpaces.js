import { ALL_SCOPE_KEY, SCHEDULE_VISIBILITY } from '@/shared/constants/enums'

// 공간 탭 필터. scopeKey가 없으면(전체 탭) 모두 통과하고, 공간을 고르면 전체 공개와 그 공간의 일정만 남는다.
export function filterBySpaceTab(events, scopeKey) {
  if (!scopeKey) return events
  return events.filter(
    (event) =>
      event.visibilityType === SCHEDULE_VISIBILITY.ALL ||
      (event.visibilityType === SCHEDULE_VISIBILITY.SPACE && event.scopeKeys.includes(scopeKey)),
  )
}

// 일정 관리 화면에서 고칠 수 있는 일정인지. 개인 일정은 홈에서 고친다.
// 여러 공간에 함께 공개한 일정은 그중 한 공간의 관리자면 고칠 수 있다.
export function canManageSchedule(event, { isSuperAdmin, canManageSpace }) {
  if (event.visibilityType === SCHEDULE_VISIBILITY.ALL) return isSuperAdmin
  return event.visibilityType === SCHEDULE_VISIBILITY.SPACE && event.scopeKeys.some(canManageSpace)
}

// 일정을 공개할 공간 목록. 관리하는 공간에, 이미 공개 중인 공간을 더한다 —
// 빼고 보여 주면 저장할 때 다른 공간 사람들의 달력에서 일정이 말없이 사라진다.
export function publishableSpaces(spaces, currentKeys = []) {
  const managed = spaces.filter((space) => space.canManage && space.scopeKey !== ALL_SCOPE_KEY)
  const kept = currentKeys
    .filter((key) => !managed.some((space) => space.scopeKey === key))
    .map((key) => ({
      scopeKey: key,
      name: spaces.find((space) => space.scopeKey === key)?.name ?? '볼 수 없는 공간',
    }))
  return [...managed, ...kept]
}

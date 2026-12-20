import { ALL_SCOPE_KEY } from '@/shared/constants/enums'
import { personLabel } from './personLabel'

/** 맡은 일. 최고관리자는 전체 공개 공간 대신 「최고관리자」로 적는다. 알릴 것이 없으면 빈 목록. */
function dutiesOf(candidate) {
  const spaces = (candidate.managedSpaces ?? [])
    .filter((space) => space.scopeKey !== ALL_SCOPE_KEY)
    .map((space) => space.name)
  return candidate.superAdmin ? ['최고관리자', ...spaces] : spaces
}

/** 「김관리 (인사팀) · 인사 규정, 복지 관리」. 이름과 부서만으로는 누가 무엇을 맡는지 알 수 없다. */
export function assigneeLabel(candidate) {
  const person = personLabel(candidate)
  const duties = dutiesOf(candidate)
  if (duties.length === 0) return person
  const onlyAdmin = duties.length === 1 && candidate.superAdmin
  return `${person} · ${duties.join(', ')}${onlyAdmin ? '' : ' 관리'}`
}

/** 그 공간을 관리하는 첫 후보의 ID. 없으면 ''. 위키에서 문의를 열 때 미리 골라 둔다. */
export function managerOf(candidates, scopeKey) {
  if (!scopeKey) return ''
  const found = candidates.find((candidate) =>
    (candidate.managedSpaces ?? []).some((space) => space.scopeKey === scopeKey),
  )
  return found?.assigneeId ?? ''
}

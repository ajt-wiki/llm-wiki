/** 「홍길동 (개발팀)」. 부서가 없으면 이름만, 사람이 없으면 null. */
export function personLabel(person) {
  if (!person?.name) return null
  return person.department?.name ? `${person.name} (${person.department.name})` : person.name
}

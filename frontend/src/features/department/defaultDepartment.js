// 시스템 기본 부서는 소속을 아직 정하지 않은 사람이 들어가는 자리다. 항상 존재하며 이름 변경·삭제가 금지된다(S15P11B106-146).
// 백엔드 Department.DEFAULT_NAME과 값이 일치해야 한다.
//
// '전체'였다가 바꿨다(S15P11B106-204) — 공개 범위의 '전체 공개'와 헷갈렸다.
export const DEFAULT_DEPARTMENT_NAME = '미지정'

/** 기본 부서 여부. */
export function isDefaultDepartment(department) {
  return department?.name === DEFAULT_DEPARTMENT_NAME
}

/** 기본 부서는 삭제할 수 없다(화면에서 삭제 버튼을 숨기는 기준). */
export function canDeleteDepartment(department) {
  return !isDefaultDepartment(department)
}

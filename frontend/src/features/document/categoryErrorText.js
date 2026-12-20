// 카테고리를 추가·고치기·지우지 못한 까닭. 같은 이름이면 화면의 말로 알리고, 그 밖에 서버가 까닭을
// 알려 주면(50자 넘김, 「관리자 지시」, 문서가 들어 있음, 권한 없음) 그 말을, 모르면 fallback 을 쓴다.
export function categoryErrorText(error, fallback) {
  if (error?.code === 'DOCUMENT_CATEGORY_NAME_DUPLICATED') return '같은 이름의 카테고리가 이미 있습니다.'
  return error?.message ?? fallback
}

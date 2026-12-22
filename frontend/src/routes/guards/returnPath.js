/** 로그인 화면으로 보내기 전에 가려던 주소. 검색어(?q=)와 보던 자리(#)도 함께 되돌린다. */
export function returnPathOf(from) {
  return from ? `${from.pathname}${from.search ?? ''}${from.hash ?? ''}` : '/'
}

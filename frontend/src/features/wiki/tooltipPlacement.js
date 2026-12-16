const MAX_WIDTH = 352

/** 각주 설명을 본문 안에 놓을 자리. 번호 왼쪽 끝을 0으로 한 `left` 와 최대 폭을 준다. */
export function tooltipPlacement(anchorLeft, article) {
  const maxWidth = Math.min(MAX_WIDTH, article.right - article.left)
  return { left: Math.min(0, article.right - maxWidth - anchorLeft), maxWidth }
}

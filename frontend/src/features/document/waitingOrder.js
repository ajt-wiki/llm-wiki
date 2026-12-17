/**
 * AI가 읽을 차례대로 늘어놓는다. 먼저 올린 파일이 먼저다.
 * 대기 목록은 여러 요청의 결과를 합친 것이라, 그대로 두면 공간을 고를 때마다 줄이 다른 자리로 옮겨 간다.
 */
export function inUploadOrder(documents) {
  return [...documents].sort((left, right) => new Date(left.uploadedAt) - new Date(right.uploadedAt))
}

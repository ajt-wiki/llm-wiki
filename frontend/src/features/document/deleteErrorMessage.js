/**
 * 자료를 지우지 못했을 때 보여 줄 말.
 * 409는 서버가 왜 안 되는지 알려 준다(AI가 읽는 중, AI 작업을 기다리는 중, 옛 공간 정리 전). 그대로 보여 줘야
 * 무엇을 기다리거나 눌러야 하는지 안다.
 */
export function deleteErrorMessage(error) {
  if (error?.status === 403) return '이 자료를 지울 권한이 없습니다.'
  if (error?.status === 409 && error.message) return error.message
  return '자료를 지우지 못했습니다.'
}

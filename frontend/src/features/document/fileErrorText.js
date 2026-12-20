/**
 * 파일을 열거나 내려받지 못한 까닭을 사람이 읽을 말로 바꾼다.
 *
 * api/client.js 가 오류를 { status, code, message } 로 바꿔 넘기므로 error.response 가 아니라
 * error.status 를 본다. 권한이 없으면 화면마다 쓰는 권한 안내를, 파일을 정리했거나 지운 것처럼
 * 서버가 까닭을 알려 준 4xx 는 그 말을, 그 밖(서버 쪽 문제·연결 끊김)은 기본 안내를 쓴다.
 */
export function fileErrorText(error, { forbidden, fallback }) {
  const status = error?.status ?? 0
  if (status === 403) return forbidden
  if (status >= 400 && status < 500 && error.message) return error.message
  return fallback
}

/**
 * 저장해 둔 대화를 서버가 더는 모르는지. 연결이 잠깐 끊기거나 서버가 바쁠 때까지 대화를 버리면
 * 이어서 물을 수 있던 대화를 잃으므로, 서버가 그런 대화가 없다고 답한 때만 버린다.
 */
export function isConversationGone(error) {
  return error?.status === 400 || error?.status === 404
}

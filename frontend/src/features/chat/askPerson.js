/**
 * 마지막 AI 답과 그 답을 받게 한 질문. 답 아래에 「담당자에게 문의하기」를 달 때 쓴다.
 * 마지막 말이 AI 답이 아니면(아직 묻지 않았거나 답을 기다리는 중) null.
 */
export function questionBehindLastAnswer(messages) {
  const last = messages.at(-1)
  const asked = messages.at(-2)
  if (last?.role !== 'assistant' || asked?.role !== 'user') return null
  return { answerId: last.id, question: asked.content }
}

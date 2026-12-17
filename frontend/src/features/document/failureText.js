// AI 작업이 왜 멈췄는지. AI 서버가 이유를 글로 주면 그대로 오고, 주지 못하면 백엔드가
// 코드(AiClientFailureType)만 보낸다. 코드는 읽는 사람에게 아무 뜻이 없으므로 글로 바꾼다.
const AI_STOPPED = 'AI가 읽다가 멈췄습니다. 다시 읽어도 같으면 서버를 관리하는 사람에게 알려 주세요.'
const FAILURE_TEXT = {
  CONNECTION_FAILED: 'AI와 연결되지 않아 읽지 못했습니다. 잠시 뒤 다시 읽어 주세요.',
  TIMEOUT: 'AI가 너무 오래 답하지 않아 멈췄습니다. 잠시 뒤 다시 읽어 주세요.',
  UNAUTHORIZED: 'AI 연결 설정이 맞지 않아 읽지 못했습니다. 서버를 관리하는 사람에게 알려 주세요.',
  BAD_REQUEST: AI_STOPPED,
  SERVER_ERROR: AI_STOPPED,
  UNEXPECTED_STATUS: AI_STOPPED,
  INVALID_RESPONSE: AI_STOPPED,
}

// AI 서버는 사용자에게 할 말 뒤에 개발용 원문을 괄호로 붙여 보낸다(ai/src/agent_runtime/deep_agents.py).
const DETAIL = /\s*\(([^()]*마지막 도달 단계: [\s\S]*)$/
const PREFIX = '에이전트 실행에 실패했습니다 — '

export function failureText(reason) {
  if (!reason) return '왜 멈췄는지 기록이 없습니다.'
  return FAILURE_TEXT[reason] ?? reason.replace(PREFIX, '').replace(DETAIL, '')
}

export const failureDetail = (reason) => reason?.match(DETAIL)?.[1].replace(/\)$/, '') ?? null

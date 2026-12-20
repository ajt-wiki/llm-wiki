// AI로 고치기 입력칸. 보내면 비우고, 보내지 못하면 쓴 지시를 되돌리고 까닭을 보여 준다.
// 긴 지시를 날리고 「잠시 뒤에 다시」만 보이면 관리자는 무엇을 기다려야 할지도 모른 채 처음부터 다시 써야 한다.

export const emptyComposer = { content: '', error: null }

export function composerReducer(state, action) {
  switch (action.type) {
    case 'typed':
      return { ...state, content: action.content }
    case 'sent':
      return emptyComposer
    case 'failed':
      return { content: state.content.trim() ? state.content : action.content, error: sendErrorMessage(action.error) }
    default:
      return state
  }
}

// 4xx 는 서버가 쉬운 말로 까닭을 준다(공간 정리 중, 그사이 바뀜). 5xx 는 client 가 일반 안내로 바꾸므로
// AI 가 고치지 못한 경우만 할 일을 따로 알려 준다.
export function sendErrorMessage(error) {
  if (error?.code === 'WIKI_EDIT_FAILED') return 'AI가 위키를 고치지 못했습니다. 지시를 조금 바꿔 다시 보내 주세요.'
  return error?.message ?? '보내지 못했습니다. 잠시 뒤에 다시 보내 주세요.'
}

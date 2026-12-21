import { searchTerms } from '@/features/search/searchTerms'

// AI 답을 받지 못한 자리에 두는 말. 연결이 끊겼거나 서버·AI 쪽 문제(5xx)면 질문의 낱말로 위키를 찾아
// 함께 보여 준다. AI 를 다시 부르지는 않는다. 질문 자체가 잘못된 것(4xx)은 위키를 찾아도 도움이 안 된다.
export function failedAnswerMessage(error, question) {
  const status = error?.status ?? 0
  const serverSide = status === 0 || status >= 500
  const keyword = serverSide ? searchTerms(question).join(' ') : ''
  return {
    id: `error-${Date.now()}`,
    role: 'assistant',
    content: error?.message ?? '답을 받지 못했습니다. 잠시 뒤에 다시 물어봐 주세요.',
    sources: [],
    wikiFallbackKeyword: keyword || null,
  }
}

import { HttpResponse } from 'msw'

// 백엔드 ApiErrorResponse와 같은 모양의 오류 응답.
export function mockError(status, code, message, path = '') {
  return HttpResponse.json(
    { timestamp: new Date().toISOString(), status, error: code, code, message, path, fieldErrors: [] },
    { status },
  )
}

export const forbidden = (message = '권한이 없습니다.') => mockError(403, 'FORBIDDEN', message)

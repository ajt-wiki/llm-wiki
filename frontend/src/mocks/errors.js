import { HttpResponse } from 'msw'

// 백엔드 ApiErrorResponse와 같은 모양의 오류 응답.
export function mockError(status, code, message, path = '') {
  return HttpResponse.json(
    { timestamp: new Date().toISOString(), status, error: code, code, message, path, fieldErrors: [] },
    { status },
  )
}

export const forbidden = (message = '권한이 없습니다.') => mockError(403, 'FORBIDDEN', message)

// 맡은 문의 때문에 막힘(INQUIRY_ASSIGNEE_HAS_PENDING). 서버처럼 막힌 사람을 모두 싣는다.
export function pendingAssigneeError(people, path = '') {
  const who =
    people.length === 1
      ? `${people[0].name} 님이 맡아 아직 답하지 않은 문의가 ${people[0].pendingCount}건 있습니다.`
      : `맡아 아직 답하지 않은 문의가 있습니다(${people.map((person) => `${person.name} 님 ${person.pendingCount}건`).join(', ')}).`
  const message = `${who} 본인이나 최고관리자가 「담당 문의」에서 다른 담당자에게 넘긴 뒤 다시 해 주세요.`
  return HttpResponse.json(
    {
      timestamp: new Date().toISOString(),
      status: 409,
      error: 'INQUIRY_ASSIGNEE_HAS_PENDING',
      code: 'INQUIRY_ASSIGNEE_HAS_PENDING',
      message,
      path,
      fieldErrors: [],
      pendingAssignees: people,
    },
    { status: 409 },
  )
}

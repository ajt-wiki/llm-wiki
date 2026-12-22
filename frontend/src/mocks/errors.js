import { HttpResponse } from 'msw'
import { aiJobs } from './db'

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

// 승인할 관리자가 남지 않아 막힘(SPACE_MANAGER_REQUIRED). 서버처럼 그런 공간을 모두 싣는다.
export function spaceManagerRequiredError(spaces, path = '') {
  const where = spaces.map((space) => `「${space.name}」 ${space.pendingCount}건`).join(', ')
  return HttpResponse.json(
    {
      timestamp: new Date().toISOString(),
      status: 409,
      error: 'SPACE_MANAGER_REQUIRED',
      code: 'SPACE_MANAGER_REQUIRED',
      message: `승인을 기다리는 자료가 있는데 이대로면 승인할 관리자가 남지 않습니다(${where}). 그 자료를 먼저 처리하거나 다른 관리자를 정한 뒤 다시 해 주세요.`,
      path,
      fieldErrors: [],
      spacesNeedingManager: spaces,
    },
    { status: 409 },
  )
}

const IN_PROGRESS = new Set(['parsing', 'processing', 'deleting'])
const ACTIVE_JOB = new Set(['waiting', 'processing'])

// 서버의 ensureNotInProgress와 같다. AI가 읽는 중이거나 작업을 기다리는 자료는 바꾸거나 지울 수 없다.
// 없으면 null. withName이면 AI 작업 시작처럼 여러 자료를 한꺼번에 다룰 때 어느 파일인지 적는다.
export function documentBusyError(doc, { withName = false } = {}) {
  const name = `「${doc.originalFileName}」`
  if (IN_PROGRESS.has(doc.status)) {
    return mockError(
      409,
      'DOCUMENT_IN_PROGRESS',
      withName
        ? `AI가 읽는 중인 자료입니다: ${name}. 다 읽은 뒤에 다시 시작해 주세요.`
        : 'AI가 이 자료를 읽는 중입니다. 다 읽은 뒤에 다시 해 주세요.',
    )
  }
  const inJob = aiJobs.some((job) => ACTIVE_JOB.has(job.status) && job.documentIds.includes(doc.documentId))
  if (inJob) {
    return mockError(
      409,
      'DOCUMENT_ALREADY_IN_JOB',
      withName
        ? `AI 작업을 기다리는 자료입니다: ${name}. 그 작업이 끝난 뒤에 다시 시작해 주세요.`
        : 'AI 작업을 기다리는 자료입니다. 그 작업이 끝나거나 취소된 뒤에 다시 해 주세요.',
    )
  }
  return null
}

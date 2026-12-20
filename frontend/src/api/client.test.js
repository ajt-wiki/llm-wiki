// 오류 정규화 정책 (S15P11B106-319): 5xx 의 서버 message 는 개발자용 원문일 확률이
// 높아(역직렬화 실패·SQL 예외 원문이 토스트에 뜬 사례) 화면에 내보내지 않는다.
// 4xx 업무 검증 문구와 네트워크 단절 안내는 기존 그대로다.
import { afterEach, describe, expect, it, vi } from 'vitest'
import apiClient, { UNAUTHORIZED_EVENT, backgroundRequest, normalizeError, readBlobErrorBody } from './client'

function axiosError(status, body) {
  return { response: status == null ? undefined : { status, data: body } }
}

describe('normalizeError', () => {
  it('5xx 는 서버 원문을 버리고 일반 안내와 코드만 보여준다', () => {
    const normalized = normalizeError(
      axiosError(500, { code: 'INTERNAL_ERROR', message: "Duplicate entry 'ALL-휴가 정책'" }),
    )
    expect(normalized.message).toContain('서버 처리 중 문제가 발생했습니다')
    expect(normalized.message).toContain('INTERNAL_ERROR')
    expect(normalized.message).not.toContain('Duplicate entry')
  })

  it('AI 서버에 닿지 못한 것은 코드 대신 AI 때문이라고 알린다', () => {
    const { message } = normalizeError(
      axiosError(503, { code: 'AI_SERVER_UNAVAILABLE', message: 'AI 답변 서버를 이용할 수 없습니다.' }),
    )
    expect(message).toBe('지금은 AI와 연결되지 않습니다. 잠시 뒤 다시 해 주세요.')
    expect(normalizeError(axiosError(503, { code: 'AI_SERVER_UNAVAILABLE' })).message).toBe(
      '지금은 AI와 연결되지 않습니다. 잠시 뒤 다시 해 주세요.',
    )
  })

  it('AI 가 왜 못 했는지 백엔드가 따로 알려 주면 그 말을 그대로 보여 준다', () => {
    // QuestionAskService 가 AiClientErrorMapper 의 안내를 실어 보낸다. 질문을 나누라는 식의 조언이 들어 있다.
    const advice = '답변을 만드는 과정이 길어져 마치지 못했습니다. 질문을 나눠서 다시 물어봐주세요.'
    const { message, code } = normalizeError(axiosError(503, { code: 'AI_SERVER_UNAVAILABLE', message: advice }))
    expect(code).toBe('AI_SERVER_UNAVAILABLE')
    expect(message).toBe(advice)
  })

  it('4xx 는 백엔드 업무 문구를 그대로 신뢰한다', () => {
    const normalized = normalizeError(
      axiosError(409, { code: 'DUPLICATE_DOCUMENT', message: '같은 파일이 이미 있습니다.' }),
    )
    expect(normalized.message).toBe('같은 파일이 이미 있습니다.')
  })

  it('로그인을 여러 번 틀려 막히면 몇 분 뒤에 다시 하라는 서버 문구를 그대로 보여준다', () => {
    const message = '로그인 시도가 너무 많습니다. 5분 뒤에 다시 시도해 주세요.'
    const normalized = normalizeError(axiosError(429, { code: 'TOO_MANY_LOGIN_ATTEMPTS', message }))
    expect(normalized.message).toBe(message)
  })

  it('맡은 문의 때문에 막혔으면 서버가 알려 준 막힌 사람들을 그대로 넘겨준다', () => {
    const pendingAssignees = [{ userId: '3', name: '김민수', pendingCount: 2 }]
    const normalized = normalizeError(
      axiosError(409, { code: 'INQUIRY_ASSIGNEE_HAS_PENDING', message: '넘긴 뒤 다시 해 주세요.', pendingAssignees }),
    )
    expect(normalized.pendingAssignees).toEqual(pendingAssignees)
    expect(normalizeError(axiosError(409, { code: 'SPACE_PROTECTED' })).pendingAssignees).toEqual([])
  })

  it('승인할 관리자가 남지 않아 막혔으면 관리자를 정해야 할 공간을 그대로 넘겨준다', () => {
    const spacesNeedingManager = [{ scopeKey: 'S-hr', name: '인사 규정', pendingCount: 1 }]
    const normalized = normalizeError(
      axiosError(409, { code: 'SPACE_MANAGER_REQUIRED', message: '다른 관리자를 정한 뒤 다시 해 주세요.', spacesNeedingManager }),
    )
    expect(normalized.spacesNeedingManager).toEqual(spacesNeedingManager)
    expect(normalizeError(axiosError(409, { code: 'SPACE_PROTECTED' })).spacesNeedingManager).toEqual([])
  })

  it('응답 자체가 없으면 연결 안내를 보여준다', () => {
    const normalized = normalizeError(axiosError(null))
    expect(normalized.code).toBe('NETWORK_ERROR')
    expect(normalized.message).toBe('서버에 연결할 수 없습니다.')
  })

  it('중간 서버가 기다리다 끊은 504 는 다시 누르기 전에 결과부터 보라고 알린다', () => {
    // 백엔드는 끝까지 처리했을 수 있다. 바로 다시 누르면 같은 질문·일정이 두 번 생긴다.
    const { message, code } = normalizeError(axiosError(504, '<html>504 Gateway Time-out</html>'))
    expect(code).toBe('GATEWAY_TIMEOUT')
    expect(message).toContain('확인')
    expect(message).not.toContain('UNKNOWN_ERROR')
  })

  it('5xx 인데 code 도 없으면 UNKNOWN_ERROR 코드로 표기한다', () => {
    const normalized = normalizeError(axiosError(502, {}))
    expect(normalized.message).toContain('UNKNOWN_ERROR')
  })

  it('원문은 raw 로 남는다 — 개발 콘솔 진단용', () => {
    const error = axiosError(500, { message: '원문' })
    expect(normalizeError(error).raw).toBe(error)
  })
})

describe('readBlobErrorBody', () => {
  const blobError = (status, body, type = 'application/json') => ({
    response: { status, data: new Blob([typeof body === 'string' ? body : JSON.stringify(body)], { type }) },
  })

  it('파일을 받으려다 실패하면 JSON 오류 본문을 읽어 까닭이 화면까지 가게 한다', async () => {
    // 내려받기는 responseType: blob 이라 오류 본문도 Blob 으로 온다. 읽지 않으면 410 의 까닭이 사라진다.
    const error = blobError(410, { code: 'VERSION_FILE_REMOVED', message: '보관 기간이 지나 파일을 정리한 버전입니다.' })
    await readBlobErrorBody(error)
    expect(normalizeError(error)).toMatchObject({
      status: 410,
      code: 'VERSION_FILE_REMOVED',
      message: '보관 기간이 지나 파일을 정리한 버전입니다.',
    })
  })

  it('JSON 이 아닌 본문은 건드리지 않는다', async () => {
    const error = blobError(504, '<html>504</html>', 'text/html')
    await readBlobErrorBody(error)
    expect(error.response.data).toBeInstanceOf(Blob)
    expect(normalizeError(error).code).toBe('GATEWAY_TIMEOUT')
  })

  it('JSON 이라더니 읽을 수 없으면 그대로 둔다', async () => {
    const error = blobError(500, '{깨진')
    await readBlobErrorBody(error)
    expect(normalizeError(error).code).toBe('UNKNOWN_ERROR')
  })
})

describe('저절로 다시 묻는 요청', () => {
  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('로그인이 끝나 401 을 받으면 보통 요청처럼 로그아웃 알림을 보낸다', async () => {
    const window = new EventTarget()
    vi.stubGlobal('window', window)
    const loggedOut = vi.fn()
    window.addEventListener(UNAUTHORIZED_EVENT, loggedOut)
    const expired = async (config) => {
      expect(config.headers.get('X-AJT-Background')).toBe('1')
      throw { config, response: { status: 401, data: { code: 'INVALID_ACCESS_TOKEN', message: '로그인이 필요합니다.' } } }
    }

    await expect(apiClient.get('/me/notices', { ...backgroundRequest(), adapter: expired })).rejects.toMatchObject({
      status: 401,
    })
    expect(loggedOut).toHaveBeenCalledTimes(1)
  })
})

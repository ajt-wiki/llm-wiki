import axios from 'axios'
import { readCookie } from '@/shared/lib/cookies'

// 401 발생 시 AuthProvider가 구독해 로그아웃/리다이렉트를 처리하도록 알리는 이벤트 이름.
export const UNAUTHORIZED_EVENT = 'ajt:unauthorized'

// 백엔드 인증은 HttpOnly 쿠키(AJT_ACCESS_TOKEN) 기반이다.
// 프론트는 토큰을 직접 저장하지 않고, withCredentials로 브라우저가 쿠키를 자동 전송하게 한다.
const baseURL = import.meta.env.VITE_API_BASE_URL ?? '/api/v1'

// 사람이 누르지 않았는데 화면이 저절로 다시 묻는 요청(메뉴 숫자·알림·AI 작업 진행 확인)에 다는 표시.
// 서버는 이 요청을 인증만 하고 로그인 시간을 늘려 주지 않는다. 켜 두기만 한 창이 영영 로그아웃되지 않는 것을 막는다.
export const BACKGROUND_HEADER = 'X-AJT-Background'

export function backgroundRequest() {
  return { headers: { [BACKGROUND_HEADER]: '1' } }
}

const CSRF_COOKIE = 'XSRF-TOKEN'
const CSRF_HEADER = 'X-XSRF-TOKEN'
const UNSAFE_METHODS = new Set(['post', 'put', 'patch', 'delete'])

// CSRF 검사를 서버가 건너뛰는 공개 인증 경로(비로그인 상태 요청). 여기엔 토큰을 붙이지 않는다.
const CSRF_EXEMPT_PATHS = new Set([
  '/auth/login',
  '/auth/signup',
  '/auth/password-reset-requests',
  '/auth/password-resets',
])

const apiClient = axios.create({
  baseURL,
  withCredentials: true,
  headers: { 'Content-Type': 'application/json' },
})

// CSRF 발급 전용 요청. apiClient 인터셉터 재귀를 피하려고 별도 인스턴스를 쓴다.
const csrfClient = axios.create({ baseURL, withCredentials: true })

// XSRF-TOKEN 쿠키가 없으면 서버에서 발급받는다. 로그인 후·부팅 시 최초 변경 요청 직전에 호출된다.
export async function ensureCsrfToken() {
  if (readCookie(CSRF_COOKIE)) return
  await csrfClient.get('/auth/csrf')
}

// 요청 인터셉터: 상태 변경(POST/PUT/PATCH/DELETE) 요청에 CSRF 토큰 헤더를 붙인다.
apiClient.interceptors.request.use(async (config) => {
  const method = (config.method ?? 'get').toLowerCase()
  const url = config.url ?? ''
  if (UNSAFE_METHODS.has(method) && !CSRF_EXEMPT_PATHS.has(url)) {
    await ensureCsrfToken()
    const token = readCookie(CSRF_COOKIE)
    if (token) config.headers[CSRF_HEADER] = token
  }
  return config
})

// 백엔드 공통 오류 envelope: { timestamp, status, error, code, message, path, fieldErrors }
// 애플리케이션에서 다루기 쉬운 형태로 정규화한다.
// pendingAssignees 는 맡은 문의 때문에 막혔을 때(INQUIRY_ASSIGNEE_HAS_PENDING)만 온다: [{ userId, name, pendingCount }]
// spacesNeedingManager 는 승인할 관리자가 남지 않아 막혔을 때(SPACE_MANAGER_REQUIRED)만 온다: [{ scopeKey, name, pendingCount }]
export function normalizeError(error) {
  const res = error.response
  const body = res?.data ?? {}
  const status = res?.status ?? 0
  // 504 는 백엔드가 아니라 앞단 프록시가 기다리다 끊은 것이라 공통 오류 본문이 없다.
  const gatewayTimeout = status === 504 && !body.code
  const code = body.code ?? (gatewayTimeout ? 'GATEWAY_TIMEOUT' : res ? 'UNKNOWN_ERROR' : 'NETWORK_ERROR')
  return {
    status,
    code,
    message: userMessage({ connected: Boolean(res), status, code, body }),
    fieldErrors: body.fieldErrors ?? [],
    pendingAssignees: body.pendingAssignees ?? [],
    spacesNeedingManager: body.spacesNeedingManager ?? [],
    raw: error,
  }
}

// 백엔드 ErrorCode.AI_SERVER_UNAVAILABLE 의 기본 문구. 이 말만 왔으면 더 쉬운 안내로 바꾼다.
const AI_UNAVAILABLE_DEFAULT_MESSAGE = 'AI 답변 서버를 이용할 수 없습니다.'

function userMessage({ connected, status, code, body }) {
  if (code === 'AI_SERVER_UNAVAILABLE') {
    // 질문이 실패하면 백엔드가 「질문을 나눠서 다시 물어봐주세요」처럼 왜 안 됐는지와 할 일을 실어 보낸다
    // (AiClientErrorMapper). 그 말을 덮으면 사용자는 같은 질문을 그대로 되풀이한다.
    const advice = body.message && body.message !== AI_UNAVAILABLE_DEFAULT_MESSAGE ? body.message : null
    return advice ?? '지금은 AI와 연결되지 않습니다. 잠시 뒤 다시 해 주세요.'
  }
  // 백엔드는 끊긴 뒤에도 끝까지 처리했을 수 있다. 바로 다시 누르면 같은 일이 두 번 된다.
  if (code === 'GATEWAY_TIMEOUT') {
    return '응답이 너무 늦어 기다리지 못했습니다. 이미 처리됐을 수 있으니 잠시 뒤 결과를 확인해 주세요.'
  }
  // 5xx 의 message 는 개발자용 원문일 확률이 높다(역직렬화 실패·SQL 예외가 그대로 온 사례,
  // S15P11B106-319). 화면에는 일반 안내 + 코드만 내고, 원문은 raw 로 개발 콘솔에서 본다.
  if (status >= 500) return `서버 처리 중 문제가 발생했습니다. 잠시 후 다시 시도해 주세요. (오류 코드: ${code})`
  // 4xx 는 백엔드가 쓰는 업무 검증 문구이므로 그대로 신뢰한다.
  return body.message ?? (connected ? '요청 처리 중 오류가 발생했습니다.' : '서버에 연결할 수 없습니다.')
}

// 파일 내려받기는 responseType: 'blob' 이라 오류 본문(공통 오류 JSON)도 Blob 으로 온다.
// 읽지 않으면 403·410(VERSION_FILE_REMOVED) 같은 까닭이 사라지고 「요청 처리 중 오류」만 남는다.
// JSON 이 아닌 본문(앞단 프록시의 HTML 등)과 읽을 수 없는 본문은 그대로 둔다.
export async function readBlobErrorBody(error) {
  const data = error?.response?.data
  if (typeof Blob === 'undefined' || !(data instanceof Blob) || !/json/i.test(data.type)) return
  try {
    error.response.data = JSON.parse(await data.text())
  } catch {
    // 깨진 본문이면 정규화가 상태 코드만으로 안내한다.
  }
}

// 응답 인터셉터: 성공은 그대로, 실패는 정규화.
// 부팅 시 인증 확인(GET /me)처럼 401을 정상 흐름으로 처리해야 하는 요청은
// config.skipAuthRedirect === true 를 주면 전역 로그아웃 이벤트를 발생시키지 않는다.
apiClient.interceptors.response.use(
  (response) => response,
  async (error) => {
    await readBlobErrorBody(error)
    const normalized = normalizeError(error)
    const skipRedirect = error.config?.skipAuthRedirect
    if (normalized.status === 401 && !skipRedirect) {
      window.dispatchEvent(new CustomEvent(UNAUTHORIZED_EVENT))
    }
    return Promise.reject(normalized)
  },
)

export default apiClient

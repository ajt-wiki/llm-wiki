// 불러오지 못한 것을 가린다. api/client.js 가 오류를 { status, code, message } 로 바꿔 넘긴다.

/** 없거나(404) 볼 수 없는(403) 것. 다시 불러와도 같다. */
export const isMissing = (error) => error?.status === 403 || error?.status === 404

/**
 * 보여 줄 자료가 하나도 없이 실패했을 때만 그 오류를 돌려준다.
 * 이미 받아 둔 자료가 있으면 다시 받다 실패해도 그것을 계속 보인다.
 */
export const loadErrorOf = (query) => (query.isError && query.data === undefined ? query.error : null)

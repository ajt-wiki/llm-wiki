import { QueryClient } from '@tanstack/react-query'
import { backgroundRequest } from '@/api/client'

// 서버 상태 전역 클라이언트 기본 정책.
//  - staleTime 30초: 짧은 상호작용 동안 불필요한 재요청을 줄인다.
//  - retry 1: 일시 오류만 1회 재시도(4xx는 재시도 이득이 없어 최소화). 로그인이 끝난 401은 다시 하지 않는다.
//  - refetchOnWindowFocus off: 관리 도구 특성상 포커스 전환 재요청은 과함.
// 메뉴 옆 숫자처럼 켜 둔 채로 바뀌는 것을 알려야 하는 조회. 1분마다, 그리고 창으로 돌아올 때 다시 묻는다.
// queryFn 은 pollingQueryFn 으로 만들어 다시 묻는 요청이 로그인을 늘리지 않게 한다.
export const BADGE_REFRESH = Object.freeze({ refetchInterval: 60 * 1000, refetchOnWindowFocus: true })

/**
 * 저절로 다시 묻는 조회의 queryFn. fetch(config) 는 받은 axios 설정을 요청에 실어 보낸다.
 * 처음 읽는 것은 사람이 화면을 연 것이라 보통 요청으로, 이미 받은 것을 다시 묻는 것(1분마다·창으로 돌아올 때·
 * 진행 확인)은 표시를 달아 보낸다. 서버는 표시가 달린 요청으로는 로그인 시간을 늘려 주지 않는다.
 */
export function pollingQueryFn(fetch) {
  return ({ client, queryKey }) =>
    fetch(client.getQueryState(queryKey)?.data === undefined ? undefined : backgroundRequest())
}

// 로그인이 끝난 요청(401)은 다시 해도 같다. 저절로 다시 묻는 조회가 많아도 한 번씩만 묻고 로그아웃으로 넘어간다.
export function retryOnce(failureCount, error) {
  return error?.status !== 401 && failureCount < 1
}

export function createQueryClient() {
  return new QueryClient({
    defaultOptions: {
      queries: {
        staleTime: 30 * 1000,
        retry: retryOnce,
        refetchOnWindowFocus: false,
      },
      mutations: {
        retry: 0,
      },
    },
  })
}

import apiClient from '@/api/client'

// 메뉴에 띄울 알림 수: unreadAnswerCount(열어 보지 않은 답), newRejectionCount(「내 자료」를 본 뒤 반려된 자료),
// pendingJoinRequestCount(내가 승인할 들어가기 요청), joinRequestResultCount(보지 않은 내 들어가기 요청 결과)
// config: axios 설정. 메뉴 숫자를 다시 물을 때는 저절로 묻는다는 표시를 싣는다(pollingQueryFn).
export async function fetchNotices(config) {
  const { data } = await apiClient.get('/me/notices', config)
  return data
}

// 「내 자료」를 열었으니 지금까지의 반려를 본 것으로 적는다.
export async function markRejectionsSeen() {
  await apiClient.post('/me/notices/rejections/read')
}

// 「공간 찾기」를 열었으니 내 들어가기 요청의 승인·거절을 본 것으로 적는다.
export async function markJoinRequestResultsSeen() {
  await apiClient.post('/me/notices/join-requests/read')
}

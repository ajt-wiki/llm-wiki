import apiClient from '@/api/client'

// 메뉴에 띄울 알림 수: unreadAnswerCount(열어 보지 않은 답), newRejectionCount(「내 자료」를 본 뒤 반려된 자료)
export async function fetchNotices() {
  const { data } = await apiClient.get('/me/notices')
  return data
}

// 「내 자료」를 열었으니 지금까지의 반려를 본 것으로 적는다.
export async function markRejectionsSeen() {
  await apiClient.post('/me/notices/rejections/read')
}

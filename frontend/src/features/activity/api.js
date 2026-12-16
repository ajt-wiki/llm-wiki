import apiClient from '@/api/client'

// GET /activity-logs — { items: [{ activityId, action, actorName, scopeKey, spaceName, target, detail, createdAt }], page, size, totalCount }
// 관리하는 공간의 기록만 온다. 최고관리자는 공간·사람 기록까지 보지만 들어가지 않은 공간의 자료 이름은 보지 못한다.
export async function fetchActivityLogs(params = {}) {
  const { data } = await apiClient.get('/activity-logs', { params })
  return data
}

import apiClient from './client'

// GET /api/v1/schedules
// 기간·상태·공개범위·공간으로 조회한다. 공간 관리자는 status=draft로 검수 대기 초안도 조회 가능.
// params 예: { startDate, endDate, status, visibilityType, scopeKey }
export async function fetchSchedules(params = {}, config = {}) {
  const { data } = await apiClient.get('/schedules', { ...config, params })
  return data.items ?? []
}

// POST /api/v1/schedules/:id/approve — 초안 1건 승인(APPROVED로 전환)
// expectedUpdatedAt: 화면에서 본 일정의 updatedAt. 그 뒤에 바뀐 일정이면 409로 거절된다.
export async function approveSchedule(scheduleId, { expectedUpdatedAt } = {}) {
  const { data } = await apiClient.post(`/schedules/${scheduleId}/approve`, { expectedUpdatedAt })
  return data
}

// POST /api/v1/schedules — 수동·개인 일정 생성
export async function createSchedule(payload) {
  const { data } = await apiClient.post('/schedules', payload)
  return data
}

// PATCH /api/v1/schedules/:id
export async function updateSchedule(scheduleId, payload) {
  const { data } = await apiClient.patch(`/schedules/${scheduleId}`, payload)
  return data
}

// DELETE /api/v1/schedules/:id — 하드 삭제(초안 거부 포함)
export async function deleteSchedule(scheduleId) {
  await apiClient.delete(`/schedules/${scheduleId}`)
}

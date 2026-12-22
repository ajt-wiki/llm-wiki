import apiClient from '@/api/client'

/**
 * @typedef {object} Space
 * @property {string} scopeKey
 * @property {string} name
 * @property {'manager'|'member'|null} myRole - 들어가 있지 않으면 null(최고관리자에게만 보인다)
 * @property {boolean} canManage
 * @property {number} memberCount
 * @property {number} managerCount
 * @property {boolean} hidden - 들어가 있지 않은 직원의 「공간 찾기」에서 숨겼는지
 * @property {number} joinRequestCount - 기다리는 들어가기 요청 수. 처리할 수 있는 사람에게만 센다
 */

// GET /spaces — 들어가 있는 공간과 전체 공개. 최고관리자에게는 모든 공간.
export async function fetchSpaces() {
  const { data } = await apiClient.get('/spaces')
  return data.items ?? []
}

export async function createSpace({ name }) {
  const { data } = await apiClient.post('/spaces', { name })
  return data
}

export async function renameSpace(scopeKey, { name }) {
  const { data } = await apiClient.patch(`/spaces/${scopeKey}`, { name })
  return data
}

// 공간에 든 문서와 위키까지 지운다. 되돌릴 수 없다.
export async function deleteSpace(scopeKey) {
  await apiClient.delete(`/spaces/${scopeKey}`)
}

// items: { userId, name, email, department, role, joinedAt }
export async function fetchSpaceMembers(scopeKey) {
  const { data } = await apiClient.get(`/spaces/${scopeKey}/members`)
  return data.items ?? []
}

// 사람을 넣거나 역할을 바꾼다. 같은 요청을 두 번 보내도 결과가 같다.
export async function putSpaceMember(scopeKey, userId, role) {
  const { data } = await apiClient.put(`/spaces/${scopeKey}/members/${userId}`, { role })
  return data
}

export async function removeSpaceMember(scopeKey, userId) {
  await apiClient.delete(`/spaces/${scopeKey}/members/${userId}`)
}

// 들어가 있지 않은 직원의 「공간 찾기」에서 숨기거나 다시 보이게 한다.
export async function setSpaceHidden(scopeKey, hidden) {
  const { data } = await apiClient.put(`/spaces/${scopeKey}/visibility`, { hidden })
  return data
}

/**
 * GET /company-spaces — 「공간 찾기」. 자료·위키·구성원 명단은 싣지 않는다.
 * items: { scopeKey, name, managers: [{ userId, name }], memberCount,
 *          myStatus: 'member'|'pending'|'rejected'|'none', myRequest, canRequest }
 */
export async function fetchCompanySpaces() {
  const { data } = await apiClient.get('/company-spaces')
  return data.items ?? []
}

// 한 줄 이유는 비워도 된다(200자 이하).
export async function requestJoin(scopeKey, { reason }) {
  const { data } = await apiClient.post(`/spaces/${scopeKey}/join-requests`, { reason: reason || null })
  return data
}

export async function cancelJoinRequest(requestId) {
  await apiClient.delete(`/space-join-requests/${requestId}`)
}

// items: { requestId, userId, name, email, department, reason, requestedAt }
export async function fetchJoinRequests(scopeKey) {
  const { data } = await apiClient.get(`/spaces/${scopeKey}/join-requests`)
  return data.items ?? []
}

// 승인하면 구성원으로 넣는다. 다시 눌러도 결과가 같다.
export async function approveJoinRequest(requestId) {
  const { data } = await apiClient.post(`/space-join-requests/${requestId}/approve`)
  return data
}

export async function rejectJoinRequest(requestId) {
  const { data } = await apiClient.post(`/space-join-requests/${requestId}/reject`)
  return data
}

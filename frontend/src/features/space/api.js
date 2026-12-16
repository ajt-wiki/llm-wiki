import apiClient from '@/api/client'

/**
 * @typedef {object} Space
 * @property {string} scopeKey
 * @property {string} name
 * @property {'manager'|'member'|null} myRole - 들어가 있지 않으면 null(최고관리자에게만 보인다)
 * @property {boolean} canManage
 * @property {number} memberCount
 * @property {number} managerCount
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

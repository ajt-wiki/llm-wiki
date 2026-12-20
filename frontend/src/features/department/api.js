import apiClient from '@/api/client'

// 부서는 소속 정보일 뿐 권한과 관계없다. 항목: { departmentId, name, memberCount }
// memberCount 는 서버가 센 소속 인원이다. 0이어야 지울 수 있다.
export async function fetchDepartments() {
  const { data } = await apiClient.get('/departments')
  return data.items
}

export async function createDepartment({ name }) {
  const { data } = await apiClient.post('/departments', { name })
  return data
}

export async function updateDepartment(departmentId, { name }) {
  const { data } = await apiClient.patch(`/departments/${departmentId}`, { name })
  return data
}

export async function deleteDepartment(departmentId) {
  await apiClient.delete(`/departments/${departmentId}`)
}

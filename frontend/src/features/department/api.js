import apiClient from '@/api/client'
import { SIGNUP_STATUS } from '@/shared/constants/enums'

// 부서는 소속 정보일 뿐 권한과 관계없다. 항목: { departmentId, name }
export async function fetchDepartments() {
  const { data } = await apiClient.get('/departments')
  return data.items
}

// 인원 수를 세려고 직원 목록을 함께 조회합니다.
// 직원의 department.departmentId를 기준으로 부서별 인원을 집계합니다.
export async function fetchDepartmentMembers() {
  const { data } = await apiClient.get('/users', {
    params: { page: 1, size: 100, signupStatus: SIGNUP_STATUS.APPROVED },
  })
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

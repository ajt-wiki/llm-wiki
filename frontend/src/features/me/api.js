import apiClient from '@/api/client'

export async function changeMyPassword(currentPassword, newPassword) {
  await apiClient.patch('/me/password', {
    currentPassword,
    newPassword,
  }, {
    // 현재 비밀번호 오류(401)는 세션 만료가 아니므로 전역 로그아웃으로 처리하지 않습니다.
    skipAuthRedirect: true,
  })
}

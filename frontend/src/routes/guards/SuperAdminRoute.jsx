import { Navigate, Outlet } from 'react-router-dom'
import { useAuth } from '@/hooks/useAuth'
import FullscreenLoader from '@/components/common/FullscreenLoader'

// 최고관리자 전용 라우트(가입 승인, 사용자 상세·수정, 부서 관리). 나머지는 403으로 보낸다.
export default function SuperAdminRoute() {
  const { isAuthenticated, isSuperAdmin, initializing } = useAuth()

  if (initializing) {
    return <FullscreenLoader />
  }
  if (!isAuthenticated) {
    return <Navigate to="/login" replace />
  }
  if (!isSuperAdmin) {
    return <Navigate to="/403" replace />
  }
  return <Outlet />
}

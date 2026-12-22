import { Navigate, Outlet, useLocation } from 'react-router-dom'
import { useAuth } from '@/hooks/useAuth'
import FullscreenLoader from '@/components/common/FullscreenLoader'
import { returnPathOf } from './returnPath'

// 비로그인 전용(로그인 화면 등). 로그인했다면 ProtectedRoute가 기억해 둔 곳으로, 없으면 홈으로 보낸다.
// 로그인에 성공하는 순간에도 여기서 옮긴다. 로그인 화면이 따로 옮기면 이쪽이 먼저라 쓰이지 않는다.
// 부팅 중에는 로더를 보여줘 이미 로그인한 사용자가 로그인 화면을 깜빡이지 않게 한다.
export default function GuestRoute() {
  const { isAuthenticated, initializing } = useAuth()
  const location = useLocation()

  if (initializing) {
    return <FullscreenLoader />
  }
  if (isAuthenticated) {
    return <Navigate to={returnPathOf(location.state?.from)} replace />
  }
  return <Outlet />
}

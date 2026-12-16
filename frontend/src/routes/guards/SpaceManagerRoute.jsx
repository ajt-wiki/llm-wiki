import { Navigate, Outlet } from 'react-router-dom'
import { useAuth } from '@/hooks/useAuth'
import FullscreenLoader from '@/components/common/FullscreenLoader'

// 공간을 하나라도 관리하는 사람(최고관리자 포함)만 통과한다. 어느 공간을 고칠 수 있는지는
// 화면마다 다르므로 여기서 따지지 않는다.
export default function SpaceManagerRoute() {
  const { isAuthenticated, managesAnySpace, initializing } = useAuth()

  if (initializing) {
    return <FullscreenLoader />
  }
  if (!isAuthenticated) {
    return <Navigate to="/login" replace />
  }
  if (!managesAnySpace) {
    return <Navigate to="/403" replace />
  }
  return <Outlet />
}

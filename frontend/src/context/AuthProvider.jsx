import { useCallback, useEffect, useMemo, useState } from 'react'
import { useQueryClient } from '@tanstack/react-query'
import { AuthContext } from './AuthContext'
import {
  login as loginRequest,
  logout as logoutRequest,
  fetchMe,
} from '@/api/auth'
import { UNAUTHORIZED_EVENT } from '@/api/client'
import { getStoredUser, setStoredUser, clearStoredUser } from '@/lib/authStorage'
import { clearTrackedAiJobs } from '@/features/document/aiJobNotifications'
import { clearScheduleQueue } from '@/features/document/scheduleQueueStorage'
import { spaceAccessOf } from '@/features/space/spaceAccess'

// 쿠키 기반 인증.
//  - 부팅 시 GET /me로 실제 로그인 여부를 확정한다(initializing 동안 가드는 대기).
//  - 캐시된 user는 첫 화면 깜빡임을 줄이기 위한 낙관적 값일 뿐, /me 결과로 재조정된다.
export default function AuthProvider({ children }) {
  const queryClient = useQueryClient()
  const [user, setUser] = useState(() => getStoredUser())
  const [initializing, setInitializing] = useState(true)

  const applyUser = useCallback((nextUser) => {
    setUser(nextUser)
    setStoredUser(nextUser)
  }, [])

  const clearUser = useCallback(() => {
    setUser(null)
    clearStoredUser()
  }, [])

  // 부팅 시 1회 /me 호출로 세션 복원. 401이면 비로그인으로 확정(리다이렉트 이벤트는 억제).
  useEffect(() => {
    let active = true
    fetchMe({ silent: true })
      .then((me) => {
        if (active) applyUser(me)
      })
      .catch(() => {
        if (active) clearUser()
      })
      .finally(() => {
        if (active) setInitializing(false)
      })
    return () => {
      active = false
    }
  }, [applyUser, clearUser])

  // 공간을 만들거나 나가면 내 공간 목록이 바뀐다. 메뉴와 버튼이 이 값을 보므로 다시 읽는다.
  const refreshUser = useCallback(async () => {
    applyUser(await fetchMe())
  }, [applyUser])

  const login = useCallback(
    async ({ email, password }) => {
      const data = await loginRequest({ email, password })
      // 다른 계정으로 바로 갈아탈 때 이전 사용자의 캐시가 새 사용자에게 노출되지 않도록 초기화한다.
      queryClient.clear()
      applyUser(data.user)
      return data.user
    },
    [applyUser, queryClient],
  )

  const logout = useCallback(async () => {
    try {
      await logoutRequest()
    } finally {
      clearUser()
      // 로그아웃 후 남은 서버 상태 캐시를 제거해 다음 로그인 사용자에게 흔적이 남지 않게 한다.
      queryClient.clear()
      clearTrackedAiJobs()
      await clearScheduleQueue()
    }
  }, [clearUser, queryClient])

  // axios 인터셉터가 401을 감지하면 전역 이벤트로 알린다. 여기서 로그아웃 상태로 전환.
  useEffect(() => {
    const handleUnauthorized = () => clearUser()
    window.addEventListener(UNAUTHORIZED_EVENT, handleUnauthorized)
    return () => window.removeEventListener(UNAUTHORIZED_EVENT, handleUnauthorized)
  }, [clearUser])

  const value = useMemo(
    () => ({
      user,
      role: user?.role ?? null,
      // isSuperAdmin, managesAnySpace, canManageSpace(scopeKey) — 서버와 같은 규칙으로 계산한다.
      ...spaceAccessOf(user),
      isAuthenticated: Boolean(user),
      initializing,
      login,
      logout,
      refreshUser,
    }),
    [user, initializing, login, logout, refreshUser],
  )

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>
}

import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useAuth } from '@/hooks/useAuth'
import { ALL_SCOPE_KEY } from '@/shared/constants/enums'
import { qk } from '@/shared/api/queryKeys'
import {
  approveJoinRequest,
  cancelJoinRequest,
  createSpace,
  deleteSpace,
  fetchCompanySpaces,
  fetchJoinRequests,
  fetchSpaceMembers,
  fetchSpaces,
  putSpaceMember,
  rejectJoinRequest,
  removeSpaceMember,
  renameSpace,
  requestJoin,
  setSpaceHidden,
} from './api'

export function useSpaces(options) {
  return useQuery({ queryKey: qk.spaces.list, queryFn: fetchSpaces, ...options })
}

// 자료를 올리거나 일정을 공개할 수 있는 공간. 최고관리자의 목록에는 들어가지 않은 공간도 섞여 있다.
export function useReadableSpaces() {
  const query = useSpaces()
  return {
    ...query,
    data: (query.data ?? []).filter((space) => space.scopeKey === ALL_SCOPE_KEY || space.myRole),
  }
}

export function useManagedSpaces() {
  const query = useSpaces()
  return { ...query, data: (query.data ?? []).filter((space) => space.canManage) }
}

export function useSpaceMembers(scopeKey) {
  return useQuery({
    queryKey: qk.spaces.members(scopeKey),
    queryFn: () => fetchSpaceMembers(scopeKey),
    enabled: Boolean(scopeKey) && scopeKey !== ALL_SCOPE_KEY,
  })
}

export function useCompanySpaces() {
  return useQuery({ queryKey: qk.spaces.directory, queryFn: fetchCompanySpaces })
}

// 기다리는 들어가기 요청. 공간 관리자와 최고관리자만 본다.
export function useJoinRequests(scopeKey, { enabled = true } = {}) {
  return useQuery({
    queryKey: qk.spaces.joinRequests(scopeKey),
    queryFn: () => fetchJoinRequests(scopeKey),
    enabled: enabled && Boolean(scopeKey) && scopeKey !== ALL_SCOPE_KEY,
  })
}

// 공간에 들어가고 나가면 볼 수 있는 자료가 통째로 바뀐다. 예전에 받아 둔 목록을 남겨 두면
// 나간 공간의 자료가 화면에 계속 보이므로, 하나씩 고르지 않고 모두 다시 읽는다.
function useSpaceMutation(mutationFn) {
  const queryClient = useQueryClient()
  const { refreshUser } = useAuth()
  return useMutation({
    mutationFn,
    onSuccess: async () => {
      await refreshUser()
      await queryClient.invalidateQueries()
    },
  })
}

export const useCreateSpace = () => useSpaceMutation(createSpace)
export const useRenameSpace = () => useSpaceMutation(({ scopeKey, name }) => renameSpace(scopeKey, { name }))
export const useDeleteSpace = () => useSpaceMutation(deleteSpace)
export const usePutSpaceMember = () =>
  useSpaceMutation(({ scopeKey, userId, role }) => putSpaceMember(scopeKey, userId, role))
export const useRemoveSpaceMember = () =>
  useSpaceMutation(({ scopeKey, userId }) => removeSpaceMember(scopeKey, userId))
export const useSetSpaceHidden = () => useSpaceMutation(({ scopeKey, hidden }) => setSpaceHidden(scopeKey, hidden))
// 승인하면 구성원이 바뀌고, 요청·취소·거절은 메뉴 숫자가 바뀐다. 모두 다시 읽는다.
export const useRequestJoin = () => useSpaceMutation(({ scopeKey, reason }) => requestJoin(scopeKey, { reason }))
export const useCancelJoinRequest = () => useSpaceMutation(cancelJoinRequest)
export const useApproveJoinRequest = () => useSpaceMutation(approveJoinRequest)
export const useRejectJoinRequest = () => useSpaceMutation(rejectJoinRequest)

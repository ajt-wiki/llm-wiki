import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { qk } from '@/shared/api/queryKeys'
import {
  fetchWikiSpaces,
  fetchWikiCategories,
  fetchWikis,
  fetchWiki,
  fetchWikiChatMessages,
  sendWikiChatMessage,
} from './api'
import { appendToNewest, olderChatPage } from './chatPages'
import { storeChatReply } from './chatReply'

const CHAT_PAGE_SIZE = 30

export function useWikiSpaces() {
  return useQuery({
    queryKey: qk.wikis.spaces,
    queryFn: fetchWikiSpaces,
  })
}

export function useWikiCategories(scopeKey) {
  return useQuery({
    queryKey: qk.wikis.categories(scopeKey),
    queryFn: () => fetchWikiCategories(scopeKey),
    enabled: Boolean(scopeKey),
  })
}

export function useWikis(filters, { enabled = true } = {}) {
  return useQuery({
    queryKey: qk.wikis.list(filters),
    queryFn: () => fetchWikis(filters),
    enabled,
  })
}

export function useWiki(wikiId) {
  return useQuery({
    queryKey: qk.wikis.detail(wikiId),
    queryFn: () => fetchWiki(wikiId),
    enabled: Boolean(wikiId),
  })
}

// 그 공간의 관리자 전용(FR-WIKI-005). 화면(WikiPage)이 관리자에게만 이 패널을 그린다.
// 오래 쓴 공간은 대화가 길어 최근 쪽만 받고, 더 오래된 쪽은 누를 때 받는다(chatPages.js).
export function useWikiChatMessages(wikiId) {
  return useInfiniteQuery({
    queryKey: qk.wikis.chat(wikiId),
    queryFn: ({ pageParam }) => fetchWikiChatMessages(wikiId, { page: pageParam, size: CHAT_PAGE_SIZE }),
    initialPageParam: 1,
    getNextPageParam: olderChatPage,
    enabled: Boolean(wikiId),
  })
}

// 응답에 이미 수정 반영된 Wiki(updatedWiki)가 함께 오므로, 상세 캐시는 재조회 없이 바로 채운다.
//
// 관리자 메시지는 응답을 기다리지 않고 낙관적으로 먼저 그린다 — 왕복 지연 동안 화면에
// 아무것도 안 뜨면 사용자가 입력이 씹혔다고 오해한다. 실패하면 그 임시 메시지만 걷어낸다.
//
// 보낼 위키는 훅이 아니라 보낼 때 받는다. 훅에 묶으면 답을 기다리는 사이 다른 위키로 옮겼을 때 답이 그 위키의
// 캐시에 들어간다(useMutation 은 진행 중인 요청의 콜백도 최신 렌더의 것으로 바꾼다).
export function useSendWikiChatMessage() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: ({ wikiId, content }) => sendWikiChatMessage(wikiId, content),
    onMutate: async ({ wikiId, content }) => {
      const chatKey = qk.wikis.chat(wikiId)
      await queryClient.cancelQueries({ queryKey: chatKey })
      const previousMessages = queryClient.getQueryData(chatKey)
      const optimisticMessage = {
        messageId: `optimistic-${Date.now()}`,
        senderType: 'admin',
        content,
        createdAt: new Date().toISOString(),
      }
      queryClient.setQueryData(chatKey, (current) => appendToNewest(current, optimisticMessage))
      return { previousMessages }
    },
    onError: (error, { wikiId }, context) => {
      const chatKey = qk.wikis.chat(wikiId)
      if (context?.previousMessages) queryClient.setQueryData(chatKey, context.previousMessages)
      else queryClient.invalidateQueries({ queryKey: chatKey })
    },
    onSuccess: (reply, { wikiId }) => storeChatReply(queryClient, wikiId, reply),
  })
}

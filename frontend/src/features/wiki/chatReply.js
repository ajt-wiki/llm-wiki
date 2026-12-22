import { hashKey } from '@tanstack/react-query'
import { qk } from '@/shared/api/queryKeys'

/**
 * 관리자 대화의 답을 캐시에 넣는다. sentTo 는 지시를 보낸 위키다. 답을 기다리는 사이 다른 위키로 옮겨 갔을 수 있어
 * 지금 보는 위키로 짐작하지 않는다.
 *
 * 지시 하나가 여러 위키를 고치거나 지울 수 있고 대화도 공간이 함께 보므로, 나머지 위키 정보는 모두 다시 받게 한다.
 */
export function storeChatReply(queryClient, sentTo, reply) {
  const detailKey = qk.wikis.detail(sentTo)
  if (reply.updatedWiki) queryClient.setQueryData(detailKey, reply.updatedWiki)
  else queryClient.removeQueries({ queryKey: detailKey })
  queryClient.invalidateQueries({
    queryKey: qk.wikis.all,
    predicate: (query) => query.queryHash !== hashKey(detailKey),
  })
}

/** 지시를 보낸 위키가 지워졌으면 옮겨 갈 주소. 다른 위키에 합쳐졌으면 그 위키로 간다. 그대로 있으면 null. */
export function pathAfterDeletion(reply) {
  if (reply.updatedWiki) return null
  return reply.agentMessage.wikiId ? `/wiki/${reply.agentMessage.wikiId}` : '/wiki'
}

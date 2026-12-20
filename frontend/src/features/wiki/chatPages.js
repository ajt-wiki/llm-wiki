// 관리자 대화는 쪽으로 나눠 받는다. 1쪽이 가장 최근이고, 한 쪽 안에서는 오래된 것부터 시간순이다.

/** 받은 쪽들을 화면 순서(오래된 것 → 최근)로 잇는다. 그사이 새 말이 생겨 쪽 경계가 밀리면 겹친 말은 한 번만 둔다. */
export function chatTimeline(data) {
  const seen = new Set()
  const messages = []
  for (const page of [...(data?.pages ?? [])].reverse()) {
    for (const message of page.items ?? []) {
      if (seen.has(message.messageId)) continue
      seen.add(message.messageId)
      messages.push(message)
    }
  }
  return messages
}

/** 더 오래된 쪽이 남았으면 그 쪽 번호. */
export function olderChatPage(lastPage) {
  return lastPage && lastPage.page < lastPage.totalPages ? lastPage.page + 1 : undefined
}

/** 보낸 말을 가장 최근 쪽 끝에 붙인 새 값. 응답을 기다리는 동안 먼저 그린다. */
export function appendToNewest(data, message) {
  if (!data?.pages?.length) {
    return { pages: [{ items: [message], page: 1, size: 1, totalCount: 1, totalPages: 1 }], pageParams: [1] }
  }
  const [newest, ...older] = data.pages
  return { ...data, pages: [{ ...newest, items: [...newest.items, message] }, ...older] }
}

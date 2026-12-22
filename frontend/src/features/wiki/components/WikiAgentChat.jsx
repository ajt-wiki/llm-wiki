import { useEffect, useLayoutEffect, useReducer, useRef } from 'react'
import { useNavigate } from 'react-router-dom'
import { FileText, Send } from 'lucide-react'
import { Button } from '@/components/ui'
import LoadError from '@/components/ui/LoadError'
import { cn } from '@/shared/lib/cn'
import { dayTimeLabel } from '@/shared/lib/dateLabel'
import { composerReducer, emptyComposer } from '../chatComposer'
import { chatTimeline } from '../chatPages'
import { pathAfterDeletion } from '../chatReply'
import { useSendWikiChatMessage, useWiki, useWikiChatMessages, useWikiSpaces } from '../queries'
import ChatMarkdown from './ChatMarkdown'

// 지금 열려 있는 위키가 실제로 속한 공간을 그대로 보여준다.
//
// 사이드바의 "공간" 드롭다운으로 짐작하게 두지 않는다 — 검색 결과·관련 위키 링크·직접
// 진입처럼 드롭다운을 거치지 않는 경로가 많아서, 드롭다운 상태와 실제로 열린 위키의
// scope가 항상 같다는 보장이 없다. 이 채팅은 같은 scope의 위키를 넘나들며 이어지므로
// (S15P11B106-220), "지금 어느 방에 들어와 있는지"를 위키 자신의 scopeKey로 고정해 보여준다.
function useScopeLabel(wikiId) {
  const { data: wiki } = useWiki(wikiId)
  const { data: spaces = [] } = useWikiSpaces()
  if (!wiki) return null
  const space = spaces.find((item) => item.scopeKey === wiki.scopeKey)
  return space?.name ?? wiki.scopeKey
}

// 에이전트 메시지가 실제로 바꾼 위키로 가는 태그(S15P11B106-243).
// 대화는 scope 전체를 넘나들 수 있어 지금 보고 있는 위키와 다를 수 있다 — 눌러서 바로 이동한다.
function WikiLinkTag({ wikiId, wikiTitle, currentWikiId }) {
  const navigate = useNavigate()
  if (!wikiId) return null
  const isCurrent = wikiId === currentWikiId
  return (
    <button
      type="button"
      onClick={() => navigate(`/wiki/${wikiId}`)}
      disabled={isCurrent}
      className={cn(
        'mt-1.5 inline-flex max-w-full items-center gap-1 rounded-full border px-2.5 py-1 text-xs font-medium transition-colors',
        isCurrent
          ? 'cursor-default border-slate-200 text-slate-600'
          : 'border-primary-200 bg-white text-primary-700 hover:bg-primary-50',
      )}
    >
      <FileText className="size-3 shrink-0" />
      <span className="truncate">{wikiTitle ?? '위키'}</span>
    </button>
  )
}

// titled: 서랍에 담을 때는 서랍이 제목을 적으므로 끈다.
export default function WikiAgentChat({ wikiId, titled = true }) {
  const [{ content, error }, dispatch] = useReducer(composerReducer, emptyComposer)
  const listRef = useRef(null)
  const chat = useWikiChatMessages(wikiId)
  const { isLoading, hasNextPage, isFetchingNextPage } = chat
  const messages = chatTimeline(chat.data)
  const sendMutation = useSendWikiChatMessage()
  const navigate = useNavigate()
  const viewedWikiId = useRef(wikiId)
  useEffect(() => {
    viewedWikiId.current = wikiId
  }, [wikiId])
  const sending = sendMutation.isPending
  const scopeLabel = useScopeLabel(wikiId)
  const lastMessageId = messages.at(-1)?.messageId

  // 새 말이 붙을 때만 맨 아래로 내린다. 이전 대화를 위에 불러올 때 내리면 읽으려던 곳을 놓친다.
  useEffect(() => {
    if (listRef.current) listRef.current.scrollTop = listRef.current.scrollHeight
  }, [lastMessageId, sending])

  // 이전 대화를 위에 붙인 뒤에도 보던 말이 그 자리에 있게 한다.
  const keptFromBottom = useRef(null)
  useLayoutEffect(() => {
    const list = listRef.current
    if (!list || keptFromBottom.current === null || isFetchingNextPage) return
    list.scrollTop = list.scrollHeight - keptFromBottom.current
    keptFromBottom.current = null
  }, [chat.data, isFetchingNextPage])

  function loadOlder() {
    if (listRef.current) keptFromBottom.current = listRef.current.scrollHeight - listRef.current.scrollTop
    chat.fetchNextPage()
  }

  function handleSend() {
    const trimmed = content.trim()
    if (!trimmed || sending) return
    dispatch({ type: 'sent' })
    sendMutation.mutate({ wikiId, content: trimmed }, {
      onSuccess: (reply) => {
        const path = pathAfterDeletion(reply)
        // 답을 기다리는 사이 이미 다른 위키로 옮겨 갔으면 그대로 둔다.
        if (path && viewedWikiId.current === wikiId) navigate(path, { replace: true })
      },
      onError: (failure) => dispatch({ type: 'failed', content, error: failure }),
    })
  }

  return (
    <div className="flex min-h-0 min-w-0 flex-1 flex-col">
      <header className={cn('shrink-0', titled ? 'px-[18px] pt-[18px]' : 'px-4 pt-1')}>
        {titled && <h2 className="text-[0.9375rem] font-bold text-slate-900">AI로 고치기</h2>}
        <p className="mt-0.5 text-xs leading-5 text-slate-600">
          말한 대로 위키를 고치고 바로 반영합니다.
          {scopeLabel && <span className="block">대화는 {scopeLabel} 관리자가 함께 봅니다.</span>}
        </p>
      </header>

      <div ref={listRef} className="thin-scroll flex flex-1 flex-col gap-3 overflow-y-auto p-[18px]">
        {hasNextPage && (
          <Button variant="ghost" size="sm" onClick={loadOlder} loading={isFetchingNextPage} className="self-center">
            이전 대화 보기
          </Button>
        )}
        {isLoading ? (
          <div className="animate-pulse space-y-3" aria-label="불러오는 중">
            <div className="ml-auto h-10 w-2/3 rounded-xl bg-slate-100" />
            <div className="h-16 w-4/5 rounded-xl bg-slate-100" />
          </div>
        ) : !chat.data && chat.isError ? (
          <LoadError compact error={chat.error} onRetry={chat.refetch} title="지난 대화를 불러오지 못했습니다." />
        ) : messages.length === 0 ? (
          <p className="text-sm leading-6 text-slate-500">
            예: 「신청 기한을 3일 전에서 5일 전으로 바꿔 줘」, 「반차 설명을 표로 정리해 줘」
          </p>
        ) : (
          messages.map((message) => {
            const agent = message.senderType === 'agent'
            return (
              <div key={message.messageId} className={cn('max-w-[88%]', agent ? 'self-start' : 'self-end')}>
                <div
                  className={cn(
                    'rounded-xl px-3.5 py-2.5 text-sm',
                    agent
                      ? 'rounded-bl-[3px] border border-slate-200 bg-white text-slate-900'
                      : 'rounded-br-[3px] bg-primary-600 text-white',
                  )}
                >
                  <ChatMarkdown markdown={message.content} tone={agent ? 'agent' : 'admin'} />
                </div>
                {agent && (
                  <WikiLinkTag
                    wikiId={message.wikiId}
                    wikiTitle={message.wikiTitle}
                    currentWikiId={wikiId}
                  />
                )}
                <span className={cn('mt-1 block text-xs text-slate-500', !agent && 'text-right')}>
                  {dayTimeLabel(message.createdAt)}
                </span>
              </div>
            )
          })
        )}

        {sending && (
          <p className="self-start rounded-xl rounded-bl-[3px] border border-slate-200 bg-white px-3.5 py-2.5 text-sm text-slate-500" aria-live="polite">
            고치는 중입니다…
          </p>
        )}
      </div>

      {error && (
        <p role="alert" className="mx-4 mb-2 shrink-0 rounded-lg border border-rose-200 bg-rose-50 px-3 py-2 text-xs leading-5 text-rose-700">
          {error}
        </p>
      )}
      <div className="flex shrink-0 items-end gap-2 px-4 pb-4">
        <textarea
          value={content}
          onChange={(event) => dispatch({ type: 'typed', content: event.target.value })}
          onKeyDown={(event) => {
            if (event.key === 'Enter' && !event.shiftKey && !event.nativeEvent.isComposing) {
              event.preventDefault()
              handleSend()
            }
          }}
          rows={1}
          aria-label="고칠 내용"
          placeholder="고칠 내용 쓰기"
          disabled={sending}
          className="field-sizing-content max-h-40 min-h-10 min-w-0 flex-1 resize-none rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm leading-[1.375rem] outline-none focus:border-primary-600 focus:shadow-[0_0_0_3px_var(--color-primary-100)] disabled:opacity-60"
        />
        <Button
          variant="primary"
          onClick={handleSend}
          loading={sending}
          disabled={!content.trim()}
          className="size-10 shrink-0 p-0"
          aria-label="보내기"
        >
          {!sending && <Send className="size-[18px]" />}
        </Button>
      </div>
    </div>
  )
}

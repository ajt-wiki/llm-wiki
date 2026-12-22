import { useEffect, useRef, useState } from 'react'
import { useMutation } from '@tanstack/react-query'
import { Link } from 'react-router-dom'
import { ArrowUpRight, Send, Sparkles, X } from 'lucide-react'
import { useDialog } from '@/components/ui/useDialog'
import ColumnResizer from '@/features/wiki/components/ColumnResizer'
import ChatMarkdown from '@/features/wiki/components/ChatMarkdown'
import SourceDocuments from '@/features/wiki/components/SourceDocuments'
import { draftFromQuestion, inquiryDraftState } from '@/features/inquiry/inquiryDraft'
import { askQuestion, fetchQuestionHistory } from '../api'
import { questionBehindLastAnswer } from '../askPerson'
import { isConversationGone } from '../conversation'
import { failedAnswerMessage } from '../failedAnswer'
import ChatWikiFallback from './ChatWikiFallback'

// 대화창 폭(px). 최소 390, 최대 화면 절반(50vw). 조정값은 localStorage로 유지한다.
// 패널이 우측에 고정돼 있어 왼쪽 가장자리 손잡이를 왼쪽으로 끌면 넓어진다(ColumnResizer invert).
const MIN_WIDTH = 390
const WIDTH_STORAGE_KEY = 'chat-assistant-width'
// 진행 중인 대화의 id. 이것만 남기고 대화 내용은 저장하지 않는다 — 내용까지 브라우저에
// 두면 같은 기기에서 계정을 바꿨을 때 남의 대화가 보인다. id 만 남기면 이력은 서버에서
// 받아 오고, 서버는 본인 질문만 돌려주므로 다른 계정의 id 로는 아무것도 오지 않는다.
const CONVERSATION_STORAGE_KEY = 'chat-assistant-conversation'
const maxWidth = () => Math.max(MIN_WIDTH, Math.floor(window.innerWidth / 2))
const clampWidth = (value) => Math.min(Math.max(value, MIN_WIDTH), maxWidth())

const WELCOME_MESSAGE = {
  id: 'welcome',
  role: 'assistant',
  content: '회사 위키와 일정에 대해 궁금한 것을 물어보세요.',
  sources: [],
}

// 위키 출처는 그 위키로 넘어가고, 아래에 그 위키가 기댄 원본 문서를 둔다(누르면 미리 보고 내려받는다).
// 원본 문서는 방금 받은 답에만 온다 — 지난 대화 이력(`QuestionSourceResponse`)에는 없다.
// 일정은 사원이 볼 상세 경로가 없어(admin/schedules 뿐) 링크로 만들지 않고 표시만 한다.
function SourceCard({ source, onNavigate }) {
  const isWiki = source.type === 'wiki' && source.wikiId
  const body = (
    <span className="flex w-full items-center justify-between gap-2 px-3 py-2 text-left">
      <span>
        <span className="block text-xs font-semibold text-primary-700">{source.title}</span>
        <span className="text-xs text-slate-600">{source.type === 'wiki' ? '위키 출처' : '일정 출처'}</span>
      </span>
      {isWiki && <ArrowUpRight className="size-3.5 shrink-0 text-slate-500" />}
    </span>
  )
  const shell = 'mt-2 block overflow-hidden rounded-lg border border-primary-100 bg-primary-50/60'
  if (!isWiki) return <div className={shell}>{body}</div>
  return (
    <div className={shell}>
      <Link to={`/wiki/${source.wikiId}`} onClick={onNavigate}
            className="focus-ring block transition hover:bg-primary-50">
        {body}
      </Link>
      <SourceDocuments documents={source.evidenceDocuments} className="px-3 pb-2" />
    </div>
  )
}

export function MessageBubble({ message, askedQuestion, onNavigate }) {
  const mine = message.role === 'user'
  return (
    <div className={`flex flex-col ${mine ? 'items-end' : 'items-start'}`}>
      <div className={`max-w-[88%] rounded-xl px-3.5 py-2.5 text-sm leading-6 ${mine ? 'rounded-br-sm bg-primary-600 text-white' : 'rounded-bl-sm border border-slate-200 bg-white text-slate-900'}`}>
        <ChatMarkdown markdown={message.content} tone={mine ? 'admin' : 'agent'} />
        {/* 지워진 자료는 번호 없이 오므로 번호를 key로 쓰면 겹친다. 순서는 바뀌지 않는다. */}
        {message.sources?.map((source, index) => <SourceCard key={index} source={source} onNavigate={onNavigate} />)}
        {message.wikiFallbackKeyword && <ChatWikiFallback keyword={message.wikiFallbackKeyword} onNavigate={onNavigate} />}
      </div>
      {/* 마지막 답에만 단다. 물은 말을 채워 넘겨 다시 적지 않게 한다. */}
      {askedQuestion && (
        <p className="mt-1.5 px-1 text-xs text-slate-500">
          답이 부족하면{' '}
          <Link
            to="/inquiries/new"
            state={inquiryDraftState(draftFromQuestion(askedQuestion))}
            onClick={onNavigate}
            className="focus-ring rounded-sm font-semibold text-primary-700 hover:underline"
          >
            담당자에게 문의하기
          </Link>
        </p>
      )}
    </div>
  )
}

export default function ChatAssistant() {
  const messagesEndRef = useRef(null)
  const [open, setOpen] = useState(false)
  const panelRef = useDialog({ open, onClose: () => setOpen(false) })
  const [question, setQuestion] = useState('')
  const [conversationId, setConversationId] = useState(
    () => globalThis.localStorage?.getItem(CONVERSATION_STORAGE_KEY) || null,
  )
  const [messages, setMessages] = useState([WELCOME_MESSAGE])
  const [width, setWidth] = useState(() => {
    const stored = Number(globalThis.localStorage?.getItem(WIDTH_STORAGE_KEY))
    return clampWidth(Number.isFinite(stored) && stored > 0 ? stored : MIN_WIDTH)
  })
  const widthRef = useRef(width)
  widthRef.current = width
  const persistWidth = (value) => globalThis.localStorage?.setItem(WIDTH_STORAGE_KEY, String(value))

  // 지난 대화를 더 불러올 필요가 없는지. 이미 불러왔거나, 여기서 새 답을 받아 화면이 서버 이력보다 자세할 때 참이다
  // (원본 문서 단추는 방금 받은 답에만 온다).
  const restoredRef = useRef(false)
  const mutation = useMutation({
    mutationFn: (text) => askQuestion(text, conversationId),
    onSuccess: (data) => {
      restoredRef.current = true
      setConversationId(data.conversationId)
      if (data.conversationId) {
        globalThis.localStorage?.setItem(CONVERSATION_STORAGE_KEY, data.conversationId)
      }
      setMessages((current) => [...current, {
        id: data.questionId,
        role: 'assistant',
        content: data.answer,
        sources: data.sources ?? [],
      }])
    },
    onError: (error, text) => {
      setMessages((current) => [...current, failedAnswerMessage(error, text)])
    },
  })

  useEffect(() => {
    messagesEndRef.current?.scrollIntoView({ behavior: 'smooth' })
  }, [messages, mutation.isPending])

  // 새로고침하면 컴포넌트 상태가 초기화돼 대화가 사라져 보였다. 저장해 둔 대화 id 로
  // 서버에서 이력을 받아 복원한다. 실패해도 조용히 넘어간다 — 이력을 못
  // 불러온 것 때문에 질문 자체를 막을 이유는 없다.
  useEffect(() => {
    if (!open || restoredRef.current || !conversationId) return
    let cancelled = false
    fetchQuestionHistory({ conversationId, size: 50 })
      .then((data) => {
        const items = data?.items ?? []
        if (cancelled || restoredRef.current) return
        restoredRef.current = true
        // 0건이면 남의 대화이거나 사라진 대화다. 그대로 두면 다음 질문이 이 id 를 실어
        // 보내고 서버가 404 를 낸다(다른 사용자의 대화는 존재를 숨기려 404). 지우고
        // 새 대화로 시작한다.
        if (items.length === 0) {
          globalThis.localStorage?.removeItem(CONVERSATION_STORAGE_KEY)
          setConversationId(null)
          return
        }
        const restored = items
          .slice()
          .sort((a, b) => new Date(a.createdAt) - new Date(b.createdAt))
          .flatMap((item) => {
            const turn = [{ id: `q-${item.questionId}`, role: 'user', content: item.question, sources: [] }]
            if (item.answer) {
              turn.push({
                id: item.questionId,
                role: 'assistant',
                content: item.answer,
                sources: item.sources ?? [],
              })
            }
            return turn
          })
        // 불러오는 사이 보낸 질문은 지난 대화 뒤에 그대로 둔다.
        setMessages(([welcome, ...asked]) => [welcome, ...restored, ...asked])
      })
      .catch((error) => {
        // 잠깐 못 불러온 것이면 대화는 그대로 두고, 창을 다시 열 때 또 불러 본다.
        if (cancelled || !isConversationGone(error)) return
        globalThis.localStorage?.removeItem(CONVERSATION_STORAGE_KEY)
        setConversationId(null)
      })
    return () => { cancelled = true }
  }, [open, conversationId])

  // 앞의 대화가 이어지면 다른 주제를 물어도 앞의 내용을 섞어 답한다.
  const startOver = () => {
    globalThis.localStorage?.removeItem(CONVERSATION_STORAGE_KEY)
    setConversationId(null)
    setMessages([WELCOME_MESSAGE])
  }

  const lastAnswer = mutation.isPending ? null : questionBehindLastAnswer(messages)

  const submit = () => {
    const text = question.trim()
    if (!text || mutation.isPending) return
    setMessages((current) => [...current, { id: `user-${Date.now()}`, role: 'user', content: text, sources: [] }])
    setQuestion('')
    mutation.mutate(text)
  }

  return (
    <>
      <button
        type="button"
        onClick={() => setOpen(true)}
        aria-label="AI와 대화하기"
        aria-expanded={open}
        className="focus-ring flex h-9 shrink-0 items-center gap-1.5 rounded-lg px-2 text-sm font-semibold text-primary-700 transition-colors hover:bg-primary-50"
      >
        <Sparkles className="size-[18px]" />
        <span className="hidden xl:inline">AI와 대화</span>
      </button>

      <div
        aria-hidden="true"
        onClick={() => setOpen(false)}
        className={`fixed inset-0 z-40 bg-slate-900/25 backdrop-blur-[1px] transition-opacity duration-300 ${open ? 'pointer-events-auto opacity-100' : 'pointer-events-none opacity-0'}`}
      />

      <aside
        ref={panelRef}
        role="dialog"
        aria-modal="true"
        aria-label="AI와 대화"
        tabIndex={-1}
        // 닫혀 있을 때 화면 밖의 입력칸으로 초점이 넘어가지 않게 한다.
        inert={!open}
        style={{ width }}
        className={`fixed bottom-4 right-4 top-4 z-50 flex max-w-[calc(100vw-2rem)] flex-col overflow-hidden rounded-xl border border-slate-200 bg-ground outline-none transition-transform duration-300 ease-out motion-reduce:transition-none md:max-w-[50vw] ${open ? 'translate-x-0 shadow-2xl' : 'translate-x-[calc(100%+2rem)]'}`}
      >
        <ColumnResizer
          label="대화창 폭"
          value={width}
          min={MIN_WIDTH}
          max={maxWidth()}
          invert
          onChange={(next) => setWidth(clampWidth(next))}
          onCommit={() => persistWidth(widthRef.current)}
          onReset={() => { setWidth(MIN_WIDTH); persistWidth(MIN_WIDTH) }}
          className="absolute inset-y-0 left-0 z-10"
        />
        <header className="flex h-[60px] shrink-0 items-center gap-3 border-b border-slate-200 px-5">
          <div className="min-w-0 flex-1">
            <h2 className="font-bold text-slate-900">AI와 대화</h2>
            <p className="text-xs text-slate-500">회사 위키와 일정을 보고 답합니다</p>
          </div>
          {messages.length > 1 && (
            <button type="button" onClick={startOver} disabled={mutation.isPending} className="focus-ring rounded-lg px-2 py-1.5 text-sm font-medium text-slate-600 hover:bg-slate-100 hover:text-slate-900 disabled:opacity-50">
              새 대화
            </button>
          )}
          <button type="button" onClick={() => setOpen(false)} className="focus-ring -mr-2 rounded-lg p-2 text-slate-500 hover:bg-slate-100 hover:text-slate-900" aria-label="AI 대화 닫기"><X className="size-4" /></button>
        </header>

        <div className="flex-1 space-y-4 overflow-y-auto p-5">
          {/* 출처를 누르면 위키로 넘어간다. 패널이 z-50 으로 화면을 덮고 있어 닫아 주지
              않으면 넘어간 위키가 가려진다. */}
          {messages.map((message) => (
            <MessageBubble
              key={message.id}
              message={message}
              askedQuestion={lastAnswer?.answerId === message.id ? lastAnswer.question : null}
              onNavigate={() => setOpen(false)}
            />
          ))}
          {mutation.isPending && (
            <div role="status" className="flex items-center gap-2 text-sm text-slate-600">
              <span aria-hidden="true" className="flex gap-1"><i className="size-1.5 animate-bounce rounded-full bg-slate-400" /><i className="size-1.5 animate-bounce rounded-full bg-slate-400 [animation-delay:120ms]" /><i className="size-1.5 animate-bounce rounded-full bg-slate-400 [animation-delay:240ms]" /></span>
              답을 찾고 있습니다
            </div>
          )}
          <div ref={messagesEndRef} />
        </div>
        <div className="border-t border-slate-200 bg-white p-4">
          <div className="flex gap-2">
            <input
              value={question}
              onChange={(event) => setQuestion(event.target.value)}
              onKeyDown={(event) => { if (event.key === 'Enter' && !event.shiftKey && !event.nativeEvent.isComposing) { event.preventDefault(); submit() } }}
              aria-label="물어볼 내용"
              placeholder="물어볼 내용 쓰기"
              className="h-10 min-w-0 flex-1 rounded-lg border border-slate-300 bg-white px-3 text-sm outline-none focus:border-primary-600 focus:shadow-[0_0_0_3px_var(--color-primary-100)]"
            />
            <button type="button" onClick={submit} disabled={!question.trim() || mutation.isPending} className="focus-ring flex size-10 shrink-0 items-center justify-center rounded-lg bg-primary-600 text-white disabled:bg-primary-300" aria-label="질문 보내기"><Send className="size-[18px]" /></button>
          </div>
        </div>
      </aside>
    </>
  )
}

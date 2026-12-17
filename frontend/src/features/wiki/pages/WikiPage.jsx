import { useCallback, useEffect, useRef, useState } from 'react'
import { useNavigate, useParams } from 'react-router-dom'
import { PanelLeft, Sparkles, X } from 'lucide-react'
import { Button, EmptyState } from '@/components/ui'
import { cn } from '@/shared/lib/cn'
import { useAuth } from '@/hooks/useAuth'
import WikiNavSidebar from '../components/WikiNavSidebar'
import WikiDetail from '../components/WikiDetail'
import WikiAgentChat from '../components/WikiAgentChat'
import ColumnResizer from '../components/ColumnResizer'
import { CHAT, TREE, clampWidth, loadWidth, saveWidth } from '../panelWidths'
import { useWiki } from '../queries'

// 위키 화면. 왼쪽에 위키 목록, 가운데에 본문, 오른쪽에 AI로 고치기(그 공간의 관리자에게만).
//
// 세 열을 카드로 띄우지 않고 세로선으로만 나눈다 — 읽는 화면에서 상자와 여백이 본문보다
// 먼저 눈에 들어오면 안 된다. 세로선을 끌면 폭이 바뀐다(ColumnResizer 가 선 위에 겹쳐 있다).
//
// **좁아질 때 접히는 순서는 자주 쓰는 것이 가장 늦다.**
//   1120px~     목록 · 본문 · AI로 고치기 세 열
//   780~1119    목록 · 본문, AI로 고치기는 서랍
//   ~779        본문만, 목록과 AI로 고치기 둘 다 서랍
// 창 폭이 아니라 **이 화면에 남은 폭**으로 정한다(`@container`). 왼쪽 메뉴를 펴고 접을 때마다
// 본문에 남는 폭이 달라지기 때문이다.

// 좁은 화면용 서랍. 화면을 덮되 바깥이나 Esc 로 닫힌다.
function Drawer({ open, onClose, side, title, width = 'w-[min(20rem,88vw)]', children }) {
  useEffect(() => {
    if (!open) return
    const onKey = (event) => {
      if (event.key === 'Escape') onClose()
    }
    document.addEventListener('keydown', onKey)
    return () => document.removeEventListener('keydown', onKey)
  }, [open, onClose])

  if (!open) return null

  return (
    <div className="fixed inset-0 z-40">
      <button
        type="button"
        aria-label="닫기"
        onClick={onClose}
        className="absolute inset-0 bg-slate-900/30"
      />
      <div
        role="dialog"
        aria-label={title}
        className={`absolute inset-y-0 flex flex-col bg-ground pt-3 shadow-xl ${width} ${
          side === 'left' ? 'left-0' : 'right-0'
        }`}
      >
        <div className="flex shrink-0 items-center justify-between px-4">
          <span className="text-sm font-bold text-slate-800">{title}</span>
          <button
            type="button"
            onClick={onClose}
            aria-label="닫기"
            className="focus-ring rounded-lg p-1 text-slate-500 transition-colors hover:bg-white"
          >
            <X className="size-4" />
          </button>
        </div>
        <div className="flex min-h-0 flex-1 flex-col">{children}</div>
      </div>
    </div>
  )
}

export default function WikiPage() {
  const { wikiId } = useParams()
  const navigate = useNavigate()
  const { canManageSpace } = useAuth()

  // 보는 것은 들어가 있으면 되지만, AI로 고치는 것은 그 공간의 관리자만 한다.
  const { data: wiki } = useWiki(wikiId)
  const canManageChat = Boolean(wiki) && canManageSpace(wiki.scopeKey)

  const [treeOpen, setTreeOpen] = useState(false)
  const [chatOpen, setChatOpen] = useState(false)

  // 열 폭은 사용자가 열 사이 여백을 끌어 정한다. 저장된 값으로 시작한다.
  const rowRef = useRef(null)
  const treeRef = useRef(null)
  const chatRef = useRef(null)
  const [treeWidth, setTreeWidth] = useState(() => loadWidth(TREE))
  const [chatWidth, setChatWidth] = useState(() => loadWidth(CHAT))

  // 이 열과 본문이 나눠 쓸 수 있는 폭. **반대쪽 열의 실제 렌더 폭을 읽는다** — 그 열이
  // 좁은 화면에서 숨어 있으면 `offsetWidth` 가 0 이라, 어느 폭에서 열이 서는지를 자바스크립트가
  // 다시 알 필요가 없다(CSS 와 브레이크포인트가 두 군데로 갈라지지 않는다).
  const availableFor = useCallback((otherRef) => {
    const row = rowRef.current
    if (!row) return undefined
    const other = otherRef.current?.offsetWidth ?? 0
    return row.clientWidth - other
  }, [])

  const resizeTree = useCallback(
    (next) => setTreeWidth(clampWidth(TREE, next, availableFor(chatRef))),
    [availableFor],
  )
  const resizeChat = useCallback(
    (next) => setChatWidth(clampWidth(CHAT, next, availableFor(treeRef))),
    [availableFor],
  )

  // 창이 좁아지면 저장된 폭이 본문 최소 폭을 침범할 수 있다. 그때는 줄이되 **저장하지는
  // 않는다** — 창을 다시 넓히면 사용자가 정한 폭으로 돌아와야 한다.
  useEffect(() => {
    const row = rowRef.current
    if (!row || typeof ResizeObserver === 'undefined') return
    const observer = new ResizeObserver(() => {
      setTreeWidth((current) => clampWidth(TREE, current, availableFor(chatRef)))
      setChatWidth((current) => clampWidth(CHAT, current, availableFor(treeRef)))
    })
    observer.observe(row)
    return () => observer.disconnect()
  }, [availableFor])

  // 위키를 바꾸면 서랍을 닫는다 — 열어둔 채로 두면 방금 고른 문서를 가린다.
  useEffect(() => {
    setTreeOpen(false)
    setChatOpen(false)
  }, [wikiId])

  const selectWiki = useCallback(
    (id) => {
      navigate(`/wiki/${id}`)
      setTreeOpen(false)
    },
    [navigate],
  )

  const tree = <WikiNavSidebar selectedWikiId={wikiId} onSelectWiki={selectWiki} />
  const chat = wikiId && canManageChat ? <WikiAgentChat wikiId={wikiId} /> : null

  return (
    <div className="@container h-full">
      <div ref={rowRef} className="flex h-full min-h-0 items-stretch">
      <div
        ref={treeRef}
        className="hidden shrink-0 border-r border-slate-200 @min-[780px]:flex"
        style={{ width: treeWidth }}
      >
        {tree}
      </div>
      <ColumnResizer
        label="위키 목록 폭"
        value={treeWidth}
        min={TREE.min}
        max={TREE.max}
        onChange={resizeTree}
        onCommit={() => saveWidth(TREE, treeWidth)}
        onReset={() => {
          resizeTree(TREE.default)
          saveWidth(TREE, TREE.default)
        }}
        className="z-10 -mx-1.5 hidden @min-[780px]:flex"
      />

      <section className="thin-scroll relative min-w-0 flex-1 overflow-y-auto bg-white">
        <div className="mx-auto max-w-[880px] px-5 pt-6 pb-12 sm:px-11 sm:pt-[30px]">
          <div className={cn('mb-4 flex gap-2', chat ? '@min-[1120px]:hidden' : '@min-[780px]:hidden')}>
            <Button variant="outline" size="sm" onClick={() => setTreeOpen(true)} className="@min-[780px]:hidden">
              <PanelLeft className="size-4" />
              위키 목록
            </Button>
            {chat && (
              <Button variant="outline" size="sm" onClick={() => setChatOpen(true)}>
                <Sparkles className="size-4" />
                AI로 고치기
              </Button>
            )}
          </div>
          {wikiId ? (
            <WikiDetail key={wikiId} wikiId={wikiId} />
          ) : (
            <EmptyState
              title="아직 볼 위키가 없습니다"
              description="이 공간에 자료를 올리면 AI가 읽고 위키로 정리합니다. 다른 공간의 위키는 왼쪽에서 공간을 바꿔 볼 수 있습니다."
            />
          )}
        </div>
      </section>

      {chat && (
        <>
          <ColumnResizer
            label="AI로 고치기 폭"
            value={chatWidth}
            min={CHAT.min}
            max={CHAT.max}
            invert
            onChange={resizeChat}
            onCommit={() => saveWidth(CHAT, chatWidth)}
            onReset={() => {
              resizeChat(CHAT.default)
              saveWidth(CHAT, CHAT.default)
            }}
            className="z-10 -mx-1.5 hidden @min-[1120px]:flex"
          />
          <div
            ref={chatRef}
            className="hidden shrink-0 border-l border-slate-200 @min-[1120px]:flex"
            style={{ width: chatWidth }}
          >
            {chat}
          </div>
        </>
      )}

      </div>

      {/* 서랍은 화면 전체를 덮어야 하므로 열들을 담은 상자 바깥에 둔다. */}
      <Drawer open={treeOpen} onClose={() => setTreeOpen(false)} side="left" title="위키 목록">
        {tree}
      </Drawer>
      <Drawer
        open={chatOpen}
        onClose={() => setChatOpen(false)}
        side="right"
        title="AI로 고치기"
        width="w-[min(26rem,92vw)]"
      >
        {chat}
      </Drawer>
    </div>
  )
}

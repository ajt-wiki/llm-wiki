import { useEffect, useRef, useState } from 'react'
import { Link } from 'react-router-dom'
import { Download, ListOrdered, MessageSquare, Network, Sparkles } from 'lucide-react'
import { useToast } from '@/components/ui'
import { draftFromWiki, inquiryDraftState } from '@/features/inquiry/inquiryDraft'
import { dayLabel } from '@/shared/lib/dateLabel'
import { fetchWikiFile } from '../api'
import WikiTocList from './WikiTocList'

// 제목 아래 한 줄. 왼쪽은 언제 바뀌었고 무엇을 근거로 하는지, 오른쪽은 목차·관계·문의·내려받기다.
// 본문을 내려도 위에 남는다(`sticky`) — 긴 규정에서 목차로 다른 절에 건너뛸 수 있어야 한다.
export default function WikiArticleBar({ wiki, headings, onShowSources, onShowRelations, onEdit }) {
  const toast = useToast()
  const tocRef = useRef(null)
  const barRef = useRef(null)
  const [downloading, setDownloading] = useState(false)
  const sources = wiki.evidenceDocuments ?? []
  const related = wiki.relatedWikis ?? []

  // 이 줄은 본문 맨 위를 늘 덮고 있다. 목차에서 고른 절의 제목이 이 줄 뒤에 숨지 않게,
  // 본문 헤딩(WikiMarkdown)이 쓰는 scroll-margin-top 을 **실제 높이**로 넘긴다.
  useEffect(() => {
    const bar = barRef.current
    if (!bar) return
    const apply = () =>
      document.documentElement.style.setProperty('--wiki-anchor-offset', `${bar.offsetHeight + 12}px`)
    apply()
    const observer = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(apply)
    observer?.observe(bar)
    return () => {
      observer?.disconnect()
      document.documentElement.style.removeProperty('--wiki-anchor-offset')
    }
  }, [])

  // 목차 바깥을 누르거나 Esc 를 누르면 닫는다.
  useEffect(() => {
    const close = (event) => {
      const toc = tocRef.current
      if (!toc?.open) return
      if (event.type === 'keydown' ? event.key === 'Escape' : !toc.contains(event.target)) toc.open = false
    }
    document.addEventListener('mousedown', close)
    document.addEventListener('keydown', close)
    return () => {
      document.removeEventListener('mousedown', close)
      document.removeEventListener('keydown', close)
    }
  }, [])

  async function handleDownload() {
    setDownloading(true)
    try {
      const { blob, fileName } = await fetchWikiFile(wiki.wikiId)
      const url = URL.createObjectURL(blob)
      const anchor = document.createElement('a')
      anchor.href = url
      anchor.download = fileName ?? `${wiki.title}.md`
      anchor.click()
      URL.revokeObjectURL(url)
    } catch (error) {
      if (error?.status === 403) toast.error('내려받을 권한이 없습니다.')
      else toast.error('파일을 내려받지 못했습니다.')
    } finally {
      setDownloading(false)
    }
  }

  return (
    <div
      ref={barRef}
      className="sticky top-0 z-20 -mx-2 flex flex-wrap items-center justify-between gap-x-3.5 gap-y-1 border-b border-slate-200 bg-white px-2 py-2.5 text-[0.84375rem] text-slate-500"
    >
      {/* 폭이 모자라면 도구가 아랫줄로 내려가 왼쪽부터 선다. */}
      <div className="flex flex-wrap items-center gap-x-3.5 gap-y-1">
        <span>{dayLabel(wiki.updatedAt)}에 바뀜</span>
        {sources.length > 0 && (
          <button type="button" onClick={onShowSources} className="focus-ring rounded-sm hover:text-primary-700 hover:underline">
            근거 문서 <b className="font-semibold text-slate-900">{sources.length}개</b>
          </button>
        )}
        {related.length > 0 && (
          <button type="button" onClick={onShowSources} className="focus-ring rounded-sm hover:text-primary-700 hover:underline">
            관련 위키 <b className="font-semibold text-slate-900">{related.length}개</b>
          </button>
        )}
      </div>

      <div className="-mx-2 flex flex-wrap items-center">
        {headings.length > 1 && (
          <details ref={tocRef} className="sm:relative">
            <summary className={`${TOOL} cursor-pointer list-none [&::-webkit-details-marker]:hidden`}>
              <ListOrdered className="size-4" />
              목차
            </summary>
            <div className="thin-scroll absolute inset-x-2 top-full z-30 mt-1.5 max-h-[60vh] overflow-y-auto sm:left-auto sm:right-0 sm:w-72 rounded-xl border border-slate-200 bg-white p-2 shadow-lg">
              <WikiTocList
                headings={headings}
                onNavigate={() => {
                  if (tocRef.current) tocRef.current.open = false
                }}
              />
            </div>
          </details>
        )}
        {(sources.length > 0 || related.length > 0) && (
          <button type="button" onClick={onShowRelations} className={TOOL}>
            <Network className="size-4" />
            관계
          </button>
        )}
        {/* 넓은 화면에서는 오른쪽에 늘 펼쳐져 있다. */}
        {onEdit && (
          <button type="button" onClick={onEdit} className={`${TOOL} @min-[1120px]:hidden`}>
            <Sparkles className="size-4" />
            AI로 고치기
          </button>
        )}
        {/* 이 페이지로 풀리지 않으면 그 공간의 관리자에게 바로 묻는다. 무엇을 보고 묻는지 채워 넘긴다. */}
        <Link to="/inquiries/new" state={inquiryDraftState(draftFromWiki(wiki))} className={TOOL}>
          <MessageSquare className="size-4" />
          이 페이지에 대해 문의
        </Link>
        <button type="button" onClick={handleDownload} disabled={downloading} className={TOOL}>
          <Download className="size-4" />
          내려받기
        </button>
      </div>
    </div>
  )
}

const TOOL =
  'focus-ring flex items-center gap-1.5 rounded-lg px-2 py-1 text-xs font-medium text-slate-600 transition-colors hover:bg-slate-100 hover:text-slate-900 disabled:pointer-events-none disabled:opacity-50'

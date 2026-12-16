import { useQueries, useQuery } from '@tanstack/react-query'
import { qk } from '@/shared/api/queryKeys'
import { DOCUMENT_APPROVAL } from '@/shared/constants/enums'
import { askQuestion } from '@/features/chat/api'
import { fetchDocuments } from '@/features/document/api'
import { fetchWikis } from '@/features/wiki/api'
import { mergeHits } from './searchTerms'

const PAGE_SIZE = 50

// 물을 때마다 AI가 자료를 읽으므로, 위키를 보고 되돌아왔을 때 같은 질문을 다시 묻지 않는다.
export function useAnswer(question, { enabled }) {
  return useQuery({
    queryKey: qk.answers.detail(question),
    queryFn: () => askQuestion(question),
    enabled,
    retry: false,
    staleTime: Infinity,
    gcTime: 30 * 60 * 1000,
    refetchOnReconnect: false,
  })
}

const fromWiki = (wiki) => ({
  kind: 'wiki',
  id: wiki.wikiId,
  title: wiki.title,
  text: wiki.summary,
  scopeKey: wiki.scopeKey,
  at: wiki.updatedAt,
})

const fromDocument = (document) => ({
  kind: 'document',
  id: document.documentId,
  title: document.originalFileName,
  text: null,
  scopeKey: document.scopeKey,
  at: document.uploadedAt,
})

/**
 * 낱말마다 위키와 원본 문서를 찾아 하나로 합친다. 서버의 찾기는 글자 하나를 통째로 대조하므로
 * 낱말별로 나눠 부른다(낱말은 많아야 네 개다).
 */
export function useSearchHits(terms) {
  return useQueries({
    queries: terms.flatMap((keyword) => {
      const wikis = { keyword, size: PAGE_SIZE }
      const documents = { keyword, size: PAGE_SIZE, approvalStatus: DOCUMENT_APPROVAL.APPROVED }
      return [
        {
          queryKey: qk.wikis.list(wikis),
          queryFn: () => fetchWikis(wikis),
        },
        {
          queryKey: qk.documents.list(documents),
          queryFn: () => fetchDocuments(documents),
        },
      ]
    }),
    combine: combineHits,
  })
}

// 위키·원본 문서가 번갈아 온다. 한쪽이 실패해도 찾은 쪽은 보여 준다.
function combineHits(results) {
  const pages = results.map((result) => result.data)
  const listAt = (index) => (pages[index]?.items ?? []).map(index % 2 === 0 ? fromWiki : fromDocument)
  const lists = []
  for (let index = 0; index < results.length; index += 2) lists.push([...listAt(index), ...listAt(index + 1)])
  return {
    hits: mergeHits(lists, { idOf: (hit) => `${hit.kind}-${hit.id}`, timeOf: (hit) => hit.at }),
    isLoading: results.some((result) => result.isLoading),
    isError: results.length > 0 && results.every((result) => result.isError),
    truncated: pages.some((page) => page && (page.totalCount ?? 0) > page.items.length),
  }
}

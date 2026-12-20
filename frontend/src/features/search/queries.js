import { useInfiniteQuery, useQueries, useQuery } from '@tanstack/react-query'
import { qk } from '@/shared/api/queryKeys'
import { DOCUMENT_APPROVAL } from '@/shared/constants/enums'
import { askQuestion } from '@/features/chat/api'
import { fetchDocuments } from '@/features/document/api'
import { searchWikis } from '@/features/wiki/api'
import { mergeHits } from './searchTerms'

const PAGE_SIZE = 50
const WIKI_PAGE_SIZE = 20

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

const fromDocument = (document) => ({
  kind: 'document',
  id: document.documentId,
  title: document.originalFileName,
  text: null,
  scopeKey: document.scopeKey,
  at: document.uploadedAt,
})

/**
 * 위키 본문·제목에서 찾는다. 서버가 어절로 나눠 찾고 잘 맞는 것부터 쪽으로 준다. 더 보려면 다음 쪽을 받는다.
 */
export function useWikiMatches(keyword) {
  return useInfiniteQuery({
    queryKey: qk.wikis.search(keyword),
    queryFn: ({ pageParam }) => searchWikis({ keyword, page: pageParam, size: WIKI_PAGE_SIZE }),
    initialPageParam: 1,
    getNextPageParam: (last) => (last.page < last.totalPages ? last.page + 1 : undefined),
    enabled: Boolean(keyword),
  })
}

/**
 * 낱말마다 원본 문서를 찾아 하나로 합친다. 서버의 문서 찾기는 글자를 통째로 대조하므로
 * 낱말별로 나눠 부른다(낱말은 많아야 네 개다).
 */
export function useDocumentHits(terms) {
  return useQueries({
    queries: terms.map((keyword) => {
      const documents = { keyword, size: PAGE_SIZE, approvalStatus: DOCUMENT_APPROVAL.APPROVED }
      return { queryKey: qk.documents.list(documents), queryFn: () => fetchDocuments(documents) }
    }),
    combine: combineHits,
  })
}

// 한 낱말이 실패해도 찾은 쪽은 보여 준다.
function combineHits(results) {
  const pages = results.map((result) => result.data)
  return {
    hits: mergeHits(
      pages.map((page) => (page?.items ?? []).map(fromDocument)),
      { idOf: (hit) => hit.id, timeOf: (hit) => hit.at },
    ),
    isLoading: results.some((result) => result.isLoading),
    isFetching: results.some((result) => result.isFetching),
    isError: results.length > 0 && results.every((result) => result.isError),
    refetch: () => Promise.all(results.filter((result) => result.isError).map((result) => result.refetch())),
    truncated: pages.some((page) => page && (page.totalCount ?? 0) > page.items.length),
  }
}

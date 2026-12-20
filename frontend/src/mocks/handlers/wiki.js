import { http, HttpResponse } from 'msw'
import {
  wikis,
  wikiCategories,
  wikiChatMessages,
  findWikiById,
  findWikiCategoryById,
  findDocumentById,
  buildWikiSpaces,
  canReadSpace,
  spaces,
  issueWikiChatMessageId,
} from '../db'

function errorBody(status, code, message, path, fieldErrors = []) {
  return { timestamp: new Date().toISOString(), status, error: code, code, message, path, fieldErrors }
}

function toListItem(wiki) {
  const category = findWikiCategoryById(wiki.wikiCategoryId)
  return {
    wikiId: wiki.wikiId,
    title: wiki.title,
    summary: wiki.summary,
    wikiCategoryId: wiki.wikiCategoryId,
    wikiCategoryName: category?.name ?? null,
    scopeKey: wiki.scopeKey,
    updatedAt: wiki.updatedAt,
  }
}

function toDetail(wiki) {
  const category = findWikiCategoryById(wiki.wikiCategoryId)
  const evidenceDocuments = wiki.evidenceDocumentIds
    .map((documentId) => {
      const doc = findDocumentById(documentId)
      // 서버처럼 그 위키 공간에 있는 자료만 근거로 보인다. 옮겼거나 지운 자료는 뺀다.
      if (!doc || doc.deletedAt || doc.scopeKey !== wiki.scopeKey) return null
      return { documentId: doc.documentId, originalFileName: doc.originalFileName, downloadUrl: `/api/v1/documents/${doc.documentId}/file` }
    })
    .filter(Boolean)
  const relatedWikis = wiki.relatedWikiIds
    .map((wikiId) => {
      const related = findWikiById(wikiId)
      return related ? { wikiId: related.wikiId, title: related.title } : null
    })
    .filter(Boolean)

  return {
    wikiId: wiki.wikiId,
    title: wiki.title,
    contentMarkdown: wiki.contentMarkdown,
    category: category ? { wikiCategoryId: category.wikiCategoryId, name: category.name } : null,
    scopeKey: wiki.scopeKey,
    evidenceDocuments,
    relatedWikis,
    updatedAt: wiki.updatedAt,
  }
}

// 본문 검색(GET /wiki-search)을 서버와 같은 모양으로 흉내 낸다. 찾은 말이 많이 든 것 → 제목에 든 것 → 최근 것.
function searchMatch(wiki, words) {
  const title = wiki.title.toLowerCase()
  const lines = String(wiki.contentMarkdown ?? '').split('\n')
  let heading = null
  let hitLine = null
  for (const line of lines) {
    if (/^#{1,6}\s/.test(line)) {
      heading = line.replace(/^#{1,6}\s+/, '')
      continue
    }
    if (hitLine === null && words.some((word) => line.toLowerCase().includes(word))) hitLine = { line, heading }
  }
  const body = String(wiki.contentMarkdown ?? '').toLowerCase()
  const terms = words.filter((word) => title.includes(word) || body.includes(word)).length
  if (terms === 0) return null
  const plain = hitLine?.line.replace(/\[\^[^\]]+\]:?\s*/g, '').replace(/[*`#>|]/g, '').trim()
  return {
    terms,
    titleTerms: words.filter((word) => title.includes(word)).length,
    item: {
      wikiId: wiki.wikiId,
      title: wiki.title,
      scopeKey: wiki.scopeKey,
      spaceName: spaces.find((space) => space.scopeKey === wiki.scopeKey)?.name ?? null,
      section: hitLine?.heading && hitLine.heading !== wiki.title ? hitLine.heading : null,
      snippet: plain || wiki.summary || null,
      updatedAt: wiki.updatedAt,
    },
  }
}

export const wikiHandlers = [
  http.get('/api/v1/wiki-search', ({ request }) => {
    const url = new URL(request.url)
    const page = Number(url.searchParams.get('page') ?? '1')
    const size = Number(url.searchParams.get('size') ?? '20')
    const words = [...new Set((url.searchParams.get('keyword') ?? '').toLowerCase().match(/[\p{L}\p{N}]+/gu) ?? [])]
    const found = words.length
      ? wikis
          .filter((wiki) => canReadSpace(wiki.scopeKey))
          .map((wiki) => searchMatch(wiki, words))
          .filter(Boolean)
          .sort(
            (left, right) =>
              right.terms - left.terms ||
              right.titleTerms - left.titleTerms ||
              right.item.updatedAt.localeCompare(left.item.updatedAt),
          )
      : []
    return HttpResponse.json({
      items: found.slice((page - 1) * size, page * size).map((match) => match.item),
      page,
      size,
      totalCount: found.length,
      totalPages: Math.ceil(found.length / size),
    })
  }),

  http.get('/api/v1/wiki-spaces', () => HttpResponse.json({ items: buildWikiSpaces() })),

  http.get('/api/v1/wiki-categories', ({ request }) => {
    const scopeKey = new URL(request.url).searchParams.get('scopeKey')
    if (!scopeKey) {
      return HttpResponse.json(
        errorBody(400, 'INVALID_SCOPE_KEY', 'scopeKey 형식이 올바르지 않습니다.', '/api/v1/wiki-categories'),
        { status: 400 },
      )
    }
    const items = wikiCategories.filter((c) => c.scopeKey === scopeKey)
    return HttpResponse.json({ items })
  }),

  http.get('/api/v1/wikis', ({ request }) => {
    const url = new URL(request.url)
    const scopeKey = url.searchParams.get('scopeKey')
    const wikiCategoryId = url.searchParams.get('wikiCategoryId')
    const keyword = url.searchParams.get('keyword')
    const page = Number(url.searchParams.get('page') ?? '1')
    const size = Number(url.searchParams.get('size') ?? '20')

    let filtered = wikis.filter((w) => canReadSpace(w.scopeKey))
    if (scopeKey) filtered = filtered.filter((w) => w.scopeKey === scopeKey)
    if (wikiCategoryId) filtered = filtered.filter((w) => w.wikiCategoryId === wikiCategoryId)
    if (keyword) {
      filtered = filtered.filter(
        (w) => w.title.includes(keyword) || w.summary.includes(keyword),
      )
    }
    // 서버 기본값과 같이 최근에 바뀐 것부터.
    filtered = [...filtered].sort((left, right) => right.updatedAt.localeCompare(left.updatedAt))

    const totalCount = filtered.length
    const totalPages = Math.max(1, Math.ceil(totalCount / size))
    const items = filtered.slice((page - 1) * size, page * size).map(toListItem)

    return HttpResponse.json({ items, page, size, totalCount, totalPages })
  }),

  http.get('/api/v1/wikis/:wikiId', ({ params }) => {
    const wiki = findWikiById(params.wikiId)
    if (!wiki || !canReadSpace(wiki.scopeKey)) {
      return HttpResponse.json(
        errorBody(404, 'WIKI_NOT_FOUND', 'Wiki가 없거나 접근할 수 없습니다.', `/api/v1/wikis/${params.wikiId}`),
        { status: 404 },
      )
    }
    return HttpResponse.json(toDetail(wiki))
  }),

  // TODO(BE): 실제 응답 확인 후 필드명 수정("작업 상태" 필드 미확정이라 우선 생략)
  // 1쪽이 가장 최근이고, 한 쪽 안에서는 시간순이다(서버와 같다).
  http.get('/api/v1/wikis/:wikiId/chat-messages', ({ request, params }) => {
    const wiki = findWikiById(params.wikiId)
    if (!wiki || !canReadSpace(wiki.scopeKey)) {
      return HttpResponse.json(
        errorBody(404, 'WIKI_NOT_FOUND', '존재하지 않는 Wiki입니다.', `/api/v1/wikis/${params.wikiId}/chat-messages`),
        { status: 404 },
      )
    }
    const query = new URL(request.url).searchParams
    const page = Number(query.get('page') ?? 1)
    const size = Number(query.get('size') ?? 30)
    const all = wikiChatMessages[wiki.wikiId] ?? []
    const end = Math.max(all.length - (page - 1) * size, 0)
    return HttpResponse.json({
      items: all.slice(Math.max(end - size, 0), end),
      page,
      size,
      totalCount: all.length,
      totalPages: Math.ceil(all.length / size),
    })
  }),

  http.post('/api/v1/wikis/:wikiId/chat-messages', async ({ request, params }) => {
    const wiki = findWikiById(params.wikiId)
    if (!wiki || !canReadSpace(wiki.scopeKey)) {
      return HttpResponse.json(
        errorBody(404, 'WIKI_NOT_FOUND', '존재하지 않는 Wiki입니다.', `/api/v1/wikis/${params.wikiId}/chat-messages`),
        { status: 404 },
      )
    }
    const { content } = await request.json()
    if (!content) {
      return HttpResponse.json(
        errorBody(400, 'EMPTY_CHAT_CONTENT', '내용이 비어 있습니다.', `/api/v1/wikis/${params.wikiId}/chat-messages`),
        { status: 400 },
      )
    }

    const now = new Date().toISOString()
    const adminMessage = { messageId: issueWikiChatMessageId(), senderType: 'admin', content, createdAt: now }
    const agentMessage = {
      messageId: issueWikiChatMessageId(),
      senderType: 'agent',
      content: '요청하신 내용을 반영해 Wiki를 수정했습니다.',
      createdAt: now,
    }
    if (!wikiChatMessages[wiki.wikiId]) wikiChatMessages[wiki.wikiId] = []
    wikiChatMessages[wiki.wikiId].push(adminMessage, agentMessage)

    wiki.updatedAt = now
    return HttpResponse.json({ adminMessage, agentMessage, updatedWiki: toDetail(wiki) })
  }),
]

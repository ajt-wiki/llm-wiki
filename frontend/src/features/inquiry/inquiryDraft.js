import { INQUIRY_CONTENT_MAX_LENGTH, INQUIRY_TITLE_MAX_LENGTH } from './inquiryForm'

// 다른 화면에서 「담당자에게 문의하기」를 눌렀을 때 문의 쓰기 화면에 채워 둘 글.
// 주소가 아니라 화면 이동 상태(state)로 넘긴다. 물어본 말이 주소에 남지 않게 한다.

const EMOJI = /[\p{Extended_Pictographic}\u{FE0F}\u{200D}]/gu

function cut(text, max) {
  return text.length > max ? `${text.slice(0, max - 1)}…` : text
}

/** 제목은 첫 줄만, 이모지 없이, 한도까지. 이모지가 있으면 서버가 받지 않는다. */
function titleFrom(text) {
  const firstLine = text.split('\n')[0].replace(EMOJI, '').replace(/\s+/g, ' ').trim()
  return cut(firstLine, INQUIRY_TITLE_MAX_LENGTH)
}

/** AI에게 물은 말로 채운다. 물은 말이 없으면 null. */
export function draftFromQuestion(question) {
  const text = (question ?? '').trim()
  if (!text) return null
  return { title: titleFrom(text), content: text.slice(0, INQUIRY_CONTENT_MAX_LENGTH) }
}

/** 보던 위키로 채우고, 그 공간의 관리자를 미리 고를 수 있게 공간을 넘긴다. */
export function draftFromWiki(wiki) {
  return {
    title: titleFrom(`「${wiki.title}」 문의`),
    content: `위키 「${wiki.title}」 페이지를 보고 묻습니다.\n\n`,
    scopeKey: wiki.scopeKey,
  }
}

/** 화면 이동 상태에서 채워 둘 글을 꺼낸다. 없으면 빈 글. */
export function readDraft(state) {
  const draft = state?.inquiryDraft
  return {
    title: typeof draft?.title === 'string' ? draft.title : '',
    content: typeof draft?.content === 'string' ? draft.content : '',
    scopeKey: typeof draft?.scopeKey === 'string' ? draft.scopeKey : undefined,
  }
}

/** 「담당자에게 문의하기」 링크에 붙일 화면 이동 상태. */
export function inquiryDraftState(draft) {
  return draft ? { inquiryDraft: draft } : undefined
}

export const INQUIRY_TITLE_MAX_LENGTH = 30
export const INQUIRY_CONTENT_MAX_LENGTH = 500

/** 보내기 전에 걸리는 것. 칸 이름마다 무엇을 하면 되는지 적는다. 비어 있으면 보낼 수 있다. */
export function inquiryErrors({ assigneeId, title, content }) {
  const errors = {}
  if (!assigneeId) errors.assigneeId = '담당자를 골라 주세요.'
  if (!title.trim()) errors.title = '제목을 적어 주세요.'
  else if (/\p{Extended_Pictographic}/u.test(title)) errors.title = '제목에는 이모지를 쓸 수 없습니다.'
  if (!content.trim()) errors.content = '내용을 적어 주세요.'
  return errors
}

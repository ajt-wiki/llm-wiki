// AI에게 물은 말(1000자까지)을 옮겨 적고 설명을 덧붙일 만큼 받는다. 서버(InquiryCreateRequest)와 같은 값이다.
export const INQUIRY_TITLE_MAX_LENGTH = 100
export const INQUIRY_CONTENT_MAX_LENGTH = 2000

/** 보내기 전에 걸리는 것. 칸 이름마다 무엇을 하면 되는지 적는다. 비어 있으면 보낼 수 있다. */
export function inquiryErrors({ assigneeId, title, content }) {
  const errors = {}
  if (!assigneeId) errors.assigneeId = '담당자를 골라 주세요.'
  if (!title.trim()) errors.title = '제목을 적어 주세요.'
  else if (/\p{Extended_Pictographic}/u.test(title)) errors.title = '제목에는 이모지를 쓸 수 없습니다.'
  else if (title.trim().length > INQUIRY_TITLE_MAX_LENGTH) errors.title = `제목은 ${INQUIRY_TITLE_MAX_LENGTH}자까지 쓸 수 있습니다.`
  if (!content.trim()) errors.content = '내용을 적어 주세요.'
  else if (content.trim().length > INQUIRY_CONTENT_MAX_LENGTH) errors.content = `내용은 ${INQUIRY_CONTENT_MAX_LENGTH}자까지 쓸 수 있습니다.`
  return errors
}

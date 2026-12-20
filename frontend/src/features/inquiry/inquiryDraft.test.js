import { describe, expect, it } from 'vitest'
import { draftFromQuestion, draftFromWiki, inquiryDraftState, readDraft } from './inquiryDraft'
import { INQUIRY_CONTENT_MAX_LENGTH, INQUIRY_TITLE_MAX_LENGTH, inquiryErrors } from './inquiryForm'

describe('다른 화면에서 문의 쓰기를 열 때 채워 둘 글', () => {
  it('AI에게 물은 말을 제목과 내용에 옮겨 다시 적지 않게 한다', () => {
    expect(draftFromQuestion('  연차는 언제까지 써야 하나요?  ')).toEqual({
      title: '연차는 언제까지 써야 하나요?',
      content: '연차는 언제까지 써야 하나요?',
    })
  })

  it('긴 질문은 제목에 첫 줄을 한도까지만 쓰고 내용에는 모두 남긴다', () => {
    const question = `${'가'.repeat(150)}\n둘째 줄`
    const draft = draftFromQuestion(question)
    expect(draft.title).toHaveLength(INQUIRY_TITLE_MAX_LENGTH)
    expect(draft.title.endsWith('…')).toBe(true)
    expect(draft.content).toBe(question)
  })

  it('채워 둔 제목은 이모지가 없어 그대로 보낼 수 있다', () => {
    const draft = draftFromQuestion('회식비 정산 어떻게 하나요 🙏')
    expect(inquiryErrors({ assigneeId: '1', ...draft })).toEqual({})
  })

  it('내용도 한도를 넘지 않는다', () => {
    expect(draftFromQuestion('나'.repeat(INQUIRY_CONTENT_MAX_LENGTH + 10)).content).toHaveLength(INQUIRY_CONTENT_MAX_LENGTH)
  })

  it('물은 말이 없으면 채우지 않는다', () => {
    expect(draftFromQuestion('   ')).toBeNull()
  })

  it('위키에서 열면 어느 페이지를 보고 묻는지 적고 그 공간을 넘긴다', () => {
    expect(draftFromWiki({ wikiId: '12', title: '연차 규정', scopeKey: 'S-hr' })).toEqual({
      title: '「연차 규정」 문의',
      content: '위키 「연차 규정」 페이지를 보고 묻습니다.\n\n',
      scopeKey: 'S-hr',
    })
  })

  it('넘겨받은 글을 꺼내고, 없거나 엉뚱하면 빈 글로 시작한다', () => {
    const draft = draftFromWiki({ title: '연차 규정', scopeKey: 'S-hr' })
    expect(readDraft(inquiryDraftState(draft))).toEqual(draft)
    expect(readDraft(undefined)).toEqual({ title: '', content: '', scopeKey: undefined })
    expect(readDraft({ inquiryDraft: { title: 3 } })).toEqual({ title: '', content: '', scopeKey: undefined })
  })
})

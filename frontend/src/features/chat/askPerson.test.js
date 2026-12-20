import { describe, expect, it } from 'vitest'
import { questionBehindLastAnswer } from './askPerson'

const welcome = { id: 'welcome', role: 'assistant', content: '궁금한 것을 물어보세요.' }

describe('AI 답 아래 「담당자에게 문의하기」', () => {
  it('마지막 답을 받게 한 질문을 돌려준다', () => {
    const messages = [
      welcome,
      { id: 'u1', role: 'user', content: '연차는 언제까지 쓰나요?' },
      { id: 'a1', role: 'assistant', content: '연말까지 씁니다.' },
      { id: 'u2', role: 'user', content: '남은 연차는 돈으로 받나요?' },
      { id: 'a2', role: 'assistant', content: '관련 자료를 찾지 못했습니다.' },
    ]
    expect(questionBehindLastAnswer(messages)).toEqual({ answerId: 'a2', question: '남은 연차는 돈으로 받나요?' })
  })

  it('아직 물은 것이 없거나 답을 기다리는 중이면 보여 주지 않는다', () => {
    expect(questionBehindLastAnswer([welcome])).toBeNull()
    expect(questionBehindLastAnswer([welcome, { id: 'u1', role: 'user', content: '연차?' }])).toBeNull()
  })
})

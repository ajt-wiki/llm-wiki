import { describe, expect, it } from 'vitest'
import { composerReducer, emptyComposer, sendErrorMessage } from './chatComposer'

const failed = (status, code, message) => ({ status, code, message })

describe('AI로 고치기 입력칸', () => {
  it('보내면 비우고, 보내지 못하면 쓴 지시를 되돌리며 까닭을 남긴다', () => {
    const typed = composerReducer(emptyComposer, { type: 'typed', content: '신청 기한을 5일 전으로 바꿔 줘' })
    const sent = composerReducer(typed, { type: 'sent' })
    expect(sent.content).toBe('')

    const back = composerReducer(sent, {
      type: 'failed',
      content: '신청 기한을 5일 전으로 바꿔 줘',
      error: failed(409, 'WIKI_EDIT_IN_PROGRESS', '이 공간에 올린 자료를 위키로 정리하는 중입니다. 끝난 뒤에 다시 해 주세요.'),
    })
    expect(back).toEqual({
      content: '신청 기한을 5일 전으로 바꿔 줘',
      error: '이 공간에 올린 자료를 위키로 정리하는 중입니다. 끝난 뒤에 다시 해 주세요.',
    })
  })

  it('다시 보내면 지난 까닭은 지운다', () => {
    const state = { content: '다시', error: '지난 까닭' }
    expect(composerReducer(state, { type: 'sent' })).toEqual(emptyComposer)
  })

  it('서버가 알려 준 까닭을 그대로 보여 준다', () => {
    expect(sendErrorMessage(failed(409, 'RESOURCE_CONFLICT', '고치는 사이에 이 공간의 위키가 바뀌었습니다. 바뀐 내용을 보고 다시 보내 주세요.')))
      .toBe('고치는 사이에 이 공간의 위키가 바뀌었습니다. 바뀐 내용을 보고 다시 보내 주세요.')
    expect(sendErrorMessage(failed(503, 'AI_SERVER_UNAVAILABLE', '지금은 AI와 연결되지 않습니다. 잠시 뒤 다시 해 주세요.')))
      .toBe('지금은 AI와 연결되지 않습니다. 잠시 뒤 다시 해 주세요.')
  })

  it('AI가 고치지 못한 경우는 오류 코드 대신 할 일을 알려 준다', () => {
    const message = sendErrorMessage(failed(500, 'WIKI_EDIT_FAILED', '서버 처리 중 문제가 발생했습니다. (오류 코드: WIKI_EDIT_FAILED)'))
    expect(message).toBe('AI가 위키를 고치지 못했습니다. 지시를 조금 바꿔 다시 보내 주세요.')
  })

  it('까닭을 모르면 다시 보내 달라고만 한다', () => {
    expect(sendErrorMessage(undefined)).toBe('보내지 못했습니다. 잠시 뒤에 다시 보내 주세요.')
  })
})

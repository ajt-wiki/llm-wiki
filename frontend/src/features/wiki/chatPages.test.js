import { describe, expect, it } from 'vitest'
import { appendToNewest, chatTimeline, olderChatPage } from './chatPages'

const message = (id) => ({ messageId: String(id), content: `말 ${id}` })
const page = (number, ids, totalPages = 2) => ({ items: ids.map(message), page: number, size: 3, totalCount: 6, totalPages })

describe('관리자 대화 쪽', () => {
  it('1쪽이 가장 최근이므로 더 오래된 쪽을 위에 붙여 시간순으로 잇는다', () => {
    const data = { pages: [page(1, [4, 5, 6]), page(2, [1, 2, 3])], pageParams: [1, 2] }
    expect(chatTimeline(data).map((item) => item.messageId)).toEqual(['1', '2', '3', '4', '5', '6'])
  })

  it('그사이 새 말이 생겨 쪽 경계가 밀리면 겹친 말은 한 번만 보인다', () => {
    const data = { pages: [page(1, [4, 5, 6]), page(2, [2, 3, 4])], pageParams: [1, 2] }
    expect(chatTimeline(data).map((item) => item.messageId)).toEqual(['2', '3', '4', '5', '6'])
  })

  it('아직 받은 쪽이 없으면 빈 대화다', () => {
    expect(chatTimeline(undefined)).toEqual([])
  })

  it('더 오래된 쪽이 남아 있을 때만 다음 쪽 번호를 준다', () => {
    expect(olderChatPage(page(1, [4, 5, 6]))).toBe(2)
    expect(olderChatPage(page(2, [1, 2, 3]))).toBeUndefined()
    expect(olderChatPage({ items: [], page: 1, size: 30, totalCount: 0, totalPages: 0 })).toBeUndefined()
  })

  it('보낸 말은 가장 최근 쪽 끝에 붙는다', () => {
    const data = { pages: [page(1, [4, 5, 6]), page(2, [1, 2, 3])], pageParams: [1, 2] }
    const next = appendToNewest(data, message(7))
    expect(chatTimeline(next).map((item) => item.messageId)).toEqual(['1', '2', '3', '4', '5', '6', '7'])
    expect(data.pages[0].items).toHaveLength(3)
  })

  it('대화를 아직 받지 못했어도 보낸 말을 그린다', () => {
    expect(chatTimeline(appendToNewest(undefined, message(1))).map((item) => item.messageId)).toEqual(['1'])
  })
})

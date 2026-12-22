import { describe, expect, it } from 'vitest'
import { INQUIRY_CONTENT_MAX_LENGTH, INQUIRY_TITLE_MAX_LENGTH, inquiryErrors } from './inquiryForm'

const FILLED = { assigneeId: '3', title: '복합기가 안 됩니다', content: '3층입니다' }

describe('문의 쓰기', () => {
  it('다 적었으면 걸리는 것이 없다', () => {
    expect(inquiryErrors(FILLED)).toEqual({})
  })

  it('빠진 칸마다 무엇을 하면 되는지 알려 준다', () => {
    expect(inquiryErrors({ assigneeId: '', title: ' ', content: '' })).toEqual({
      assigneeId: '담당자를 골라 주세요.',
      title: '제목을 적어 주세요.',
      content: '내용을 적어 주세요.',
    })
  })

  it('제목에 이모지가 있으면 알려 준다', () => {
    expect(inquiryErrors({ ...FILLED, title: '도와주세요 🙏' })).toEqual({ title: '제목에는 이모지를 쓸 수 없습니다.' })
  })

  it('AI에게 물은 말을 옮겨 적을 만큼 제목 100자, 내용 2000자까지 받는다', () => {
    expect(INQUIRY_TITLE_MAX_LENGTH).toBe(100)
    expect(INQUIRY_CONTENT_MAX_LENGTH).toBe(2000)
    expect(inquiryErrors({ ...FILLED, title: '가'.repeat(100), content: '가'.repeat(2000) })).toEqual({})
  })

  it('채워 둔 글이 너무 길면 보내기 전에 알려 준다', () => {
    expect(inquiryErrors({ ...FILLED, title: '가'.repeat(101), content: '가'.repeat(2001) })).toEqual({
      title: '제목은 100자까지 쓸 수 있습니다.',
      content: '내용은 2000자까지 쓸 수 있습니다.',
    })
  })
})

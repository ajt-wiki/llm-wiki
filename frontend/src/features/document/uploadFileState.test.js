import { describe, expect, it } from 'vitest'
import { uploadFileStateOf } from './uploadFileState'

const at = (index, over) => uploadFileStateOf({
  index, currentIndex: 1, failed: false, progress: 40, uploadsToServer: true, ...over,
}).label

describe('올리는 파일 하나의 상태', () => {
  it('차례에 따라 올림·올리는 중·기다림을 보여 준다', () => {
    expect([at(0), at(1), at(2)]).toEqual(['올림', '올리는 중 40%', '기다림'])
  })

  it('다 끝나면 마지막 파일도 올림이다', () => {
    // 앞 파일이 실패해 목록이 남아 있을 때, 마지막 파일이 「올리는 중 0%」로 멈춰 보였다.
    expect(at(2, { currentIndex: 3, progress: null })).toBe('올림')
  })

  it('실패한 파일은 차례와 관계없이 올리지 못함이다', () => {
    expect(at(0, { failed: true })).toBe('올리지 못함')
  })

  it('서버로 보내지 않는 칸은 담음으로 적는다', () => {
    expect([at(0, { uploadsToServer: false }), at(1, { uploadsToServer: false })]).toEqual(['담음', '담는 중'])
  })
})

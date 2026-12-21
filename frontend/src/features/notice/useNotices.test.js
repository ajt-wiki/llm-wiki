// 「공간 찾기」에서 들어가기 요청의 결과를 본 것으로 적는 때. 숨긴 공간의 거절은 아직 보지 않았을 때만 목록에 나온다.
// 목록이 그 결과를 담아 화면에 나오기 전에 적으면, 직원은 거절된 줄도 모른 채 그 줄이 사라진다.
import { describe, expect, it } from 'vitest'
import { joinResultsStep } from './useNotices'

const listed = (at, more) => ({ isSuccess: true, isFetching: false, dataUpdatedAt: at, ...more })

describe('들어가기 요청 결과를 본 것으로 적는 때', () => {
  it('새 결과가 없으면 아무것도 하지 않는다', () => {
    expect(joinResultsStep({ unseen: 0, noticesAt: 100, list: listed(200) })).toBe('wait')
  })

  it('공간 목록을 불러오는 중이거나 불러오지 못했으면 적지 않는다', () => {
    expect(joinResultsStep({ unseen: 1, noticesAt: 100, list: { isLoading: true, isFetching: true, dataUpdatedAt: 0 } }))
      .toBe('wait')
    expect(joinResultsStep({ unseen: 1, noticesAt: 100, list: { isError: true, isFetching: false, dataUpdatedAt: 0 } }))
      .toBe('wait')
    expect(joinResultsStep({ unseen: 1, noticesAt: 100, list: listed(200, { isFetching: true }) })).toBe('wait')
  })

  it('결과를 알기 전에 받은 목록이면 목록부터 다시 받는다', () => {
    expect(joinResultsStep({ unseen: 1, noticesAt: 300, list: listed(200) })).toBe('refresh')
  })

  it('결과를 안 뒤에 받은 목록이 화면에 나와 있으면 적는다', () => {
    expect(joinResultsStep({ unseen: 1, noticesAt: 100, list: listed(200) })).toBe('mark')
  })
})

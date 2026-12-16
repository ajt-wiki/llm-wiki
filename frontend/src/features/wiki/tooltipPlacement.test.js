import { describe, expect, it } from 'vitest'
import { tooltipPlacement } from './tooltipPlacement'

const article = { left: 100, right: 800 }

describe('tooltipPlacement', () => {
  it('오른쪽에 자리가 있으면 번호 자리에서 시작한다', () => {
    expect(tooltipPlacement(200, article)).toEqual({ left: 0, maxWidth: 352 })
  })

  it('오른쪽 자리가 모자라면 본문 안에 들어오는 만큼만 왼쪽으로 옮긴다', () => {
    expect(tooltipPlacement(700, article)).toEqual({ left: -252, maxWidth: 352 })
  })

  it('본문이 설명보다 좁으면 본문 폭에 맞춘다', () => {
    expect(tooltipPlacement(250, { left: 20, right: 320 })).toEqual({ left: -230, maxWidth: 300 })
  })
})

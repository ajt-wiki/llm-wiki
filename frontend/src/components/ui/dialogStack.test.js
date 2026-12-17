import { describe, expect, it } from 'vitest'
import { createDialogStack, nextFocusIndex } from './dialogStack'

describe('겹쳐 뜬 창', () => {
  it('맨 나중에 연 창만 맨 위로 친다', () => {
    const stack = createDialogStack()
    stack.open('form')
    stack.open('confirm')
    expect(stack.isTop('confirm')).toBe(true)
    expect(stack.isTop('form')).toBe(false)
  })

  it('위의 창을 닫으면 그 아래 창이 맨 위가 된다', () => {
    const stack = createDialogStack()
    stack.open('form')
    const close = stack.open('confirm')
    close()
    expect(stack.isTop('form')).toBe(true)
  })

  it('아래 창이 먼저 사라져도 위의 창은 그대로 맨 위다', () => {
    const stack = createDialogStack()
    const closeForm = stack.open('form')
    stack.open('confirm')
    closeForm()
    expect(stack.isTop('confirm')).toBe(true)
  })
})

describe('창 안에서 Tab 으로 돌기', () => {
  it('마지막에서 Tab 을 누르면 처음으로, 처음에서 Shift+Tab 을 누르면 마지막으로 간다', () => {
    expect(nextFocusIndex({ index: 2, count: 3, backward: false })).toBe(0)
    expect(nextFocusIndex({ index: 0, count: 3, backward: true })).toBe(2)
  })

  it('가운데에서는 브라우저에 맡긴다', () => {
    expect(nextFocusIndex({ index: 1, count: 3, backward: false })).toBeNull()
    expect(nextFocusIndex({ index: 1, count: 3, backward: true })).toBeNull()
  })

  it('창 자체에 초점이 있을 때 Shift+Tab 을 누르면 창 밖이 아니라 마지막으로 간다', () => {
    expect(nextFocusIndex({ index: -1, count: 3, backward: true })).toBe(2)
    expect(nextFocusIndex({ index: -1, count: 3, backward: false })).toBe(0)
  })
})

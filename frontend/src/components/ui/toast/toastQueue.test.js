import { describe, expect, it } from 'vitest'
import { addToast, durationOf } from './toastQueue'

describe('알림', () => {
  it('실패 알림은 읽을 때까지 남기고 나머지는 저절로 사라진다', () => {
    expect(durationOf('error')).toBe(0)
    expect(durationOf('success')).toBeGreaterThan(0)
    expect(durationOf('info')).toBeGreaterThan(0)
  })

  it('한 번에 두 개까지만 보여 주고 오래된 것부터 치운다', () => {
    const list = ['가', '나', '다'].reduce((items, title, id) => addToast(items, { id, tone: 'info', title }), [])
    expect(list.map((toast) => toast.title)).toEqual(['나', '다'])
  })

  it('같은 말을 되풀이하면 쌓지 않고 새 것으로 바꾼다', () => {
    const first = addToast([], { id: 1, tone: 'error', title: '올리지 못했습니다.' })
    const list = addToast(first, { id: 2, tone: 'error', title: '올리지 못했습니다.' })
    expect(list.map((toast) => toast.id)).toEqual([2])
  })
})

describe('누를 단추가 있는 알림', () => {
  it('단추가 있으면 누를 틈이 있게 더 오래 남긴다', () => {
    expect(durationOf('success', { hasAction: true })).toBeGreaterThan(durationOf('success'))
    expect(durationOf('error', { hasAction: true })).toBe(0)
  })
})

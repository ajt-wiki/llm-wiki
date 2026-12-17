import { describe, expect, it } from 'vitest'
import { extractionMessage } from './scheduleExtraction'

describe('일정 파일을 읽은 결과', () => {
  it('읽는 동안에는 찾는 중이라고 알린다', () => {
    expect(extractionMessage({ running: 2, found: 0, failed: 0 }).title).toContain('찾고 있습니다')
  })

  it('모두 읽었으면 어디서 볼지 알린다', () => {
    const message = extractionMessage({ running: 0, found: 2, failed: 0 })
    expect(message.title).toBe('일정을 다 찾았습니다')
    expect(message.description).toContain('승인 대기')
  })

  it('모두 실패했는데 다 찾았다고 하지 않는다', () => {
    const message = extractionMessage({ running: 0, found: 0, failed: 1 })
    expect(message.title).toBe('일정을 찾지 못했습니다')
    expect(message.description).toContain('그대로 남아')
  })

  it('일부만 실패했으면 몇 개가 안 됐는지 알린다', () => {
    expect(extractionMessage({ running: 0, found: 2, failed: 1 }).title).toBe('1개 파일에서 일정을 찾지 못했습니다')
  })
})

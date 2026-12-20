import { describe, expect, it } from 'vitest'
import { extractionMessage, sortExtractionResults } from './scheduleExtraction'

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

describe('일정 파일마다 나온 결과 나누기', () => {
  const files = [
    { documentId: 'a', originalFileName: '연말_행사.csv' },
    { documentId: 'b', originalFileName: '회의록.docx' },
    { documentId: 'c', originalFileName: '깨진.pdf' },
  ]

  it('일정이 하나도 없다는 답은 찾은 것으로 세지 않고 다시 해 볼 수 있게 남긴다', () => {
    // 백엔드는 일정이 없으면 200 status: no_schedule, draftSchedules: [] 로 답한다(ScheduleSourceController).
    const { found, failed } = sortExtractionResults(files, [
      { status: 'fulfilled', value: { status: 'extracted', draftSchedules: [{ scheduleId: '1' }] } },
      { status: 'fulfilled', value: { status: 'no_schedule', draftSchedules: [] } },
      { status: 'rejected', reason: { message: '지금은 AI와 연결되지 않습니다.' } },
    ])

    expect(found.map((file) => file.documentId)).toEqual(['a'])
    expect(failed.map(({ document }) => document.documentId)).toEqual(['b', 'c'])
    expect(failed[0].reason).toContain('일정을 찾지 못했습니다')
    expect(failed[1].reason).toBe('지금은 AI와 연결되지 않습니다.')
  })

  it('하나도 못 찾았으면 다 찾았다고 하지 않는다', () => {
    const { found, failed } = sortExtractionResults(files.slice(0, 1), [
      { status: 'fulfilled', value: { status: 'no_schedule', draftSchedules: [] } },
    ])
    expect(extractionMessage({ running: 0, found: found.length, failed: failed.length }).title).toBe('일정을 찾지 못했습니다')
  })
})

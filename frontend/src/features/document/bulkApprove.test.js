import { describe, expect, it } from 'vitest'
import { approveEach, bulkResultText, checkedOf, needsOneByOne, toggleAll } from './bulkApprove'

const doc = (id) => ({ documentId: id, originalFileName: `${id}.pdf`, contentHash: `hash-${id}` })

describe('고른 자료 한꺼번에 승인', () => {
  it('목록에서 본 파일 내용 값으로 하나씩 승인하고, 실패한 자료는 이유와 함께 따로 돌려준다', async () => {
    const sent = []
    const result = await approveEach([doc('1'), doc('2'), doc('3')], async (documentId, contentHash) => {
      sent.push([documentId, contentHash])
      if (documentId === '2') throw Object.assign(new Error('확인하는 동안 파일이 바뀌었습니다.'), { status: 409 })
      return { documentId, jobId: `job-${documentId}` }
    })
    expect(sent).toEqual(expect.arrayContaining([['1', 'hash-1'], ['2', 'hash-2'], ['3', 'hash-3']]))
    expect(result.approved.map((item) => item.documentId)).toEqual(['1', '3'])
    expect(result.responses).toEqual([{ documentId: '1', jobId: 'job-1' }, { documentId: '3', jobId: 'job-3' }])
    expect(result.failed).toEqual([{ document: doc('2'), message: '확인하는 동안 파일이 바뀌었습니다.' }])
  })

  it('이유를 모르는 실패도 다시 시도하라고 적는다', async () => {
    const result = await approveEach([doc('1')], async () => {
      throw new Error('')
    })
    expect(result.failed[0].message).toBe('승인하지 못했습니다. 다시 시도해주세요.')
  })

  it('서버에 한꺼번에 몰리지 않게 동시에 셋까지만 보낸다', async () => {
    let running = 0
    let most = 0
    const documents = Array.from({ length: 8 }, (_, index) => doc(String(index + 1)))
    const result = await approveEach(documents, async (documentId) => {
      running += 1
      most = Math.max(most, running)
      await new Promise((resolve) => setTimeout(resolve, 5))
      running -= 1
      return { documentId }
    })
    expect(most).toBe(3)
    expect(result.approved).toHaveLength(8)
    // 결과는 보낸 순서와 상관없이 목록 순서다.
    expect(result.approved.map((item) => item.documentId)).toEqual(documents.map((item) => item.documentId))
  })
})

describe('비슷한 자료가 있는 자료', () => {
  it('이미 승인된 비슷한 자료가 있으면 새 버전인지 정해야 해서 승인하지 않고 따로 돌려준다', async () => {
    const approved = []
    const result = await approveEach(
      [doc('1'), doc('2'), doc('3')],
      async (documentId) => {
        approved.push(documentId)
        return { documentId }
      },
      async (document) => document.documentId === '2',
    )
    expect(approved).toEqual(['1', '3'])
    expect(result.approved.map((item) => item.documentId)).toEqual(['1', '3'])
    expect(result.held).toEqual([doc('2')])
    expect(result.failed).toEqual([])
  })

  it('비슷한 자료를 찾지 못했으면 승인하지 않고 실패로 적는다', async () => {
    const result = await approveEach([doc('1')], async () => ({}), async () => {
      throw new Error('잠시 후 다시 시도해주세요.')
    })
    expect(result.approved).toEqual([])
    expect(result.failed).toEqual([{ document: doc('1'), message: '잠시 후 다시 시도해주세요.' }])
  })

  it('하나씩 열어 볼 자료는 이미 승인된 비슷한 자료가 있을 때다. 승인 대기 중인 것끼리 비슷한 것은 괜찮다', () => {
    expect(needsOneByOne([{ approvalStatus: 'approved', match: 'similar_name' }])).toBe(true)
    expect(needsOneByOne([{ approvalStatus: 'approved', match: 'same_file' }])).toBe(true)
    expect(needsOneByOne([{ approvalStatus: 'pending', match: 'same_name' }])).toBe(false)
    expect(needsOneByOne([])).toBe(false)
  })
})

describe('고르기', () => {
  it('보이는 자료를 모두 골랐으면 모두 풀고, 아니면 보이는 자료를 모두 더한다', () => {
    expect([...toggleAll(new Set(['1']), ['1', '2'])]).toEqual(['1', '2'])
    expect([...toggleAll(new Set(['1', '2']), ['1', '2'])]).toEqual([])
    // 목록에서 빠진 자료는 고른 것에 남기지 않는다.
    expect([...toggleAll(new Set(['9']), ['1'])]).toEqual(['1'])
  })

  it('고른 자료는 지금 목록에 있는 것만 목록 순서로 센다', () => {
    const documents = [doc('1'), doc('2'), doc('3')]
    expect(checkedOf(documents, new Set(['3', '1', '9'])).map((item) => item.documentId)).toEqual(['1', '3'])
  })
})

describe('결과 문장', () => {
  it('모두 승인했으면 승인한 수만, 일부 실패하면 실패한 수도 적는다', () => {
    expect(bulkResultText({ approved: [doc('1'), doc('2')], failed: [] })).toBe('2개 자료를 승인했습니다. AI가 위키에 반영합니다.')
    expect(bulkResultText({ approved: [doc('1')], failed: [{}, {}] })).toBe('1개 승인, 2개는 실패')
    expect(bulkResultText({ approved: [], failed: [{}] })).toBe('1개 모두 승인하지 못했습니다')
    expect(bulkResultText({ approved: [doc('1')], held: [doc('2')], failed: [] })).toBe('1개 승인, 1개는 하나씩 승인해야 합니다')
    expect(bulkResultText({ approved: [doc('1')], held: [doc('2')], failed: [{}] })).toBe('1개 승인, 1개는 하나씩 승인해야 하고 1개는 실패')
    expect(bulkResultText({ approved: [], held: [doc('2')], failed: [] })).toBe('1개는 하나씩 승인해야 합니다')
  })
})

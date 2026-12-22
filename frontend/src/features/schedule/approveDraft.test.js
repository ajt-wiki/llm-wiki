import { describe, expect, it, vi } from 'vitest'
import { approveDraft } from './approveDraft'

const draft = { id: '7', updatedAt: '2026-12-22T00:00:00.000Z' }

describe('approveDraft', () => {
  it('고치지 않았으면 화면에서 본 시각으로 바로 승인한다', async () => {
    const update = vi.fn()
    const approve = vi.fn().mockResolvedValue({ status: 'approved' })

    await approveDraft({ draft, changes: null, update, approve })

    expect(update).not.toHaveBeenCalled()
    expect(approve).toHaveBeenCalledWith({ scheduleId: '7', expectedUpdatedAt: '2026-12-22T00:00:00.000Z' })
  })

  it('고쳤으면 먼저 저장하고, 저장 응답의 시각으로 승인한다', async () => {
    const update = vi.fn().mockResolvedValue({ updatedAt: '2026-12-22T00:05:00.000Z' })
    const approve = vi.fn().mockResolvedValue({ status: 'approved' })

    await approveDraft({ draft, changes: { title: '워크숍' }, update, approve })

    expect(update).toHaveBeenCalledWith({
      scheduleId: '7',
      expectedUpdatedAt: '2026-12-22T00:00:00.000Z',
      title: '워크숍',
    })
    expect(approve).toHaveBeenCalledWith({ scheduleId: '7', expectedUpdatedAt: '2026-12-22T00:05:00.000Z' })
  })

  it('저장이 거절되면 승인하지 않는다', async () => {
    const conflict = Object.assign(new Error('다른 사용자가 먼저 수정한 일정입니다.'), { status: 409 })
    const approve = vi.fn()

    await expect(
      approveDraft({ draft, changes: { title: '워크숍' }, update: vi.fn().mockRejectedValue(conflict), approve }),
    ).rejects.toBe(conflict)
    expect(approve).not.toHaveBeenCalled()
  })
})

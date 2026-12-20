import { describe, expect, it } from 'vitest'
import { checkUploadFiles } from './uploadFileChecks'

const WIKI = ['txt', 'md', 'pdf', 'docx']
const file = (name, changes = {}) => ({ name, size: 1000, type: '', lastModified: 1, ...changes })
const check = (files, options) => checkUploadFiles(files, { accept: WIKI, ...options })

describe('올릴 파일 고르기', () => {
  it('한글 파일은 어떻게 바꿔 올리면 되는지 알려 준다', async () => {
    const { accepted, errorMessage } = await check([file('취업규칙.hwp')])
    expect(accepted).toEqual([])
    expect(errorMessage).toContain('취업규칙.hwp')
    expect(errorMessage).toContain('한글에서 PDF로 저장해')
  })

  it('다른 형식이면 올릴 수 있는 형식을 알려 준다', async () => {
    const { errorMessage } = await check([file('사진.png')])
    expect(errorMessage).toContain('TXT, MD, PDF, DOCX 파일만')
  })

  it('올릴 수 있는 것은 담고, 못 올린 것이 여럿이면 몇 개인지 적는다', async () => {
    const { accepted, errorMessage } = await check([file('가.pdf'), file('나.hwp'), file('다.hwp'), file('라.png')])
    expect(accepted.map((item) => item.name)).toEqual(['가.pdf'])
    expect(errorMessage).toContain('외 2개')
  })

  it('이미 담은 파일을 다시 고르면 조용히 건너뛴다', async () => {
    const { accepted, errorMessage } = await check([file('가.pdf'), file('나.pdf')], { queued: [file('가.pdf')] })
    expect(accepted.map((item) => item.name)).toEqual(['나.pdf'])
    expect(errorMessage).toBeNull()
  })

  it('브라우저가 형식을 모르는 MD·CSV 파일은 이름의 형식으로 담는다', async () => {
    const markdown = new File(['# 연차'], '연차.md', { type: '' })
    const csv = new File(['날짜,일정'], '일정.csv', { type: 'application/octet-stream' })
    const { accepted, errorMessage } = await checkUploadFiles([markdown, csv], { accept: [...WIKI, 'csv'] })
    expect(errorMessage).toBeNull()
    expect(accepted.map((item) => [item.name, item.type])).toEqual([
      ['연차.md', 'text/markdown'],
      ['일정.csv', 'text/csv'],
    ])
    expect(await accepted[0].text()).toBe('# 연차')
  })

  it('이름이 같아도 내용이 바뀐 파일이면 담는다', async () => {
    const { accepted } = await check([file('가.pdf', { lastModified: 2 })], { queued: [file('가.pdf')] })
    expect(accepted).toHaveLength(1)
  })
})

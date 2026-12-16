import { describe, expect, it } from 'vitest'
import { fileSizeLabel, splitFileName } from './fileLabel'

describe('splitFileName', () => {
  it('형식은 배지로 쓰고 이름에서는 뺀다', () => {
    expect(splitFileName('취업규칙_2026개정.pdf')).toEqual({ name: '취업규칙_2026개정', extension: 'PDF' })
    expect(splitFileName('v1.2 안내.docx')).toEqual({ name: 'v1.2 안내', extension: 'DOCX' })
  })

  it('형식이 없는 이름은 그대로 둔다', () => {
    expect(splitFileName('회의록')).toEqual({ name: '회의록', extension: '' })
    expect(splitFileName('.env')).toEqual({ name: '.env', extension: '' })
    expect(splitFileName(undefined)).toEqual({ name: '', extension: '' })
  })
})

describe('fileSizeLabel', () => {
  it('1MB부터는 MB, 그 아래는 KB로 적는다', () => {
    expect(fileSizeLabel(1258291)).toBe('1.2 MB')
    expect(fileSizeLabel(204800)).toBe('200 KB')
    expect(fileSizeLabel(10)).toBe('1 KB')
    expect(fileSizeLabel(null)).toBe('')
  })
})

import { describe, expect, it } from 'vitest'
import { formatBytes } from './formatBytes'

describe('용량 표시', () => {
  it.each([
    [0, '0 KB'],
    [300, '1 KB'],
    [1536, '2 KB'],
    [440401920, '420 MB'],
    [1572864, '1.5 MB'],
    [1288490189, '1.2 GB'],
    [1073741823, '1 GB'],
  ])('%i바이트는 %s로 보여 준다', (bytes, text) => {
    expect(formatBytes(bytes)).toBe(text)
  })
})

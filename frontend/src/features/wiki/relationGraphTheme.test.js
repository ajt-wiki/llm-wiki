import { readFileSync } from 'node:fs'
import { describe, expect, it } from 'vitest'
import { CENTER_FILL, WIKI_FILL, fillOf, nodeShape, showsNodeIcon, strokeOf } from './relationGraphTheme'

const brightness = (hex) =>
  [1, 3, 5].reduce((sum, at) => sum + parseInt(hex.slice(at, at + 2), 16), 0)

describe('relation graph node visual language', () => {
  it('uses circles for every graph node', () => {
    expect(nodeShape('center')).toBe('circle')
    expect(nodeShape('wiki')).toBe('circle')
    expect(nodeShape('document')).toBe('circle')
  })

  it('uses icons for wiki and evidence-document nodes', () => {
    expect(showsNodeIcon('center')).toBe(true)
    expect(showsNodeIcon('document')).toBe(true)
    expect(showsNodeIcon('wiki')).toBe(true)
  })

  it('keeps the current wiki visually stronger than related wikis', () => {
    expect(brightness(CENTER_FILL)).toBeLessThan(brightness(WIKI_FILL))
  })

  it('uses the same navy as the rest of the screen', () => {
    // 캔버스는 CSS 변수를 읽지 못해 값을 따로 들고 있다. 한쪽만 바뀌면 여기서 걸린다.
    const css = readFileSync(new URL('../../index.css', import.meta.url), 'utf8')
    expect(css).toContain(`--color-primary-600: ${CENTER_FILL};`)
    expect(css).toContain(`--color-primary-500: ${WIKI_FILL};`)
  })

  it('uses a white surface and no outline for evidence documents', () => {
    expect(fillOf('document')).toBe('#ffffff')
    expect(strokeOf('document')).toBe('transparent')
  })
})

import { describe, expect, it } from 'vitest'
import { fitView } from './relationGraphView'

// 글자 하나를 11px 로 친다. 화면에서 이름의 크기는 확대해도 그대로다.
const labelWidth = (node) => node.label.length * 11
const at = (kind, x, y, label) => ({ kind, x, y, depth: 1, label })
const NODES = [
  at('center', 0, 0, '휴가 규정'),
  at('wiki', -130, -20, '경조사 휴가와 경조금 안내'),
  at('document', 130, 20, '취업규칙_2026개정.pdf'),
]

// 맞춘 화면에서 이름까지 포함한 왼쪽 끝과 오른쪽 끝.
function edges(nodes, view, width) {
  const screen = (x) => (x - view.x) * view.zoom + width / 2
  const left = nodes.filter((node) => node.kind === 'wiki').map((node) => screen(node.x - 8) - labelWidth(node))
  const right = nodes.filter((node) => node.kind === 'document').map((node) => screen(node.x + 9) + labelWidth(node))
  return [Math.min(...left), Math.max(...right)]
}

describe('관계 그림을 화면에 맞추기', () => {
  it('가장 긴 이름까지 화면 안에 들어온다', () => {
    const view = fitView(NODES, { width: 640, height: 440, labelWidth })
    const [left, right] = edges(NODES, view, 640)
    expect(left).toBeGreaterThanOrEqual(0)
    expect(right).toBeLessThanOrEqual(640)
  })

  it('한쪽 이름만 길면 그만큼 그림을 옮겨 가운데에 둔다', () => {
    const nodes = [NODES[0], at('wiki', -130, 0, '가'), at('document', 130, 0, '아주 긴 이름의 근거 문서 파일.pdf')]
    const [left, right] = edges(nodes, fitView(nodes, { width: 640, height: 440, labelWidth }), 640)
    expect(left).toBeGreaterThanOrEqual(0)
    expect(right).toBeLessThanOrEqual(640)
  })

  it('몇 개 없을 때 우스꽝스럽게 커지지 않는다', () => {
    expect(fitView([NODES[0]], { width: 900, height: 900, labelWidth }).zoom).toBeLessThanOrEqual(2.2)
  })

  it('세로로 많이 쌓여도 화면 안에 들어온다', () => {
    const nodes = Array.from({ length: 20 }, (_, index) => at('wiki', -130, index * 34, '이름'))
    const view = fitView(nodes, { width: 640, height: 440, labelWidth })
    expect((19 * 34 - view.y) * view.zoom + 220).toBeLessThanOrEqual(440)
  })
})

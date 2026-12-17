import { radiusOf } from './relationGraph'

// 관계 그림을 화면에 맞춘다. `zoomToFit` 은 **노드 좌표만** 보고 맞춰서 옆으로 뻗은 이름이 잘린다.
// 이름은 확대해도 화면에서 같은 크기라, 확대할수록 그림만 커지고 이름 자리는 그대로다.
const MAX_ZOOM = 2.2
const MIN_ZOOM = 0.3
const EDGE = 16
/** 노드와 이름 사이(캔버스 좌표). 그리는 쪽(RelationGraphCanvas)도 이 값을 쓴다. */
export const LABEL_GAP = 5
const LINE = 16

// 확대율이 zoom 일 때 그림이 차지하는 자리(px). 이름은 위키가 왼쪽, 문서가 오른쪽, 중심은 아래로 뻗는다.
function boundsAt(nodes, zoom, labelWidth) {
  const box = { left: Infinity, right: -Infinity, top: Infinity, bottom: -Infinity }
  for (const node of nodes) {
    const x = (node.x ?? 0) * zoom
    const y = (node.y ?? 0) * zoom
    const radius = radiusOf(node) * zoom
    const label = labelWidth(node)
    const gap = LABEL_GAP * zoom
    const centered = node.kind === 'center' ? Math.max(label / 2, radius) : 0
    box.left = Math.min(box.left, x - (centered || radius + (node.kind === 'wiki' ? gap + label : 0)))
    box.right = Math.max(box.right, x + (centered || radius + (node.kind === 'document' ? gap + label : 0)))
    box.top = Math.min(box.top, y - Math.max(radius, LINE / 2))
    box.bottom = Math.max(box.bottom, y + Math.max(radius, LINE / 2) + (node.kind === 'center' ? gap + LINE : 0))
  }
  return box
}

/**
 * @param {object[]} nodes 자리(x, y)가 정해진 노드
 * @param {{width: number, height: number, labelWidth: (node: object) => number}} view labelWidth 는 화면에서의 이름 폭(px)
 * @returns {{x: number, y: number, zoom: number}} 화면 가운데에 둘 캔버스 좌표와 확대율
 */
export function fitView(nodes, { width, height, labelWidth }) {
  let zoom = MAX_ZOOM
  let box = boundsAt(nodes, zoom, labelWidth)
  while (zoom > MIN_ZOOM && (box.right - box.left > width - EDGE * 2 || box.bottom - box.top > height - EDGE * 2)) {
    zoom = Math.max(zoom * 0.97, MIN_ZOOM)
    box = boundsAt(nodes, zoom, labelWidth)
  }
  return { x: (box.left + box.right) / 2 / zoom, y: (box.top + box.bottom) / 2 / zoom, zoom }
}

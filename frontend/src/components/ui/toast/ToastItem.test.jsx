import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it, vi } from 'vitest'
import ToastItem from './ToastItem'

// 화면에 그린 요소 나무에서 이름이 맞는 단추를 찾는다. ToastItem 은 훅이 없어 그냥 불러 볼 수 있다.
function findButton(element, label) {
  if (!element || typeof element !== 'object') return null
  const children = [element.props?.children].flat(Infinity)
  if (element.type === 'button' && children.some((child) => typeof child === 'string' && child.includes(label))) {
    return element
  }
  for (const child of children) {
    const found = findButton(typeof child?.type === 'function' ? child.type(child.props) : child, label)
    if (found) return found
  }
  return null
}

describe('알림 한 개', () => {
  const toast = { id: 1, tone: 'success', title: 'AI 작업이 완료되었습니다. (3건)' }

  it('단추를 주면 알림 안에 보여 준다', () => {
    const html = renderToStaticMarkup(
      <ToastItem toast={{ ...toast, action: { label: '결과 보기', onClick: () => {} } }} onClose={() => {}} />,
    )
    expect(html).toContain('AI 작업이 완료되었습니다. (3건)')
    expect(html).toContain('결과 보기')
  })

  it('단추를 누르면 할 일을 하고 알림을 닫는다', () => {
    const onClick = vi.fn()
    const onClose = vi.fn()
    const element = ToastItem({ toast: { ...toast, action: { label: '결과 보기', onClick } }, onClose })
    findButton(element, '결과 보기').props.onClick()
    expect(onClick).toHaveBeenCalledOnce()
    expect(onClose).toHaveBeenCalledOnce()
  })

  it('단추가 없으면 닫기만 있다', () => {
    const html = renderToStaticMarkup(<ToastItem toast={toast} onClose={() => {}} />)
    expect(html.match(/<button/g)).toHaveLength(1)
    expect(html).toContain('알림 닫기')
  })
})

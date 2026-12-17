const INTERACTIVE = 'a, button, input, select, textarea, label'

const BROWSER = {
  getSelection: () => window.getSelection().toString(),
  createClick: (options) => new MouseEvent('click', options),
}

/**
 * 줄의 빈 곳을 눌러도 그 줄의 이름(data-row-link 를 단 링크나 단추)을 누른 것과 같게 한다.
 * 이름은 진짜 링크로 남아 새 탭으로 열거나 Tab 으로 갈 수 있다.
 */
export function pressRow(event, { getSelection, createClick } = BROWSER) {
  const { target, currentTarget: row, ctrlKey, metaKey, shiftKey } = event
  // 줄에서 띄운 창은 화면에서는 줄 밖에 있지만 React 에서는 줄 안이라 여기까지 온다.
  if (!row.contains(target) || target.closest(INTERACTIVE) || getSelection()) return
  row.querySelector('[data-row-link]')?.dispatchEvent(createClick({ bubbles: true, cancelable: true, ctrlKey, metaKey, shiftKey }))
}

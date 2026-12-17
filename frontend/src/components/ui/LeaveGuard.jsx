import { useEffect } from 'react'
import { useBlocker } from 'react-router-dom'
import ConfirmDialog from './ConfirmDialog'
import { blocksLeaving } from './blocksLeaving'

/** 쓰던 글이 있을 때 메뉴나 뒤로 가기를 눌러도 묻지 않고 글을 버리지 않게 한다. */
export default function LeaveGuard({ dirty }) {
  const blocker = useBlocker(({ currentLocation, nextLocation }) =>
    blocksLeaving({ dirty, current: currentLocation, next: nextLocation }),
  )

  // 새로고침하거나 탭을 닫을 때는 브라우저가 묻는다.
  useEffect(() => {
    if (!dirty) return
    const ask = (event) => event.preventDefault()
    window.addEventListener('beforeunload', ask)
    return () => window.removeEventListener('beforeunload', ask)
  }, [dirty])

  return (
    <ConfirmDialog
      open={blocker.state === 'blocked'}
      onClose={() => blocker.reset?.()}
      onConfirm={() => blocker.proceed?.()}
      title="쓰던 글을 버리고 나갈까요?"
      description="아직 보내지 않은 글은 남지 않습니다."
      confirmLabel="버리고 나가기"
      cancelLabel="계속 쓰기"
      tone="danger"
    />
  )
}

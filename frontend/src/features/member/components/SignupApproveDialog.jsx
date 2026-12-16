import { useState } from 'react'
import { Button, Modal } from '@/components/ui'
import { ALL_SCOPE_KEY } from '@/shared/constants/enums'
import { useSpaces } from '@/features/space/queries'
import SpaceCheckList from '@/features/space/components/SpaceCheckList'

// 가입을 승인하면서 어느 공간에 넣을지 정한다. 나중에 공간 화면에서도 넣을 수 있다.
export default function SignupApproveDialog({ request, pending, onClose, onApprove }) {
  const { data: spaces = [] } = useSpaces()
  const [scopeKeys, setScopeKeys] = useState([])

  return (
    <Modal
      open
      onClose={pending ? undefined : onClose}
      title={`${request.name} 님의 가입을 승인할까요?`}
      footer={
        <>
          <Button variant="outline" onClick={onClose} disabled={pending}>
            취소
          </Button>
          <Button onClick={() => onApprove(scopeKeys)} loading={pending}>
            승인
          </Button>
        </>
      }
    >
      <div className="space-y-3">
        <p className="text-sm leading-6 text-slate-600">
          {request.email} · {request.department?.name ?? '부서 미지정'}
        </p>
        <p className="text-sm font-medium text-slate-700">
          들어갈 공간
          <span className="ml-1.5 text-xs font-normal text-slate-400">
            고르지 않으면 전체 공개 자료만 볼 수 있습니다
          </span>
        </p>
        <SpaceCheckList
          spaces={spaces.filter((space) => space.scopeKey !== ALL_SCOPE_KEY)}
          selected={scopeKeys}
          onChange={setScopeKeys}
        />
      </div>
    </Modal>
  )
}

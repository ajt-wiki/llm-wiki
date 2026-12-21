import { Link } from 'react-router-dom'
import DataTable from '@/components/ui/DataTable'
import SpaceName from '@/components/ui/SpaceName'
import StateText from '@/components/ui/StateText'
import { ALL_SCOPE_KEY, SPACE_ROLE_LABELS, SPACE_ROLES } from '@/shared/constants/enums'

const isAll = (space) => space.scopeKey === ALL_SCOPE_KEY

// 공간 목록. 이름을 누르면 구성원을 본다. 이름 바꾸기와 지우기는 그 화면에 있다.
export default function SpaceTable({ spaces, loading, error, onRetry }) {
  return (
    <DataTable
      columns={COLUMNS}
      rows={spaces}
      rowKey="scopeKey"
      loading={loading}
      error={error}
      onRetry={onRetry}
      tableClassName="sm:min-w-[640px]"
      stackOnNarrow
    />
  )
}

const COLUMNS = [
  {
    key: 'name',
    header: '공간',
    className: 'cell-name',
    render: (space) => (
      <>
        {isAll(space) ? (
          <SpaceName scopeKey={space.scopeKey} name={space.name} className="font-semibold text-slate-900" />
        ) : (
          <Link
            to={`/spaces/${space.scopeKey}`}
            data-row-link
            className="focus-ring inline-flex max-w-full rounded-sm font-semibold text-slate-900 hover:text-primary-700 hover:underline"
          >
            <SpaceName scopeKey={space.scopeKey} name={space.name} />
          </Link>
        )}
        {/* 처리할 수 있는 사람에게만 센다. 공간을 눌러 구성원 화면에서 승인한다. */}
        {space.joinRequestCount > 0 && (
          <StateText tone="warning" className="mt-1">
            들어가기 요청 {space.joinRequestCount}건
          </StateText>
        )}
      </>
    ),
  },
  {
    key: 'myRole',
    header: '내 역할',
    render: (space) => {
      if (isAll(space)) {
        return space.canManage ? (
          <span className="font-semibold text-slate-900">최고관리자</span>
        ) : (
          <span className="text-slate-500">보기</span>
        )
      }
      if (!space.myRole) return <span className="text-slate-500">들어가 있지 않음</span>
      return (
        <span className={space.myRole === SPACE_ROLES.MANAGER ? 'font-semibold text-slate-900' : undefined}>
          {SPACE_ROLE_LABELS[space.myRole]}
        </span>
      )
    },
  },
  {
    key: 'members',
    header: '볼 수 있는 사람',
    className: 'tabular-nums',
    render: (space) => (isAll(space) ? '모든 사람' : `${space.memberCount}명`),
  },
  {
    key: 'managers',
    header: '승인하는 사람',
    className: 'tabular-nums',
    render: (space) => {
      if (isAll(space)) return '최고관리자'
      // 승인할 사람이 없으면 올라온 자료가 계속 기다린다.
      if (space.managerCount === 0) return <StateText tone="warning">관리자 없음</StateText>
      return `관리자 ${space.managerCount}명`
    },
  },
]

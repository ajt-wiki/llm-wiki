import { useState } from 'react'
import { Plus } from 'lucide-react'
import { Button, useToast } from '@/components/ui'
import { useAuth } from '@/hooks/useAuth'
import { useCreateSpace, useSpaces } from '../queries'
import SpaceNameDialog from '../components/SpaceNameDialog'
import SpaceTable from '../components/SpaceTable'

const NO_ITEMS = []

// 공간 목록. 들어가 있는 공간이 보이고, 최고관리자에게는 들어가지 않은 공간도 이름과 인원까지 보인다.
export default function SpaceListPage() {
  const toast = useToast()
  const { isSuperAdmin } = useAuth()
  const { data: spaces = NO_ITEMS, isLoading, error, refetch } = useSpaces()
  const [creating, setCreating] = useState(false)
  const createMutation = useCreateSpace()

  return (
    <section>
      <div className="mb-4 flex flex-wrap items-center justify-between gap-x-6 gap-y-3">
        <p className="min-w-0 flex-[1_1_20rem] text-sm leading-6 break-keep text-slate-600">
          들어가 있는 공간의 자료와 위키만 볼 수 있습니다.
        </p>
        {isSuperAdmin && (
          <Button className="h-9 font-semibold" onClick={() => setCreating(true)}>
            <Plus className="size-4" /> 공간 만들기
          </Button>
        )}
      </div>
      <SpaceTable spaces={spaces} loading={isLoading} error={error} onRetry={refetch} />

      {creating && (
        <SpaceNameDialog
          title="공간 만들기"
          confirmLabel="만들기"
          pending={createMutation.isPending}
          onClose={() => setCreating(false)}
          onConfirm={(name) =>
            createMutation.mutate(
              { name },
              {
                onSuccess: () => {
                  setCreating(false)
                  toast.success('공간을 만들었습니다. 지금은 내가 관리자입니다.')
                },
                onError: (error) => toast.error(error?.message ?? '처리하지 못했습니다. 다시 시도해주세요.'),
              },
            )
          }
        />
      )}
    </section>
  )
}

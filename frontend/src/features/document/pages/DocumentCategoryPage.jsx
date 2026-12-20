import { useMemo, useState } from 'react'
import { Button, ConfirmDialog, DataTable, EmptyState, Select, useToast } from '@/components/ui'
import AddNameForm from '@/components/ui/AddNameForm'
import SpaceName from '@/components/ui/SpaceName'
import SectionBar, { BackLink } from '@/components/layout/SectionBar'
import { useManagedSpaces } from '@/features/space/queries'
import { useAllDocumentCategories, useCreateDocumentCategory, useDeleteDocumentCategory } from '../queries'
import { ADMIN_INSTRUCTION_CATEGORY } from '@/shared/constants/enums'
import DocumentCategoryFormModal from '../components/DocumentCategoryFormModal'

const CATEGORY_NAME_MAX_LENGTH = 20
const NO_ITEMS = []

// Figma 4-8R — 원본문서 카테고리 관리.
// 카테고리는 공간마다 따로 둔다. 관리하는 공간의 것만 보인다.
export default function DocumentCategoryPage() {
  const toast = useToast()
  const [pickedScopeKey, setNewScopeKey] = useState('')
  const [spaceFilter, setSpaceFilter] = useState('')
  const [editing, setEditing] = useState(null)
  const [deleting, setDeleting] = useState(null)

  // 볼 수 있는 모든 공간의 카테고리를 한 번에 받아, 고칠 수 있는 공간의 것만 보여준다.
  const categoriesQuery = useAllDocumentCategories()
  const { data: allCategories = NO_ITEMS, isLoading } = categoriesQuery
  // 어느 공간을 관리하는지 모르면 카테고리를 하나도 보이지 못한다. 그것도 불러오지 못한 것으로 본다.
  const spacesQuery = useManagedSpaces()
  const spaces = spacesQuery.data
  const loadError = categoriesQuery.error ?? (spacesQuery.isError ? spacesQuery.error : null)
  // 관리하는 공간이 하나뿐이면 고를 것이 없다.
  const newScopeKey = pickedScopeKey || (spaces.length === 1 ? spaces[0].scopeKey : '')
  const createMutation = useCreateDocumentCategory()
  const deleteMutation = useDeleteDocumentCategory()

  const spaceNames = useMemo(() => new Map(spaces.map((space) => [space.scopeKey, space.name])), [spaces])
  const categories = useMemo(
    () => allCategories.filter((category) => spaceNames.has(category.scopeKey)),
    [allCategories, spaceNames],
  )

  // 서버는 공간끼리 묶어 내려주지만 화면에서는 이름순으로만 보여준다(S15P11B106-322).
  const filteredCategories = useMemo(
    () =>
      categories
        .filter((category) => !spaceFilter || category.scopeKey === spaceFilter)
        .sort((a, b) => a.name.localeCompare(b.name, 'ko')),
    [categories, spaceFilter],
  )

  function handleAdd(name, reset) {
    createMutation.mutate(
      { scopeKey: newScopeKey, name, description: '' },
      {
        onSuccess: () => {
          reset()
          toast.success('카테고리를 추가했습니다.')
        },
        onError: (error) => {
          if (error?.status === 409) toast.error('같은 이름의 카테고리가 이미 있습니다.')
          else toast.error('카테고리를 추가하지 못했습니다.')
        },
      },
    )
  }

  function handleDelete() {
    if (!deleting) return
    deleteMutation.mutate(deleting.documentCategoryId, {
      onSuccess: () => {
        setDeleting(null)
        toast.success('카테고리를 지웠습니다.')
      },
      onError: (error) => {
        if (error?.status === 409) {
          toast.error(error.message ?? '문서가 있는 카테고리는 지울 수 없습니다.')
        } else {
          toast.error('카테고리를 지우지 못했습니다.')
        }
        setDeleting(null)
      },
    })
  }

  const columns = [
    {
      key: 'name',
      header: '카테고리',
      className: 'cell-name truncate',
      render: (category) => (
        <span className="font-semibold text-slate-900" title={category.name}>
          {category.name}
        </span>
      ),
    },
    {
      key: 'space',
      header: '공간',
      render: (category) => <SpaceName scopeKey={category.scopeKey} name={spaceNames.get(category.scopeKey)} className="max-w-40" />,
    },
    {
      key: 'documents',
      header: '문서',
      className: 'tabular-nums',
      // 서버가 센 수다(documentCount). 지울 수 있는지와 같은 기준이라 승인 전 자료도 들어간다.
      render: (category) => `${category.documentCount ?? 0}개`,
    },
    {
      key: 'actions',
      header: '',
      className: 'py-1.5',
      render: (category) => {
        const count = category.documentCount ?? 0
        // AI 로 위키를 고칠 때 지시를 남기는 카테고리다. 서버가 이 이름으로 찾으므로 바꾸거나 지우지 못한다.
        const locked = category.name === ADMIN_INSTRUCTION_CATEGORY
        const lockedReason = locked ? 'AI로 위키를 고칠 때 쓰는 카테고리라 바꾸거나 지울 수 없습니다.' : undefined
        return (
          <div className="ml-auto flex gap-1">
            <Button size="sm" variant="ghost" disabled={locked} title={lockedReason} onClick={() => setEditing(category)}>
              고치기
            </Button>
            <Button
              size="sm"
              variant="ghost"
              disabled={locked || count > 0}
              title={lockedReason ?? (count > 0 ? `문서 ${count}개가 있어 지울 수 없습니다.` : undefined)}
              onClick={() => setDeleting(category)}
            >
              지우기
            </Button>
          </div>
        )
      },
    },
  ]

  return (
    <section>
      <SectionBar>
        <BackLink to="/admin/documents/source">원본 문서</BackLink>
      </SectionBar>
      <p className="mb-3 text-sm leading-6 break-keep text-slate-600">
        문서가 들어 있는 카테고리는 문서를 다른 곳으로 옮긴 뒤에 지울 수 있습니다.
      </p>
      <div className="mb-3 flex flex-wrap items-start justify-between gap-x-6 gap-y-2.5">
        <AddNameForm
          label="새 카테고리 이름"
          maxLength={CATEGORY_NAME_MAX_LENGTH}
          pending={createMutation.isPending}
          blockedReason={newScopeKey ? '' : '어느 공간에 추가할지 왼쪽에서 골라 주세요.'}
          onAdd={handleAdd}
        >
          <div className="w-44 shrink-0">
            <Select
              aria-label="카테고리를 추가할 공간"
              className="h-9"
              placeholder="추가할 공간"
              value={newScopeKey}
              onChange={(event) => setNewScopeKey(event.target.value)}
              options={spaces.map((space) => ({ value: space.scopeKey, label: space.name }))}
            />
          </div>
        </AddNameForm>
        <div className="w-44 shrink-0">
          <Select
            aria-label="공간별로 보기"
            className="h-9"
            value={spaceFilter}
            onChange={(event) => setSpaceFilter(event.target.value)}
            options={[
              { value: '', label: `모든 공간 ${categories.length}` },
              ...spaces.map((space) => ({
                value: space.scopeKey,
                label: `${space.name} ${categories.filter((category) => category.scopeKey === space.scopeKey).length}`,
              })),
            ]}
          />
        </div>
      </div>
      <DataTable
        columns={columns}
        rows={filteredCategories}
        rowKey="documentCategoryId"
        loading={isLoading}
        error={loadError}
        onRetry={() => Promise.all([categoriesQuery.refetch(), spacesQuery.refetch()])}
        tableClassName="min-w-[560px]"
        emptyState={<EmptyState title="카테고리가 없습니다" />}
      />

      <DocumentCategoryFormModal
        open={Boolean(editing)}
        mode="edit"
        scopeKey={editing?.scopeKey}
        category={editing}
        spaceName={spaceNames.get(editing?.scopeKey)}
        documentCount={editing?.documentCount ?? 0}
        onClose={() => setEditing(null)}
        onSaved={() => setEditing(null)}
      />

      <ConfirmDialog
        open={Boolean(deleting)}
        onClose={() => setDeleting(null)}
        onConfirm={handleDelete}
        title="카테고리를 지울까요?"
        description={`「${deleting?.name ?? ''}」 카테고리를 지우면 자료를 올릴 때 고를 수 없습니다.`}
        confirmLabel="지우기"
        tone="danger"
        loading={deleteMutation.isPending}
      />
    </section>
  )
}

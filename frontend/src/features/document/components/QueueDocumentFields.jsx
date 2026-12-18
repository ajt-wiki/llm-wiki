import { useState } from 'react'
import { ChevronDown } from 'lucide-react'
import { Button, Modal, useToast } from '@/components/ui'
import { SCHEDULE_VISIBILITY } from '@/shared/constants/enums'
import ScheduleScopeField from '@/components/calendar/ScheduleScopeField'
import { useManagedSpaces, useSpaces } from '@/features/space/queries'
import { useDocumentCategories, useUpdateDocument } from '../queries'

const FILLED = 'border-slate-300 bg-white text-slate-900'
const MISSING = 'border-amber-500 bg-white font-semibold text-amber-700'
const DISABLED = 'cursor-not-allowed border-slate-200 bg-slate-50 text-slate-500'

function QueueSelect({ tone, children, ...props }) {
  return (
    <div className="relative w-full min-w-40">
      <select
        className={`focus-ring w-full appearance-none rounded-lg border px-3 pr-8 h-9 text-left text-sm ${tone}`}
        {...props}
      >
        {children}
      </select>
      <ChevronDown className="pointer-events-none absolute top-1/2 right-3 size-4 -translate-y-1/2 text-slate-400" />
    </div>
  )
}

// 문서는 공간 하나에 들어간다. 카테고리는 공간마다 따로라 공간을 바꾸면 카테고리를 다시 고른다.
// 서버는 공간과 카테고리를 함께 받으므로 여기서는 화면에만 담고, 카테고리를 고를 때 저장한다.
export function QueueSpaceSelect({ item, onApplied }) {
  const { data: spaces } = useManagedSpaces()

  return (
    <QueueSelect
      aria-label={`${item.originalFileName} 공간`}
      tone={item.scopeKey ? FILLED : MISSING}
      value={item.scopeKey ?? ''}
      onChange={(event) => {
        const space = spaces.find((candidate) => candidate.scopeKey === event.target.value)
        if (!space) return
        onApplied({
          scopeKey: space.scopeKey,
          spaceName: space.name,
          documentCategoryId: null,
          documentCategoryName: null,
        })
      }}
    >
      <option value="" disabled>
        공간 고르기
      </option>
      {spaces.map((space) => (
        <option key={space.scopeKey} value={space.scopeKey}>
          {space.name}
        </option>
      ))}
    </QueueSelect>
  )
}

export function QueueCategorySelect({ item, onApplied }) {
  const toast = useToast()
  const { data: categories = [] } = useDocumentCategories(item.scopeKey)
  const updateMutation = useUpdateDocument(item.documentId)
  const spaceSelected = Boolean(item.scopeKey)

  function updateCategory(event) {
    const category = categories.find(
      (candidate) => String(candidate.documentCategoryId) === event.target.value,
    )
    if (!category) return
    updateMutation.mutate(
      { documentCategoryId: category.documentCategoryId, scopeKey: item.scopeKey },
      {
        onSuccess: () =>
          onApplied({
            documentCategoryId: category.documentCategoryId,
            documentCategoryName: category.name,
          }),
        // 같은 파일이 이미 있는 공간이면 여기서 거절된다. 알리지 않으면 고른 값이 조용히 되돌아가 보인다.
        onError: (error) => toast.error(error?.message ?? '카테고리를 정하지 못했습니다.'),
      },
    )
  }

  return (
    <QueueSelect
      aria-label={`${item.originalFileName} 카테고리`}
      tone={item.documentCategoryId ? FILLED : spaceSelected ? MISSING : DISABLED}
      value={item.documentCategoryId ?? ''}
      disabled={!spaceSelected || updateMutation.isPending}
      onChange={updateCategory}
    >
      <option value="" disabled>
        {!spaceSelected
          ? '공간을 먼저 고르세요'
          : categories.length === 0
            ? '카테고리가 없습니다'
            : '카테고리 고르기'}
      </option>
      {categories.map((category) => (
        <option key={category.documentCategoryId} value={category.documentCategoryId}>
          {category.name}
        </option>
      ))}
    </QueueSelect>
  )
}

// 일정 파일에서 뽑은 일정은 공간 여러 개에 함께 보일 수 있다.
export function QueueScheduleScopeButton({ item, onApplied }) {
  const { data: spaces = [] } = useSpaces()
  const [draft, setDraft] = useState(null)
  const scopeKeys = item.scopeKeys ?? []
  const isAll = item.visibilityType === SCHEDULE_VISIBILITY.ALL
  const names = scopeKeys.map(
    (key) => spaces.find((space) => space.scopeKey === key)?.name ?? '공간',
  )
  const label =
    isAll
      ? '전체 공개'
      : names.length > 1
        ? `${names[0]} 외 ${names.length - 1}`
        : (names[0] ?? '공간 고르기')
  const incomplete = draft?.visibilityType !== SCHEDULE_VISIBILITY.ALL && !draft?.scopeKeys.length

  return (
    <>
      <button
        type="button"
        onClick={() =>
          setDraft({ visibilityType: isAll ? SCHEDULE_VISIBILITY.ALL : SCHEDULE_VISIBILITY.SPACE, scopeKeys })
        }
        className={`focus-ring flex w-full min-w-40 items-center justify-between gap-3 rounded-lg border px-3 h-9 text-left text-sm ${
          isAll || names.length ? FILLED : MISSING
        }`}
      >
        <span className="truncate">{label}</span>
        <ChevronDown className="size-4 shrink-0 text-slate-400" />
      </button>
      <Modal
        open={Boolean(draft)}
        onClose={() => setDraft(null)}
        title="이 파일의 일정을 누구에게 보일까요?"
        footer={
          <>
            <Button variant="outline" onClick={() => setDraft(null)}>
              취소
            </Button>
            <Button
              disabled={incomplete}
              onClick={() => {
                onApplied(draft)
                setDraft(null)
              }}
            >
              적용
            </Button>
          </>
        }
      >
        {draft && (
          <ScheduleScopeField
            visibilityType={draft.visibilityType}
            scopeKeys={draft.scopeKeys}
            onChange={setDraft}
          />
        )}
      </Modal>
    </>
  )
}

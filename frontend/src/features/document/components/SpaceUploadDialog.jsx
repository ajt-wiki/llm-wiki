import { useState } from 'react'
import { X } from 'lucide-react'
import { Button, ConfirmDialog, Modal, Select, Spinner, useToast } from '@/components/ui'
import LoadError from '@/components/ui/LoadError'
import DropArea from '@/components/ui/DropArea'
import StateText from '@/components/ui/StateText'
import { ALL_SCOPE_KEY, FILE_ACCEPT } from '@/shared/constants/enums'
import { useReadableSpaces } from '@/features/space/queries'
import { fileSizeLabel, splitFileName } from '@/shared/lib/fileLabel'
import { useDocumentCategories, useUploadDocuments } from '../queries'
import { checkUploadFiles, formatNames } from '../uploadFileChecks'
import { validateWikiSourceFile } from '../validateWikiSourceFile'
import { FileTypeMark } from './FileCell'

const NO_ITEMS = []

// 파일과 공간, 카테고리를 정해 올린다. 내가 관리하지 않는 공간이면 관리자의 승인을 기다린다.
// initialScopeKey: 빈 공간에서 「자료 올리기」를 누르면 그 공간을 미리 골라 둔다.
export default function SpaceUploadDialog({ onClose, initialScopeKey = '' }) {
  const toast = useToast()
  const spacesQuery = useReadableSpaces()
  const spaces = spacesQuery.data
  const [scopeKey, setScopeKey] = useState(initialScopeKey)
  const [categoryId, setCategoryId] = useState('')
  const [items, setItems] = useState([]) // { file, state: ready|uploading|done|failed, message }
  const [checked, setChecked] = useState(false) // 올리기를 눌러 봐야 빠뜨린 곳을 알린다.
  const categoriesQuery = useDocumentCategories(scopeKey)
  const { data: categories = NO_ITEMS, isSuccess: categoriesLoaded } = categoriesQuery
  const uploadMutation = useUploadDocuments()
  const space = spaces.find((item) => item.scopeKey === scopeKey)
  const noReviewer = space && space.scopeKey !== ALL_SCOPE_KEY && space.managerCount === 0
  const noCategory = scopeKey && categoriesLoaded && categories.length === 0
  const uploading = items.some((item) => item.state === 'uploading')
  const waiting = items.filter((item) => item.state !== 'done')
  const [leaving, setLeaving] = useState(false)
  // 파일을 골라 둔 채 Esc 나 × 를 잘못 누르면 처음부터 다시 골라야 한다.
  const close = () => (waiting.length > 0 ? setLeaving(true) : onClose())

  async function addFiles(fileList) {
    const { accepted, errorMessage } = await checkUploadFiles(fileList, {
      accept: FILE_ACCEPT.WIKI_SOURCE,
      validateFileContent: validateWikiSourceFile,
      queuedCount: waiting.length,
      queuedBytes: waiting.reduce((sum, item) => sum + item.file.size, 0),
      queued: items.map((item) => item.file),
    })
    if (errorMessage) toast.error(errorMessage)
    setItems((current) => [...current, ...accepted.map((file) => ({ file, state: 'ready' }))])
  }

  async function upload() {
    setChecked(true)
    if (!waiting.length || !scopeKey || !categoryId) return
    const patch = (file, changes) =>
      setItems((current) => current.map((item) => (item.file === file ? { ...item, ...changes } : item)))

    waiting.forEach(({ file }) => patch(file, { state: 'uploading', message: null }))
    // 파일마다 따로 보낸다. 한 번에 보내면 하나가 이미 있는 파일일 때 나머지까지 거절된다.
    const results = await Promise.all(
      waiting.map(async ({ file }) => {
        try {
          const { approvalStatus } = await uploadMutation.mutateAsync({
            files: [file],
            documentCategoryId: categoryId,
            scopeKey,
          })
          patch(file, { state: 'done' })
          return approvalStatus
        } catch (error) {
          patch(file, { state: 'failed', message: error?.message ?? '올리지 못했습니다.' })
          return null
        }
      }),
    )
    // 못 올린 파일이 있으면 닫지 않는다. 무엇이 왜 안 됐는지 보고 다시 올릴 수 있어야 한다.
    if (results.includes(null)) return
    toast.success(
      results.includes('pending')
        ? '승인을 요청했습니다. 공간 관리자가 확인하면 AI가 읽습니다.'
        : '자료를 올렸습니다. AI가 읽고 위키에 반영합니다.',
    )
    onClose()
  }

  return (
    <Modal
      open
      size="lg"
      title="자료 올리기"
      description="내가 관리하는 공간이면 AI가 바로 읽고, 아니면 공간 관리자가 승인한 뒤 읽습니다."
      onClose={uploading ? undefined : close}
      closeOnOverlay={false}
      footer={
        <>
          <Button variant="outline" disabled={uploading} onClick={close}>
            닫기
          </Button>
          <Button loading={uploading} onClick={upload}>
            {waiting.length > 1 ? `${waiting.length}개 올리기` : '올리기'}
          </Button>
        </>
      }
    >
      <div className="space-y-4">
        <div>
          <DropArea
            accept={FILE_ACCEPT.WIKI_SOURCE}
            hint={`${formatNames(FILE_ACCEPT.WIKI_SOURCE)}. 파일 하나에 20MB까지`}
            disabled={uploading}
            onFiles={addFiles}
          />
          {checked && !items.length && <p className="mt-1.5 text-xs text-rose-600">올릴 파일을 골라 주세요.</p>}
        </div>

        {items.length > 0 && (
          <ul className="max-h-48 divide-y divide-slate-200 overflow-y-auto border-y border-slate-200" aria-live="polite">
            {items.map((item) => (
              <UploadItem
                key={`${item.file.name}-${item.file.size}-${item.file.lastModified}`}
                item={item}
                onRemove={() => setItems((current) => current.filter((other) => other !== item))}
              />
            ))}
          </ul>
        )}

        <div className="grid gap-3 sm:grid-cols-2">
          <Select
            label="공간"
            placeholder="공간 고르기"
            value={scopeKey}
            disabled={uploading}
            error={
              spacesQuery.isError && spaces.length === 0 ? (
                <LoadError
                  compact
                  error={spacesQuery.error}
                  onRetry={spacesQuery.refetch}
                  title="공간 목록을 불러오지 못했습니다."
                  className="inline text-xs leading-normal text-inherit"
                />
              ) : checked && !scopeKey ? (
                '어느 공간에 올릴지 골라 주세요.'
              ) : undefined
            }
            onChange={(event) => {
              setScopeKey(event.target.value)
              setCategoryId('')
            }}
            options={spaces.map((item) => ({ value: item.scopeKey, label: item.name }))}
          />
          <Select
            label="카테고리"
            placeholder={scopeKey ? '카테고리 고르기' : '공간을 먼저 고르세요'}
            value={categoryId}
            disabled={!scopeKey || uploading}
            error={
              !categoriesQuery.data && categoriesQuery.isError ? (
                <LoadError
                  compact
                  error={categoriesQuery.error}
                  onRetry={categoriesQuery.refetch}
                  title="카테고리를 불러오지 못했습니다."
                  className="inline text-xs leading-normal text-inherit"
                />
              ) : checked && scopeKey && !categoryId && !noCategory ? (
                '카테고리를 골라 주세요.'
              ) : undefined
            }
            onChange={(event) => setCategoryId(event.target.value)}
            options={categories.map((item) => ({ value: item.documentCategoryId, label: item.name }))}
          />
        </div>
        {noCategory && (
          <p className="text-sm text-amber-700">
            이 공간에는 아직 카테고리가 없습니다. 공간 관리자가 카테고리를 만들어야 올릴 수 있습니다.
          </p>
        )}
        {noReviewer && (
          <p className="text-sm text-amber-700">
            이 공간에는 관리자가 없어 지금 올리면 승인할 사람이 없습니다. 최고관리자에게 알려 주세요.
          </p>
        )}
      </div>
      <ConfirmDialog
        open={leaving}
        onClose={() => setLeaving(false)}
        onConfirm={onClose}
        title="올리지 않고 닫을까요?"
        description={`고른 파일 ${waiting.length}개는 아직 올라가지 않았습니다.`}
        confirmLabel="닫기"
        cancelLabel="계속 올리기"
      />
    </Modal>
  )
}

function UploadItem({ item, onRemove }) {
  const { name, extension } = splitFileName(item.file.name)
  return (
    <li className="flex items-center gap-2.5 py-2 text-sm">
      <FileTypeMark extension={extension} />
      <div className="min-w-0 flex-1">
        <p className="truncate font-semibold text-slate-900" title={item.file.name}>
          {name}
        </p>
        <p className={item.state === 'failed' ? 'text-xs text-rose-700' : 'text-xs text-slate-500'}>
          {item.message ?? fileSizeLabel(item.file.size)}
        </p>
      </div>
      {item.state === 'uploading' && <Spinner size="sm" />}
      {item.state === 'done' && <StateText tone="success">올림</StateText>}
      {(item.state === 'ready' || item.state === 'failed') && (
        <button
          type="button"
          onClick={onRemove}
          aria-label={`${item.file.name} 빼기`}
          className="focus-ring grid size-8 shrink-0 place-items-center rounded-lg text-slate-500 hover:bg-slate-100 hover:text-slate-900"
        >
          <X className="size-4" />
        </button>
      )}
    </li>
  )
}

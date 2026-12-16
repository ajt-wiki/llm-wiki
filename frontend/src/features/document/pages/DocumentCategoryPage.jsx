import { useMemo, useRef, useState } from 'react'
import { Link } from 'react-router-dom'
import { AlertTriangle, Check, ChevronLeft, Info, Plus } from 'lucide-react'
import { Button, Modal, Select, useToast } from '@/components/ui'
import { useManagedSpaces } from '@/features/space/queries'
import { sanitizePlainName } from '@/shared/lib/sanitizePlainName'
import {
  useAllDocumentCategories,
  useCreateDocumentCategory,
  useDeleteDocumentCategory,
  useDocuments,
} from '../queries'
import DocumentCategoryFormModal from '../components/DocumentCategoryFormModal'

const CATEGORY_TONES = [
  'bg-blue-100 text-blue-700',
  'bg-rose-100 text-rose-700',
  'bg-emerald-100 text-emerald-700',
  'bg-amber-100 text-amber-700',
  'bg-violet-100 text-violet-700',
  'bg-cyan-100 text-cyan-700',
  'bg-slate-200 text-slate-600',
]

const CATEGORY_NAME_MAX_LENGTH = 20

// Figma 4-8R — 원본문서 카테고리 관리.
// 카테고리는 공간마다 따로 둔다. 관리하는 공간의 것만 보인다.
export default function DocumentCategoryPage() {
  const toast = useToast()
  const [newName, setNewName] = useState('')
  const [newScopeKey, setNewScopeKey] = useState('')
  const [spaceFilter, setSpaceFilter] = useState('')
  const [editing, setEditing] = useState(null)
  const [deleting, setDeleting] = useState(null)
  const categoryNameComposingRef = useRef(false)
  const categoryNameInputRef = useRef(null)

  // 볼 수 있는 모든 공간의 카테고리를 한 번에 받아, 고칠 수 있는 공간의 것만 보여준다.
  const { data: allCategories = [], isLoading } = useAllDocumentCategories()
  const { data: documentData } = useDocuments({ page: 1, size: 100 })
  const { data: spaces } = useManagedSpaces()
  const createMutation = useCreateDocumentCategory()
  const deleteMutation = useDeleteDocumentCategory()
  const documents = useMemo(() => documentData?.items ?? [], [documentData])

  const documentCounts = useMemo(
    () =>
      documents.reduce((counts, document) => {
        const key = document.documentCategoryId
        counts[key] = (counts[key] ?? 0) + 1
        return counts
      }, {}),
    [documents],
  )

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

  function handleAdd() {
    const name = newName.trim()
    if (!name || !newScopeKey || createMutation.isPending) return
    createMutation.mutate(
      { scopeKey: newScopeKey, name, description: '' },
      {
        onSuccess: () => {
          setNewName('')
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
        toast.success('카테고리를 삭제했습니다.')
      },
      onError: (error) => {
        if (error?.status === 409) {
          toast.error('문서가 있는 카테고리는 삭제할 수 없습니다.')
        } else {
          toast.error('삭제하지 못했습니다.')
        }
        setDeleting(null)
      },
    })
  }

  return (
    <section className="space-y-5">
      <Link
        to="/admin/documents"
        className="focus-ring inline-flex cursor-pointer items-center gap-1.5 rounded-md text-sm font-semibold text-slate-500 hover:text-primary-600"
      >
        <ChevronLeft className="size-4" />
        문서 관리
      </Link>

      <div className="overflow-hidden rounded-2xl border border-slate-200 bg-white shadow-sm">
        <header className="flex flex-wrap items-start justify-between gap-4 px-5 py-4">
          <div>
            <div className="flex items-center gap-2">
              <h2 className="text-lg font-bold text-slate-900">카테고리 현황</h2>
              <span className="rounded-full bg-primary-50 px-2 py-0.5 text-xs font-bold text-primary-600">
                {categories.length}개
              </span>
            </div>
            <p className="mt-1 text-xs text-slate-400">
              원본 문서를 분류하는 체계입니다. 업로드 시 선택지로 노출됩니다.
            </p>
          </div>
          <span className="rounded-lg bg-slate-50 px-3 py-2 text-xs text-slate-400">
            전체 문서 <strong className="ml-1 text-slate-700">{documents.length}건</strong>
          </span>
        </header>

        <div className="mx-5 mb-4 flex min-w-0 items-center gap-2 rounded-xl border border-primary-200 bg-primary-50/40 p-3">
          <span className="flex shrink-0 items-center gap-2 text-sm font-bold text-slate-700">
            <span className="flex size-7 items-center justify-center rounded-lg bg-gradient-to-br from-blue-500 to-violet-600 text-white">
              <Plus className="size-4" />
            </span>
            카테고리 추가
          </span>
          {/* 공간을 먼저(왼쪽) 고르고, 카테고리명을 적는다. */}
          <Select
            aria-label="카테고리를 추가할 공간"
            placeholder="공간 선택"
            value={newScopeKey}
            onChange={(event) => setNewScopeKey(event.target.value)}
            options={spaces.map((space) => ({ value: space.scopeKey, label: space.name }))}
            className="w-52"
          />
          <div className="min-w-0 flex-1">
            <input
              ref={categoryNameInputRef}
              value={newName}
              maxLength={CATEGORY_NAME_MAX_LENGTH}
              onCompositionStart={() => {
                categoryNameComposingRef.current = true
              }}
              onCompositionEnd={() => {
                requestAnimationFrame(() => {
                  categoryNameComposingRef.current = false
                  setNewName(sanitizePlainName(categoryNameInputRef.current?.value ?? ''))
                })
              }}
              onChange={(event) => {
                const value = event.target.value
                setNewName(categoryNameComposingRef.current ? value : sanitizePlainName(value))
              }}
              onKeyDown={(event) => {
                if (event.key === 'Enter') handleAdd()
              }}
              placeholder="추가할 카테고리명 입력"
              aria-invalid={newName.length >= CATEGORY_NAME_MAX_LENGTH}
              className="focus-ring h-9 w-full rounded-lg border border-slate-200 bg-white px-3 text-sm text-slate-700 placeholder:text-slate-400"
            />
            {newName.length >= CATEGORY_NAME_MAX_LENGTH && (
              <p className="mt-1 text-xs text-rose-600">
                * 카테고리명은 최대 {CATEGORY_NAME_MAX_LENGTH}자까지 입력할 수 있습니다.
              </p>
            )}
          </div>
          <Button
            size="sm"
            onClick={handleAdd}
            loading={createMutation.isPending}
            disabled={!newName.trim() || !newScopeKey}
            className="min-w-16"
          >
            추가
          </Button>
        </div>

        <div className="mx-5 mb-4 flex items-center gap-2">
          <span className="shrink-0 text-sm font-semibold text-slate-500">공간</span>
          <Select
            aria-label="공간별로 보기"
            value={spaceFilter}
            onChange={(event) => setSpaceFilter(event.target.value)}
            options={[
              { value: '', label: `모든 공간 · ${categories.length}개` },
              ...spaces.map((space) => ({
                value: space.scopeKey,
                label: `${space.name} · ${categories.filter((category) => category.scopeKey === space.scopeKey).length}개`,
              })),
            ]}
            className="w-64"
          />
        </div>

        <div className="overflow-x-auto border-t border-slate-200">
          <table className="w-full min-w-[640px] table-fixed border-collapse text-left">
            <thead className="bg-slate-50 text-xs font-semibold text-slate-500">
              <tr>
                <th className="w-[30%] px-5 py-3 text-left">카테고리명</th>
                <th className="w-[20%] px-3 py-3 text-center">문서 수</th>
                <th className="w-[30%] px-3 py-3 text-center">공간</th>
                <th className="w-[20%] px-5 py-3 text-center">관리</th>
              </tr>
            </thead>
            <tbody>
              {isLoading ? (
                <tr>
                  <td colSpan={4} className="px-5 py-12 text-center text-sm text-slate-400">
                    카테고리를 불러오는 중입니다.
                  </td>
                </tr>
              ) : (
                filteredCategories.map((category, index) => {
                  const count = documentCounts[category.documentCategoryId] ?? 0
                  const deletable = count === 0
                  return (
                    <tr key={category.documentCategoryId} className="border-t border-slate-100">
                      <td className="px-5 py-3">
                        <div className="flex min-w-0 items-center gap-3">
                          <span
                            className={`flex size-8 shrink-0 items-center justify-center rounded-lg text-xs font-bold ${
                              CATEGORY_TONES[index % CATEGORY_TONES.length]
                            }`}
                          >
                            {category.name.slice(0, 1)}
                          </span>
                          <span className="truncate font-semibold text-slate-800" title={category.name}>
                            {category.name}
                          </span>
                        </div>
                      </td>
                      <td className={`px-4 py-3 text-center text-sm font-semibold ${count ? 'text-slate-700' : 'text-slate-400'}`}>
                        {count}건
                      </td>
                      <td className="px-3 py-3 text-center text-sm font-medium text-slate-700">
                        {spaceNames.get(category.scopeKey)}
                      </td>
                      <td className="px-5 py-3">
                        <div className="flex flex-nowrap justify-center gap-2">
                          <Button
                            size="sm"
                            variant="outline"
                            className="whitespace-nowrap"
                            onClick={() => setEditing(category)}
                          >
                            수정
                          </Button>
                          <span className="group relative inline-flex">
                            <Button
                              size="sm"
                              variant="outline"
                              disabled={!deletable}
                              className={`whitespace-nowrap ${
                                deletable ? 'border-rose-200 text-rose-500 hover:bg-rose-50' : ''
                              }`}
                              onClick={() => setDeleting(category)}
                            >
                              삭제
                            </Button>
                            {!deletable && (
                              <span
                                role="tooltip"
                                className="pointer-events-none absolute bottom-[calc(100%+8px)] right-0 z-20 hidden whitespace-nowrap rounded-lg bg-slate-900 px-3 py-2 text-xs font-medium text-white shadow-lg group-hover:block"
                              >
                                문서 {count}건이 있어 삭제할 수 없습니다.
                                <span className="absolute -bottom-1 right-5 size-2 rotate-45 bg-slate-900" />
                              </span>
                            )}
                          </span>
                        </div>
                      </td>
                    </tr>
                  )
                })
              )}
              {!isLoading && filteredCategories.length === 0 && (
                <tr>
                  <td colSpan={4} className="px-5 py-12 text-center text-sm text-slate-400">
                    등록된 카테고리가 없습니다.
                  </td>
                </tr>
              )}
            </tbody>
          </table>
        </div>

        <div className="flex items-center gap-2 border-t border-slate-100 bg-primary-50/40 px-5 py-3 text-xs text-slate-500">
          <Info className="size-4 text-primary-500" />
          문서가 없는 카테고리만 삭제할 수 있습니다. 문서가 있으면 먼저 다른 카테고리로 옮겨 주세요.
        </div>
      </div>

      <DocumentCategoryFormModal
        open={Boolean(editing)}
        mode="edit"
        scopeKey={editing?.scopeKey}
        category={editing}
        spaceName={spaceNames.get(editing?.scopeKey)}
        documentCount={editing ? (documentCounts[editing.documentCategoryId] ?? 0) : 0}
        onClose={() => setEditing(null)}
        onSaved={() => setEditing(null)}
      />

      <CategoryDeleteDialog
        open={Boolean(deleting)}
        category={deleting}
        spaceName={spaceNames.get(deleting?.scopeKey)}
        onClose={() => setDeleting(null)}
        onConfirm={handleDelete}
        loading={deleteMutation.isPending}
      />
    </section>
  )
}

function CategoryDeleteDialog({ open, category, spaceName, onClose, onConfirm, loading }) {
  return (
    <Modal
      open={open}
      onClose={loading ? undefined : onClose}
      closeOnOverlay={!loading}
      showClose={false}
      size="lg"
      footerClassName="grid grid-cols-2 gap-3 bg-slate-50 px-6 py-4"
      footer={
        <>
          <Button variant="outline" onClick={onClose} disabled={loading} fullWidth>
            취소
          </Button>
          <Button variant="danger" onClick={onConfirm} loading={loading} fullWidth>
            삭제
          </Button>
        </>
      }
    >
      <span className="flex size-12 items-center justify-center rounded-2xl bg-rose-50 text-rose-500">
        <AlertTriangle className="size-6" />
      </span>
      <h2 className="mt-4 text-xl font-bold text-slate-900">
        ‘{category?.name}’ 카테고리를 삭제할까요?
      </h2>
      <p className="mt-1.5 text-sm text-slate-500">
        문서가 없는 카테고리라 바로 삭제할 수 있습니다.
      </p>

      <div className="mt-4 flex items-center gap-3 rounded-xl border border-slate-200 bg-slate-50 px-4 py-3">
        <span className="flex size-9 shrink-0 items-center justify-center rounded-lg bg-cyan-100 text-xs font-bold text-cyan-700">
          {category?.name?.slice(0, 1)}
        </span>
        <div>
          <p className="text-sm font-bold text-slate-800">{category?.name}</p>
          <p className="mt-0.5 text-xs text-slate-400">문서 0건 · {spaceName}</p>
        </div>
      </div>

      <div className="mt-3 space-y-2">
        <div className="flex items-center gap-2 rounded-xl bg-emerald-50 px-3 py-2.5 text-xs text-emerald-700">
          <span className="flex size-5 items-center justify-center rounded-full bg-emerald-100">
            <Check className="size-3" />
          </span>
          속한 문서가 없어 옮길 문서도 없습니다. 바로 삭제됩니다.
        </div>
        <div className="flex items-center gap-2 rounded-xl bg-primary-50 px-3 py-2.5 text-xs text-slate-500">
          <Info className="size-4 text-primary-500" />
          업로드 화면의 카테고리 선택지에서 즉시 사라집니다.
        </div>
      </div>
    </Modal>
  )
}

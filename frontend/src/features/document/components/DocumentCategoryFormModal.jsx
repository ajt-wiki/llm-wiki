import { useEffect, useState } from 'react'
import { Modal, Button, Field, Input, Textarea, useToast } from '@/components/ui'
import { categoryErrorText } from '../categoryErrorText'
import { useCreateDocumentCategory, useUpdateDocumentCategory } from '../queries'

// 추가 화면과 같은 이름 제한(20자)에 맞춘다. 설명은 DB(VARCHAR 1000) 안에서 넉넉히 200자로 막는다.
// (S15P11B106-322: 수정 모달에는 입력 제한이 없어 추가 화면과 규칙이 어긋났다.)
const CATEGORY_NAME_MAX_LENGTH = 20
const CATEGORY_DESCRIPTION_MAX_LENGTH = 200

// Figma 4-8-1R — 원본문서 카테고리 추가/수정.
export default function DocumentCategoryFormModal({
  open,
  mode,
  scopeKey,
  category,
  spaceName,
  documentCount = 0,
  onClose,
  onSaved,
}) {
  const toast = useToast()
  const [name, setName] = useState('')
  const [description, setDescription] = useState('')

  const createMutation = useCreateDocumentCategory()
  const updateMutation = useUpdateDocumentCategory()
  const saving = createMutation.isPending || updateMutation.isPending

  useEffect(() => {
    if (!open) return
    setName(mode === 'edit' ? (category?.name ?? '') : '')
    setDescription(mode === 'edit' ? (category?.description ?? '') : '')
  }, [open, mode, category])

  function handleSave() {
    const trimmed = name.trim()
    if (!trimmed || saving) return

    const onSuccess = () => {
      onSaved?.()
      onClose?.()
    }
    const onError = (error) => toast.error(categoryErrorText(error, '카테고리를 저장하지 못했습니다.'))

    if (mode === 'edit') {
      updateMutation.mutate(
        { categoryId: category.documentCategoryId, name: trimmed, description },
        { onSuccess, onError },
      )
    } else {
      createMutation.mutate({ scopeKey, name: trimmed, description }, { onSuccess, onError })
    }
  }

  return (
    <Modal
      open={open}
      onClose={saving ? undefined : onClose}
      closeOnOverlay={!saving}
      onSubmit={handleSave}
      title={mode === 'edit' ? '카테고리 고치기' : '카테고리 추가'}
      description={mode === 'edit' ? `이름을 바꿔도 문서 ${documentCount}개의 분류는 그대로입니다.` : undefined}
      footer={
        <>
          <Button variant="outline" onClick={onClose} disabled={saving}>
            취소
          </Button>
          <Button type="submit" loading={saving} disabled={!name.trim()}>
            저장
          </Button>
        </>
      }
    >
      <div className="space-y-4">
        <Input
          label="이름"
          required
          value={name}
          maxLength={CATEGORY_NAME_MAX_LENGTH}
          onChange={(event) => setName(event.target.value)}
          error={
            name.length >= CATEGORY_NAME_MAX_LENGTH
              ? `이름은 최대 ${CATEGORY_NAME_MAX_LENGTH}자까지 입력할 수 있습니다.`
              : undefined
          }
        />
        {mode === 'edit' && (
          <Field label="공간">
            <div className="flex min-h-10 items-center rounded-lg border border-slate-200 bg-slate-100 px-3 py-2">
              <span className="text-sm text-slate-500">{spaceName}</span>
            </div>
          </Field>
        )}
        <Textarea
          label="설명"
          value={description}
          maxLength={CATEGORY_DESCRIPTION_MAX_LENGTH}
          onChange={(event) => setDescription(event.target.value)}
          placeholder="이 카테고리에 대한 간단한 설명 (선택)"
          rows={2}
          className="h-16 resize-none overflow-y-auto"
          error={
            description.length >= CATEGORY_DESCRIPTION_MAX_LENGTH
              ? `설명은 최대 ${CATEGORY_DESCRIPTION_MAX_LENGTH}자까지 입력할 수 있습니다.`
              : undefined
          }
        />
      </div>
    </Modal>
  )
}

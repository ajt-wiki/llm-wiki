import { useRef, useState } from 'react'
import { AlertTriangle, Check, FileText, Upload } from 'lucide-react'
import { Button, Card, Select, Spinner, useToast } from '@/components/ui'
import { ALL_SCOPE_KEY, FILE_ACCEPT } from '@/shared/constants/enums'
import { useReadableSpaces } from '@/features/space/queries'
import { useDocumentCategories, useUploadDocuments } from '../queries'
import { checkUploadFiles } from '../uploadFileChecks'
import { validateWikiSourceFile } from '../validateWikiSourceFile'

const RESULT_ICON = {
  uploading: <Spinner size="sm" />,
  done: <Check className="size-4 text-emerald-600" />,
  failed: <AlertTriangle className="size-4 text-rose-500" />,
}

// 공간과 카테고리를 고르고 올린다. 내가 관리하지 않는 공간이면 관리자의 승인을 기다린다.
export default function SpaceUploadForm() {
  const toast = useToast()
  const inputRef = useRef(null)
  const { data: spaces } = useReadableSpaces()
  const [scopeKey, setScopeKey] = useState('')
  const [categoryId, setCategoryId] = useState('')
  const [results, setResults] = useState([]) // { name, state, message }
  const { data: categories = [], isSuccess: categoriesLoaded } = useDocumentCategories(scopeKey)
  const uploadMutation = useUploadDocuments()
  const space = spaces.find((item) => item.scopeKey === scopeKey)
  const noReviewer = space && space.scopeKey !== ALL_SCOPE_KEY && space.managerCount === 0
  const uploading = results.some((result) => result.state === 'uploading')

  async function upload(fileList) {
    const { accepted, errorMessage } = await checkUploadFiles(fileList, {
      accept: FILE_ACCEPT.WIKI_SOURCE,
      validateFileContent: validateWikiSourceFile,
    })
    if (errorMessage) toast.error(errorMessage)
    if (accepted.length === 0) return

    setResults(accepted.map((file) => ({ name: file.name, state: 'uploading' })))
    // 파일마다 따로 보낸다. 한 번에 보내면 하나가 이미 있는 파일일 때 나머지까지 거절된다.
    await Promise.all(
      accepted.map(async (file, index) => {
        let result
        try {
          const response = await uploadMutation.mutateAsync({
            files: [file],
            documentCategoryId: categoryId,
            scopeKey,
          })
          result = {
            state: 'done',
            message: response.approvalStatus === 'approved' ? '올렸습니다' : '승인을 요청했습니다',
          }
        } catch (error) {
          result = { state: 'failed', message: error?.message ?? '올리지 못했습니다' }
        }
        setResults((current) =>
          current.map((item, itemIndex) => (itemIndex === index ? { ...item, ...result } : item)),
        )
      }),
    )
  }

  return (
    <Card className="p-5">
      <h2 className="font-bold text-slate-900">자료 올리기</h2>
      <p className="mt-1 text-xs leading-5 text-slate-500">
        올린 자료는 공간 관리자가 승인한 뒤에 AI가 읽고 위키에 반영합니다. 승인 전에는 나와 공간 관리자만 볼 수
        있습니다.
      </p>
      <div className="mt-4 flex flex-wrap items-end gap-3">
        <div className="w-56">
          <Select
            label="공간"
            placeholder="공간 선택"
            value={scopeKey}
            onChange={(event) => {
              setScopeKey(event.target.value)
              setCategoryId('')
            }}
            options={spaces.map((item) => ({ value: item.scopeKey, label: item.name }))}
          />
        </div>
        <div className="w-56">
          <Select
            label="카테고리"
            placeholder={scopeKey ? '카테고리 선택' : '공간을 먼저 고르세요'}
            value={categoryId}
            disabled={!scopeKey}
            onChange={(event) => setCategoryId(event.target.value)}
            options={categories.map((item) => ({ value: item.documentCategoryId, label: item.name }))}
          />
        </div>
        <Button disabled={!categoryId} loading={uploading} onClick={() => inputRef.current?.click()}>
          <Upload className="size-4" /> 파일 고르기
        </Button>
        <input
          ref={inputRef}
          type="file"
          multiple
          hidden
          accept={FILE_ACCEPT.WIKI_SOURCE.map((extension) => `.${extension}`).join(',')}
          onChange={(event) => {
            upload(event.target.files)
            event.target.value = ''
          }}
        />
        <span className="pb-2.5 text-xs text-slate-400">PDF · DOCX · TXT · MD, 파일당 20MB</span>
      </div>
      {scopeKey && categoriesLoaded && categories.length === 0 && (
        <p className="mt-3 text-xs text-amber-700">
          이 공간에는 아직 카테고리가 없습니다. 공간 관리자가 카테고리를 만들어야 올릴 수 있습니다.
        </p>
      )}
      {noReviewer && (
        <p className="mt-3 text-xs text-amber-700">
          이 공간에는 관리자가 없어 지금 올리면 승인할 사람이 없습니다. 최고관리자에게 알려 주세요.
        </p>
      )}
      {results.length > 0 && (
        <ul className="mt-4 space-y-1.5" aria-live="polite">
          {results.map((result, index) => (
            <li key={`${result.name}-${index}`} className="flex items-center gap-2 text-sm">
              <FileText className="size-4 shrink-0 text-slate-400" />
              <span className="min-w-0 truncate font-medium text-slate-700">{result.name}</span>
              <span className="flex shrink-0 items-center gap-1.5 text-xs text-slate-500">
                {RESULT_ICON[result.state]} {result.message}
              </span>
            </li>
          ))}
        </ul>
      )}
    </Card>
  )
}

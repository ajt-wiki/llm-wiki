import { useEffect, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { X } from 'lucide-react'
import { useNavigate } from 'react-router-dom'
import { Button, Field, Input, Select, Textarea, useToast } from '@/components/ui'
import DropArea from '@/components/ui/DropArea'
import LeaveGuard from '@/components/ui/LeaveGuard'
import SectionBar, { BackLink } from '@/components/layout/SectionBar'
import {
  FILE_ACCEPT,
  INQUIRY_ATTACHMENT_MAX_COUNT,
  INQUIRY_PRIORITY,
  INQUIRY_PRIORITY_LABELS,
  MAX_FILE_SIZE_BYTES,
} from '@/shared/constants/enums'
import { qk } from '@/shared/api/queryKeys'
import { cn } from '@/shared/lib/cn'
import { fileSizeLabel } from '@/shared/lib/fileLabel'
import { createInquiry, fetchInquiryAssignees } from '../api'
import { INQUIRY_CONTENT_MAX_LENGTH, INQUIRY_TITLE_MAX_LENGTH, inquiryErrors } from '../inquiryForm'
import { personLabel } from '../personLabel'

const MAX_TOTAL_SIZE = 100 * 1024 * 1024
const NO_ITEMS = []

function FilePreview({ file }) {
  const [previewUrl, setPreviewUrl] = useState('')

  useEffect(() => {
    const url = URL.createObjectURL(file)
    setPreviewUrl(url)
    return () => URL.revokeObjectURL(url)
  }, [file])

  return previewUrl
    ? <img src={previewUrl} alt={file.name} className="size-12 rounded-lg object-cover" />
    : <span className="size-12 rounded-lg bg-slate-100" />
}

// 담당자에게 문의를 보낸다.
export default function CreateInquiryPage() {
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const toast = useToast()
  const [title, setTitle] = useState('')
  const [content, setContent] = useState('')
  const [priority, setPriority] = useState(INQUIRY_PRIORITY.NORMAL)
  const [assigneeId, setAssigneeId] = useState('')
  const [attachments, setAttachments] = useState([])
  const [tried, setTried] = useState(false)
  const { data } = useQuery({ queryKey: qk.inquiries.assignees, queryFn: () => fetchInquiryAssignees() })
  const assignees = data?.items ?? NO_ITEMS

  const mutation = useMutation({
    mutationFn: () => createInquiry({ assigneeId, title: title.trim(), content: content.trim(), priority, attachments }),
    onSuccess: async (inquiry) => {
      await queryClient.invalidateQueries({ queryKey: qk.inquiries.all })
      toast.success('문의를 보냈습니다. 답변은 이 화면에서 확인합니다.')
      navigate('/inquiries', { state: { saved: true, selectedInquiryId: inquiry.inquiryId } })
    },
    onError: (error) => toast.error(error.message ?? '문의를 보내지 못했습니다.'),
  })

  const addFiles = (fileList) => {
    const files = Array.from(fileList)
    const allowed = new Set(FILE_ACCEPT.INQUIRY_IMAGE)
    if (attachments.length + files.length > INQUIRY_ATTACHMENT_MAX_COUNT) {
      toast.error(`그림은 ${INQUIRY_ATTACHMENT_MAX_COUNT}개까지 붙일 수 있습니다.`)
      return
    }
    if (files.some((file) => !allowed.has(file.name.split('.').pop()?.toLowerCase()) || file.size > MAX_FILE_SIZE_BYTES)) {
      toast.error('PNG나 JPG 그림만, 하나에 20MB까지 붙일 수 있습니다.')
      return
    }
    if ([...attachments, ...files].reduce((sum, file) => sum + file.size, 0) > MAX_TOTAL_SIZE) {
      toast.error('그림을 모두 합쳐 100MB까지 붙일 수 있습니다.')
      return
    }
    setAttachments((current) => [...current, ...files])
  }

  // 단추를 꺼 두면 무엇이 빠졌는지 알 수 없다. 눌렀을 때 빠진 칸을 알려 준다.
  const errors = inquiryErrors({ assigneeId, title, content })
  const shown = tried ? errors : {}

  return (
    <section>
      <SectionBar>
        <BackLink to="/inquiries">문의하기</BackLink>
      </SectionBar>
      <form
        className="max-w-2xl space-y-5"
        onSubmit={(event) => {
          event.preventDefault()
          setTried(true)
          if (Object.keys(errors).length === 0 && !mutation.isPending) mutation.mutate()
        }}
      >
        <div className="grid gap-x-4 gap-y-5 sm:grid-cols-2">
          <Select
            label="담당자"
            required
            error={shown.assigneeId}
            placeholder="누구에게 물어볼까요?"
            value={assigneeId}
            onChange={(event) => setAssigneeId(event.target.value)}
            options={assignees.map((assignee) => ({ value: assignee.assigneeId, label: personLabel(assignee) }))}
          />
          <Field label="중요도">
            <div role="radiogroup" aria-label="중요도" className="flex h-10 overflow-hidden rounded-lg border border-slate-300 bg-white">
              {Object.values(INQUIRY_PRIORITY).map((value) => (
                <button
                  key={value}
                  type="button"
                  role="radio"
                  aria-checked={priority === value}
                  onClick={() => setPriority(value)}
                  className={cn(
                    'focus-ring-inset flex-1 border-l border-slate-200 text-sm transition-colors first:border-l-0',
                    priority === value ? 'bg-primary-100 font-bold text-slate-900' : 'text-slate-600 hover:bg-slate-50',
                  )}
                >
                  {INQUIRY_PRIORITY_LABELS[value]}
                </button>
              ))}
            </div>
          </Field>
        </div>
        <Input
          label="제목"
          required
          hint={`한눈에 알 수 있게 짧게 적어 주세요. ${title.length}\u00a0/\u00a0${INQUIRY_TITLE_MAX_LENGTH}자`}
          value={title}
          onChange={(event) => setTitle(event.target.value)}
          maxLength={INQUIRY_TITLE_MAX_LENGTH}
          error={shown.title}
        />
        <Textarea
          label="내용"
          required
          error={shown.content}
          hint={`언제, 어떤 화면에서 생긴 일인지 적으면 답이 빨라집니다. ${content.length}\u00a0/\u00a0${INQUIRY_CONTENT_MAX_LENGTH}자`}
          value={content}
          onChange={(event) => setContent(event.target.value)}
          rows={8}
          maxLength={INQUIRY_CONTENT_MAX_LENGTH}
        />
        <Field label="화면 그림">
          <DropArea
            accept={FILE_ACCEPT.INQUIRY_IMAGE}
            hint={`PNG, JPG. ${INQUIRY_ATTACHMENT_MAX_COUNT}개까지, 하나에 20MB까지`}
            onFiles={addFiles}
            className="py-4"
          />
          {attachments.length > 0 && (
            <ul className="mt-2 divide-y divide-slate-200 border-y border-slate-200">
              {attachments.map((file, index) => (
                <li key={`${file.name}-${file.lastModified}`} className="flex items-center gap-3 py-2 text-sm">
                  <FilePreview file={file} />
                  <div className="min-w-0 flex-1">
                    <p className="truncate font-semibold text-slate-900">{file.name}</p>
                    <p className="text-xs text-slate-500">{fileSizeLabel(file.size)}</p>
                  </div>
                  <button
                    type="button"
                    aria-label={`${file.name} 빼기`}
                    onClick={() => setAttachments((current) => current.filter((_, itemIndex) => itemIndex !== index))}
                    className="focus-ring grid size-8 shrink-0 place-items-center rounded-lg text-slate-500 hover:bg-slate-100 hover:text-slate-900"
                  >
                    <X className="size-4" />
                  </button>
                </li>
              ))}
            </ul>
          )}
        </Field>
        <div className="flex gap-2 border-t border-slate-200 pt-5">
          <Button type="submit" loading={mutation.isPending}>
            문의 보내기
          </Button>
          <Button variant="outline" onClick={() => navigate('/inquiries')}>
            취소
          </Button>
        </div>
      </form>
      <LeaveGuard dirty={Boolean(title.trim() || content.trim() || attachments.length)} />
    </section>
  )
}

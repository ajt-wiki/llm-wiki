import { FileImage } from 'lucide-react'

// 문의에 붙인 그림. 누르면 새 창에서 크게 본다.
export default function InquiryAttachments({ attachments }) {
  if (!attachments?.length) return null
  return (
    <ul className="mt-6 flex flex-wrap gap-3">
      {attachments.map((attachment) => (
        <li key={attachment.attachmentId} className="w-44">
          <a
            href={attachment.downloadUrl}
            target="_blank"
            rel="noreferrer"
            className="focus-ring group block rounded-lg"
          >
            {attachment.downloadUrl ? (
              <img
                src={attachment.downloadUrl}
                alt={attachment.fileName}
                className="h-28 w-full rounded-lg border border-slate-200 object-cover group-hover:border-primary-400"
              />
            ) : (
              <span className="grid h-28 w-full place-items-center rounded-lg border border-slate-200 text-slate-400">
                <FileImage className="size-6" />
              </span>
            )}
            <span className="mt-1 block truncate text-xs text-slate-600 group-hover:underline">
              {attachment.fileName}
            </span>
          </a>
        </li>
      ))}
    </ul>
  )
}

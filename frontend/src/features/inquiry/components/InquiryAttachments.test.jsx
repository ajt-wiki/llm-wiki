import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it } from 'vitest'
import InquiryAttachments from './InquiryAttachments'

describe('InquiryAttachments', () => {
  it('서버가 주는 파일 이름과 그림을 보여 준다', () => {
    const html = renderToStaticMarkup(
      <InquiryAttachments
        attachments={[
          { attachmentId: '7', fileName: '오류_화면.png', mimeType: 'image/png', downloadUrl: '/api/v1/inquiries/3/attachments/7' },
        ]}
      />,
    )
    expect(html).toContain('오류_화면.png')
    expect(html).toContain('src="/api/v1/inquiries/3/attachments/7"')
    expect(html).toContain('alt="오류_화면.png"')
  })

  it('첨부가 없으면 아무것도 그리지 않는다', () => {
    expect(renderToStaticMarkup(<InquiryAttachments attachments={[]} />)).toBe('')
    expect(renderToStaticMarkup(<InquiryAttachments />)).toBe('')
  })
})

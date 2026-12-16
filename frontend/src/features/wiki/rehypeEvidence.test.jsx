import { renderToStaticMarkup } from 'react-dom/server'
import ReactMarkdown from 'react-markdown'
import remarkGfm from 'remark-gfm'
import { describe, expect, it } from 'vitest'
import rehypeEvidence from './rehypeEvidence'

// 각주가 가리키는 문장만 뽑아 본다.
function marked(markdown) {
  const html = renderToStaticMarkup(
    <ReactMarkdown remarkPlugins={[remarkGfm]} rehypePlugins={[rehypeEvidence]}>
      {`${markdown}\n\n[^1]: 가.pdf\n[^2]: 나.pdf`}
    </ReactMarkdown>,
  )
  return [...html.matchAll(/<mark data-notes="([^"]*)">(.*?)<\/mark>/g)].map((match) => [
    match[1],
    match[2].replace(/<[^>]+>/g, ''),
  ])
}

describe('rehypeEvidence', () => {
  it('각주 바로 앞 문장만 묶는다', () => {
    expect(marked('앞 문장입니다. 연차는 15일입니다.[^1]')).toEqual([['1', '연차는 15일입니다.']])
  })

  it('문장마다 각주가 다르면 따로 묶는다', () => {
    expect(marked('연차는 15일입니다.[^1] 3일 전까지 신청합니다.[^2]')).toEqual([
      ['1', '연차는 15일입니다.'],
      ['2', '3일 전까지 신청합니다.'],
    ])
  })

  it('한 문장에 각주가 둘이면 둘 다에 잇는다', () => {
    expect(marked('연차는 15일입니다.[^1][^2]')).toEqual([['1 2', '연차는 15일입니다.']])
  })

  it('굵은 글씨가 섞인 문장도 통째로 묶는다', () => {
    expect(marked('먼저 봅니다. **쉬는 날 3일 전**까지 신청합니다.[^1]')).toEqual([['1', '쉬는 날 3일 전까지 신청합니다.']])
  })

  it('소수점과 날짜의 점에서는 문장을 끊지 않는다', () => {
    expect(marked('시급은 1.5배이고 2026.12.1. 부터 적용합니다.[^1]')).toEqual([
      ['1', '시급은 1.5배이고 2026.12.1. 부터 적용합니다.'],
    ])
  })

  it('목록과 표의 칸도 묶는다', () => {
    expect(marked('- 반차는 하루 전[^1]')).toEqual([['1', '반차는 하루 전']])
    expect(marked('| 종류 | 기한 |\n| --- | --- |\n| 연차 | 3일 전[^2] |')).toEqual([['2', '3일 전']])
  })

  it('각주가 없는 문단은 건드리지 않는다', () => {
    expect(marked('근거가 없는 문장입니다.')).toEqual([])
  })
})

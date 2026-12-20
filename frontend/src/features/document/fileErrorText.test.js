import { describe, expect, it } from 'vitest'
import { fileErrorText } from './fileErrorText'

const texts = { forbidden: '이 파일을 내려받을 권한이 없습니다.', fallback: '파일을 내려받지 못했습니다.' }

describe('파일을 받지 못한 까닭', () => {
  it('권한이 없으면 권한 안내를 쓴다', () => {
    // api/client.js 가 바꾼 오류에는 error.response 가 없다. status 를 본다.
    expect(fileErrorText({ status: 403, message: '권한이 없습니다.' }, texts)).toBe(texts.forbidden)
  })

  it('정리된 버전처럼 서버가 까닭을 알려 주면 그 말을 쓴다', () => {
    expect(fileErrorText({ status: 410, message: '보관 기간이 지나 파일을 정리한 버전입니다.' }, texts)).toBe(
      '보관 기간이 지나 파일을 정리한 버전입니다.',
    )
    expect(fileErrorText({ status: 404, message: '문서를 찾을 수 없습니다.' }, texts)).toBe('문서를 찾을 수 없습니다.')
  })

  it('서버 쪽 문제나 연결 끊김은 기본 안내를 쓴다', () => {
    expect(fileErrorText({ status: 500, message: '서버 처리 중 문제가 발생했습니다.' }, texts)).toBe(texts.fallback)
    expect(fileErrorText({ status: 0, message: '서버에 연결할 수 없습니다.' }, texts)).toBe(texts.fallback)
    expect(fileErrorText(undefined, texts)).toBe(texts.fallback)
  })
})

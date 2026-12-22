import { describe, expect, it } from 'vitest'
import { signupSchema } from './auth'

const form = {
  name: '김민수',
  email: 'minsu@ajt.test',
  departmentId: '1',
  password: 'Abcdefg1!',
  passwordConfirm: 'Abcdefg1!',
}
const accepts = (changes) => signupSchema.safeParse({ ...form, ...changes }).success

describe('signupSchema', () => {
  it('회사 이메일은 길어도 받는다', () => {
    expect(accepts({ email: 'gildong.hong.marketing@very-long-company-name.co.kr' })).toBe(true)
  })

  it('비밀번호는 64자까지 받는다 — 길수록 안전하다', () => {
    const password = `${'Abcdefg1!'.repeat(7)}A`
    expect(password).toHaveLength(64)
    expect(accepts({ password, passwordConfirm: password })).toBe(true)
    expect(accepts({ password: `${password}a`, passwordConfirm: `${password}a` })).toBe(false)
  })

  it('한글이 많아 서버가 암호화하지 못할 만큼 길면 받지 않는다', () => {
    const accepted = `Aa1!${'가'.repeat(22)}`
    const tooLong = `Aa1!${'가'.repeat(23)}`
    expect(accepts({ password: accepted, passwordConfirm: accepted })).toBe(true)
    expect(accepts({ password: tooLong, passwordConfirm: tooLong })).toBe(false)
  })
})

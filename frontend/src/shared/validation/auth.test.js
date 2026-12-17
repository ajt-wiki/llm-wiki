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
})

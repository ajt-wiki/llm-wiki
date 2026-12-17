import { describe, expect, it } from 'vitest'
import { FAILURE_STAGE_LABEL } from './status'

describe('FAILURE_STAGE_LABEL', () => {
  // ai/src/wiki_api/errors.py 의 FailureStage 와 같아야 한다. 빠지면 화면에 영문 값이 그대로 나온다.
  it('AI 서버가 보내는 멈춘 곳을 모두 우리말로 적는다', () => {
    for (const stage of ['context_load', 'agent_start', 'agent_timeout', 'agent_error', 'lint_failed', 'assemble', 'scope_changed']) {
      expect(FAILURE_STAGE_LABEL[stage], stage).toMatch(/[가-힣]/)
    }
  })
})

import { getResponse } from 'msw'
import { describe, expect, it, vi } from 'vitest'
import { handlers } from './handlers'
import { aiJobs, documents, findDocumentById, findUserById, inquiries, session, spaceMembers } from './db'
import { SPACE_ROLES } from '@/shared/constants/enums'
import { ACTIVITY_LABELS } from '@/features/activity/activityLabels'

const BASE_URL = 'http://localhost'
const MEMBER = '1'
const SUPER_ADMIN = '2'
const DEV_MANAGER = '3'

async function call(userId, method, path, body) {
  session.userId = userId
  const form = body instanceof FormData
  const response = await getResponse(
    handlers,
    new Request(`${BASE_URL}/api/v1${path}`, {
      method,
      body: form || body === undefined ? body : JSON.stringify(body),
      headers: form || body === undefined ? {} : { 'Content-Type': 'application/json' },
    }),
    { baseUrl: BASE_URL },
  )
  const text = await response.text()
  return { status: response.status, body: text ? JSON.parse(text) : null }
}

// 작업자가 없는 목에서 AI가 다 읽은 것으로 친다. 작업에 들어 있는 동안은 바꾸거나 지울 수 없다.
function finishReading(documentId) {
  aiJobs.filter((job) => job.documentIds.includes(documentId)).forEach((job) => (job.status = 'completed'))
  findDocumentById(documentId).status = 'completed'
}

// 파일마다 본문을 달리한다. 같은 공간에 같은 내용이 있으면 서버처럼 되살리기를 거절한다.
const upload = async (userId, name) => {
  const form = new FormData()
  form.append('files', new File([`${name} 본문`], name, { type: 'text/markdown' }))
  form.append('documentCategoryId', '1')
  form.append('scopeKey', 'S-dev')
  return (await call(userId, 'POST', '/documents', form)).body.documentIds[0]
}

describe('목 서버의 공간 권한', () => {
  it.each([MEMBER, SUPER_ADMIN, DEV_MANAGER])('%s 번 사람이 화면마다 부르는 목록이 모두 열린다', async (userId) => {
    for (const path of [
      '/me', '/spaces', '/wiki-spaces', '/wiki-categories?scopeKey=ALL', '/wikis', '/documents', '/document-categories',
      '/ai-jobs', '/schedules', '/inquiries', '/questions', '/departments',
    ]) {
      expect((await call(userId, 'GET', path)).status, path).toBe(200)
    }
  })

  it('구성원이 올린 자료는 그 공간 관리자만 보고 승인한다', async () => {
    const id = await upload(MEMBER, '배포 절차.md')
    expect((await call(SUPER_ADMIN, 'GET', `/documents/${id}`)).status).toBe(404)

    const { body: seen } = await call(DEV_MANAGER, 'GET', `/documents/${id}`)
    expect(seen.approvalStatus).toBe('pending')
    const approve = (userId, contentHash) => call(userId, 'POST', `/documents/${id}/approve`, { contentHash })
    expect((await approve(MEMBER, seen.contentHash)).status).toBe(403)
    expect((await approve(DEV_MANAGER, '다른 파일')).body.code).toBe('DOCUMENT_CHANGED')
    expect((await approve(DEV_MANAGER, seen.contentHash)).body).toMatchObject({ approvalStatus: 'approved' })
  })

  it('승인 대기 목록의 자료마다 파일 내용 값이 있어 목록에서 고른 채로 승인한다', async () => {
    const id = await upload(MEMBER, '회의록 양식.md')
    const listed = (await call(DEV_MANAGER, 'GET', '/documents?approvalStatus=pending&size=100')).body.items
      .find((item) => item.documentId === id)
    expect(listed.contentHash).toBe((await call(DEV_MANAGER, 'GET', `/documents/${id}`)).body.contentHash)
    const approved = await call(DEV_MANAGER, 'POST', `/documents/${id}/approve`, { contentHash: listed.contentHash })
    expect(approved.body).toMatchObject({ approvalStatus: 'approved' })
  })

  it('합친 자료는 올린 사람의 내 자료에 남고 활동 기록에 적힌다', async () => {
    const target = await upload(DEV_MANAGER, '장애 대응.md')
    const uploaded = await upload(MEMBER, '장애 대응_최종.md')
    const { contentHash } = (await call(DEV_MANAGER, 'GET', `/documents/${uploaded}`)).body

    const merged = await call(DEV_MANAGER, 'POST', `/documents/${target}/versions`, {
      uploadedDocumentId: uploaded,
      contentHash,
    })

    expect(merged.status).toBe(202)
    const mine = (await call(MEMBER, 'GET', `/documents?uploaderId=${MEMBER}&size=100`)).body.items
    expect(mine.map((item) => item.documentId)).toContain(target)
    const [latest] = (await call(DEV_MANAGER, 'GET', '/activity-logs')).body.items
    expect(latest).toMatchObject({ action: 'document_merged', target: '장애 대응.md' })
  })

  it('위키에 반영된 자료를 새 파일로 바꾸면 몇 번째 버전에서 바뀌었는지 활동 기록에 남는다', async () => {
    const id = await upload(DEV_MANAGER, '장애 대응.md')
    finishReading(id)
    const form = new FormData()
    form.append('file', new File(['새 본문'], '장애 대응_개정.md', { type: 'text/markdown' }))

    expect((await call(DEV_MANAGER, 'PUT', `/documents/${id}/file`, form)).status).toBe(202)

    const [latest] = (await call(DEV_MANAGER, 'GET', '/activity-logs')).body.items
    expect(latest).toMatchObject({
      action: 'document_replaced',
      target: '장애 대응.md',
      detail: '1번째 → 2번째 버전, 새 이름: 장애 대응_개정.md',
    })
    expect(ACTIVITY_LABELS[latest.action]).toBe('자료 교체')
  })

  it('옛 버전 보관은 최고관리자만 정하고, 자료별 예외는 공간 관리자가 켠다', async () => {
    expect((await call(DEV_MANAGER, 'GET', '/version-retention')).status).toBe(403)
    expect((await call(SUPER_ADMIN, 'GET', '/version-retention')).body.keepCount).toBeNull()
    const { body: preview } = await call(SUPER_ADMIN, 'GET', '/version-retention/preview?keepCount=10')
    expect(preview.count).toBeGreaterThan(0)
    expect((await call(SUPER_ADMIN, 'PUT', '/version-retention', { keepCount: 0 })).status).toBe(400)
    expect((await call(SUPER_ADMIN, 'PUT', '/version-retention', { keepCount: 10 })).body.keepCount).toBe(10)

    const id = await upload(DEV_MANAGER, '계약서.md')
    expect((await call(MEMBER, 'PUT', `/documents/${id}/version-retention`, { keepAll: true })).status).toBe(403)
    expect((await call(DEV_MANAGER, 'PUT', `/documents/${id}/version-retention`, { keepAll: true })).status).toBe(204)
    expect((await call(DEV_MANAGER, 'GET', `/documents/${id}/versions`)).body).toMatchObject({
      keepAllVersions: true,
      keepCount: 10,
    })
    expect((await call(DEV_MANAGER, 'GET', '/activity-logs')).body.items[0].action).toBe('document_retention_changed')
  })

  it('공간에 들어간 자료를 지우면 30일 동안 지운 자료에 남고, 그 공간 관리자가 되살리거나 완전히 지운다', async () => {
    const id = await upload(DEV_MANAGER, '출장 규정.md')
    finishReading(id)
    expect((await call(DEV_MANAGER, 'DELETE', `/documents/${id}`)).body).toMatchObject({ deleted: true })

    expect((await call(DEV_MANAGER, 'GET', `/documents/${id}`)).status).toBe(404)
    expect((await call(DEV_MANAGER, 'GET', '/documents?size=100')).body.items.map((item) => item.documentId))
      .not.toContain(id)
    const { body: trash } = await call(DEV_MANAGER, 'GET', '/deleted-documents')
    const item = trash.items.find((entry) => entry.documentId === id)
    expect(item).toMatchObject({ originalFileName: '출장 규정.md', spaceName: expect.any(String) })
    expect(new Date(item.purgeAt) - new Date(item.deletedAt)).toBe(30 * 24 * 60 * 60 * 1000)
    expect((await call(MEMBER, 'GET', '/deleted-documents')).status).toBe(403)
    expect((await call(SUPER_ADMIN, 'GET', '/deleted-documents')).body.items.map((entry) => entry.documentId))
      .not.toContain(id)

    const restored = await call(DEV_MANAGER, 'POST', `/deleted-documents/${id}/restore`)
    expect(restored.status).toBe(202)
    expect(restored.body.jobId).toBeTruthy()
    expect((await call(DEV_MANAGER, 'GET', `/documents/${id}`)).status).toBe(200)
    expect((await call(DEV_MANAGER, 'GET', '/activity-logs')).body.items[0].action).toBe('document_undeleted')

    finishReading(id)
    await call(DEV_MANAGER, 'DELETE', `/documents/${id}`)
    expect((await call(DEV_MANAGER, 'DELETE', `/deleted-documents/${id}`)).status).toBe(204)
    expect((await call(DEV_MANAGER, 'GET', '/deleted-documents')).body.items.map((entry) => entry.documentId))
      .not.toContain(id)
    const [latest] = (await call(DEV_MANAGER, 'GET', '/activity-logs')).body.items
    expect(ACTIVITY_LABELS[latest.action]).toBe('자료 완전히 지움')
  })

  it('공간 관리자가 공간을 정해 올린 자료는 AI가 바로 읽고, 구성원이 올린 자료는 승인을 기다린다', async () => {
    const form = new FormData()
    form.append('files', new File(['본문'], '보안 점검.md', { type: 'text/markdown' }))
    form.append('files', new File(['본문 2'], '보안 점검 2.md', { type: 'text/markdown' }))
    form.append('documentCategoryId', '1')
    form.append('scopeKey', 'S-dev')
    const { body: uploaded } = await call(DEV_MANAGER, 'POST', '/documents', form)
    expect(uploaded.jobId).toBeTruthy()
    const { body: job } = await call(DEV_MANAGER, 'GET', `/ai-jobs/${uploaded.jobId}`)
    expect(job.documentResults.map((result) => result.documentId)).toEqual(uploaded.documentIds)

    const memberForm = new FormData()
    memberForm.append('files', new File(['초안'], '보안 초안.md', { type: 'text/markdown' }))
    memberForm.append('documentCategoryId', '1')
    memberForm.append('scopeKey', 'S-dev')
    expect((await call(MEMBER, 'POST', '/documents', memberForm)).body.jobId).toBeNull()
  })

  it('AI 작업에 들어간 자료는 다시 시작하거나 지울 수 없고, 서버처럼 이유와 파일 이름을 알린다', async () => {
    const form = new FormData()
    form.append('files', new File(['본문'], '출장 규정.md', { type: 'text/markdown' }))
    form.append('documentCategoryId', '1')
    form.append('scopeKey', 'S-dev')
    const { body: uploaded } = await call(DEV_MANAGER, 'POST', '/documents', form)
    const documentId = uploaded.documentIds[0]

    const started = await call(DEV_MANAGER, 'POST', '/ai-jobs', { documentIds: [Number(documentId)] })
    expect(started.status).toBe(409)
    expect(started.body.code).toBe('DOCUMENT_ALREADY_IN_JOB')
    expect(started.body.message).toContain('「출장 규정.md」')

    const removed = await call(DEV_MANAGER, 'DELETE', `/documents/${documentId}`)
    expect(removed.status).toBe(409)
    expect(removed.body.code).toBe('DOCUMENT_ALREADY_IN_JOB')
  })

  it('공간을 정하면 서버처럼 수정된 문서를 document 안에 담아 돌려준다', async () => {
    const form = new FormData()
    form.append('files', new File(['본문'], '회의 규칙.md', { type: 'text/markdown' }))
    const { body: uploaded } = await call(DEV_MANAGER, 'POST', '/documents', form)
    const id = uploaded.documentIds[0]

    const { status, body } = await call(DEV_MANAGER, 'PATCH', `/documents/${id}`, {
      documentCategoryId: '1',
      scopeKey: 'S-dev',
    })

    expect(status).toBe(202)
    expect(body).toMatchObject({ jobId: null, reprocessJobs: [], document: { documentId: id, scopeKey: 'S-dev' } })
    expect(body.documentId).toBeUndefined()
  })

  it('형식을 모르는 MD 파일은 MD로 받고, 올릴 수 없는 형식은 서버처럼 거절한다', async () => {
    const form = new FormData()
    form.append('files', new File(['# 회의'], '회의록.md', { type: '' }))
    const { body: uploaded } = await call(MEMBER, 'POST', '/documents', form)
    const { body: detail } = await call(MEMBER, 'GET', `/documents/${uploaded.documentIds[0]}`)
    expect(detail.mimeType).toBe('text/markdown')

    const image = new FormData()
    image.append('files', new File(['x'], '사진.png', { type: 'image/png' }))
    const rejected = await call(MEMBER, 'POST', '/documents', image)
    expect(rejected.status).toBe(400)
    expect(rejected.body.message).toBe('TXT, MD, PDF, DOCX 파일만 업로드할 수 있습니다.')
  })

  it('볼 수 없는 옛 공간은 이름도 알리지 않고, 그 공간을 관리하는 사람만 그 공간에서 다시 뺀다', async () => {
    const form = new FormData()
    form.append('files', new File(['본문'], '온보딩.md', { type: 'text/markdown' }))
    form.append('documentCategoryId', '3')
    form.append('scopeKey', 'S-dev')
    const id = (await call(DEV_MANAGER, 'POST', '/documents', form)).body.documentIds[0]
    finishReading(id)
    findDocumentById(id).pendingRemovalScopeKey = 'S-hr'

    const { body: hidden } = await call(DEV_MANAGER, 'GET', `/documents/${id}`)
    expect(hidden).toMatchObject({ removalPending: true, pendingRemovalScopeKey: null, pendingRemovalSpaceName: null })
    const { body: listed } = await call(DEV_MANAGER, 'GET', '/documents')
    expect(listed.items.find((item) => item.documentId === id)).toMatchObject({
      removalPending: true,
      pendingRemovalSpaceName: null,
    })
    const refused = await call(DEV_MANAGER, 'POST', `/documents/${id}/retry`)
    expect(refused.status).toBe(403)
    expect(refused.body.message).not.toContain('인사 규정')
    expect(aiJobs.some((job) => job.scopeKey === 'S-hr' && job.documentIds.includes(id))).toBe(false)

    expect((await call(MEMBER, 'GET', `/documents/${id}`)).body.pendingRemovalSpaceName).toBe('인사 규정')

    const membership = { scopeKey: 'S-hr', userId: DEV_MANAGER, role: SPACE_ROLES.MANAGER }
    spaceMembers.push(membership)
    try {
      expect((await call(DEV_MANAGER, 'POST', `/documents/${id}/retry`)).status).toBe(202)
      expect(aiJobs.some((job) => job.scopeKey === 'S-hr' && job.documentIds.includes(id))).toBe(true)
    } finally {
      spaceMembers.splice(spaceMembers.indexOf(membership), 1)
    }
  })

  it('옛 공간에서 빼는 작업이 끝나야 표시가 풀리고, 그 전에는 서버처럼 옮기기·지우기·바꾸기·합치기를 막는다', async () => {
    const membership = { scopeKey: 'S-dev', userId: SUPER_ADMIN, role: SPACE_ROLES.MANAGER }
    spaceMembers.push(membership)
    try {
      const id = await upload(SUPER_ADMIN, '배포 가이드.md')
      finishReading(id)
      const doc = findDocumentById(id)
      doc.pendingRemovalScopeKey = 'S-hr'
      const other = await upload(SUPER_ADMIN, '배포 가이드 초안.md')

      const replacement = new FormData()
      replacement.append('file', new File(['새 본문'], '배포 가이드 v2.md', { type: 'text/markdown' }))
      for (const refused of [
        await call(SUPER_ADMIN, 'PATCH', `/documents/${id}`, { documentCategoryId: '4', scopeKey: 'ALL' }),
        await call(SUPER_ADMIN, 'DELETE', `/documents/${id}`),
        await call(SUPER_ADMIN, 'PUT', `/documents/${id}/file`, replacement),
        await call(SUPER_ADMIN, 'POST', `/documents/${id}/versions`, { uploadedDocumentId: other }),
      ]) {
        expect(refused.status).toBe(409)
        expect(refused.body.code).toBe('DOCUMENT_REMOVAL_PENDING')
        expect(refused.body.message).toContain('「인사 규정」')
      }

      const { body: retried } = await call(SUPER_ADMIN, 'POST', `/documents/${id}/retry`)
      expect((await call(SUPER_ADMIN, 'GET', `/documents/${id}`)).body.removalPending).toBe(true)
      for (let poll = 0; poll < 10; poll++) await call(SUPER_ADMIN, 'GET', `/ai-jobs/${retried.jobId}`)
      const { body: after } = await call(SUPER_ADMIN, 'GET', `/documents/${id}`)
      expect(after).toMatchObject({ removalPending: false, status: 'completed' })

      doc.documentWikiRefs = ['1']
      const { status, body: moved } = await call(SUPER_ADMIN, 'PATCH', `/documents/${id}`, {
        documentCategoryId: '4',
        scopeKey: 'ALL',
      })
      expect(status).toBe(202)
      expect(moved.reprocessJobs.map((job) => job.scopeKey)).toEqual(['S-dev', 'ALL'])
      expect(moved.jobId).toBe(moved.reprocessJobs[1].jobId)
    } finally {
      spaceMembers.splice(spaceMembers.indexOf(membership), 1)
    }
  })

  it('지운 자료와 내용이 같은 파일이 그 공간에 이미 있으면 서버처럼 되살리지 않는다', async () => {
    const form = (name) => {
      const body = new FormData()
      body.append('files', new File(['같은 본문'], name, { type: 'text/markdown' }))
      body.append('documentCategoryId', '3')
      body.append('scopeKey', 'S-dev')
      return body
    }
    const id = (await call(DEV_MANAGER, 'POST', '/documents', form('장애 대응.md'))).body.documentIds[0]
    finishReading(id)
    await call(DEV_MANAGER, 'DELETE', `/documents/${id}`)
    const again = (await call(DEV_MANAGER, 'POST', '/documents', form('장애 대응 사본.md'))).body.documentIds[0]
    finishReading(again)

    const restored = await call(DEV_MANAGER, 'POST', `/deleted-documents/${id}/restore`)
    expect(restored.status).toBe(409)
    expect(restored.body.code).toBe('DUPLICATE_DOCUMENT')
    expect(restored.body.message).toContain("'장애 대응 사본.md'")
  })

  it('승인 전에 거둬들인 자료는 지운 자료에 남지 않는다', async () => {
    const id = await upload(MEMBER, '내 초안.md')
    await call(MEMBER, 'DELETE', `/documents/${id}`)
    expect((await call(DEV_MANAGER, 'GET', '/deleted-documents')).body.items.map((entry) => entry.documentId))
      .not.toContain(id)
  })

  it('위키 본문 검색은 들어가 있는 공간에서만 본문 토막과 함께 찾는다', async () => {
    const { body } = await call(MEMBER, 'GET', `/wiki-search?${new URLSearchParams({ keyword: '석 달' })}`)
    expect(body.items[0]).toMatchObject({ wikiId: '102', title: '복지 포인트 안내', spaceName: '인사 규정' })
    expect(body.items[0].snippet).toContain('석 달마다')
    expect(body.items[0].snippet).not.toContain('[^1]')

    const coding = `/wiki-search?${new URLSearchParams({ keyword: '들여쓰기' })}`
    expect((await call(MEMBER, 'GET', coding)).body.totalCount).toBe(1)
    expect((await call(SUPER_ADMIN, 'GET', coding)).body.totalCount).toBe(0)
  })
})

describe('목 서버의 로그인', () => {
  const login = (email, password) => call(null, 'POST', '/auth/login', { email, password })

  it('같은 자리에서 같은 이메일로 5번 틀리면 몇 분 뒤에 다시 하라고 알리고, 그동안은 맞는 비밀번호도 받지 않는다', async () => {
    for (let i = 0; i < 4; i += 1) {
      expect((await login('minsu.kim@ajt.co.kr', '틀린 비밀번호')).status).toBe(401)
    }
    const locked = await login('minsu.kim@ajt.co.kr', '틀린 비밀번호')
    expect(locked.status).toBe(429)
    expect(locked.body).toMatchObject({
      code: 'TOO_MANY_LOGIN_ATTEMPTS',
      message: '로그인 시도가 너무 많습니다. 5분 뒤에 다시 시도해 주세요.',
    })
    expect((await login('minsu.kim@ajt.co.kr', 'password123!')).status).toBe(429)
  })

  it('로그인에 성공하면 틀린 횟수를 다시 0부터 센다', async () => {
    for (let i = 0; i < 4; i += 1) await login('admin@ajt.com', '틀린 비밀번호')
    expect((await login('admin@ajt.com', 'password123!')).status).toBe(200)
    for (let i = 0; i < 4; i += 1) {
      expect((await login('admin@ajt.com', '틀린 비밀번호')).status).toBe(401)
    }
  })

  it('한 자리에서 여러 이메일로 50번 틀리면 그 자리를 막는다', async () => {
    // 다른 시험의 로그인을 막지 않도록 지난 시각에 틀린 것으로 둔다. 시각을 돌려놓으면 이미 풀려 있다.
    vi.useFakeTimers({ toFake: ['Date'] })
    vi.setSystemTime(new Date('2020-01-01T00:00:00Z'))
    try {
      for (let i = 0; i < 50; i += 1) await login(`nobody${i}@ajt.com`, '틀린 비밀번호')
      expect((await login('employee@ajt.com', 'password123!')).status).toBe(429)
    } finally {
      vi.useRealTimers()
    }
    expect((await login('employee@ajt.com', 'password123!')).status).toBe(200)
  })
})

describe('목 서버의 일정 기간', () => {
  const create = (title, startAt, endAt) =>
    call(MEMBER, 'POST', '/schedules', { title, visibilityType: 'personal', startAt, endAt })

  it('날짜는 실제 서버처럼 한국 시간의 하루로 읽어, 첫날 아침 8시 일정이 빠지지 않는다', async () => {
    // 8월 3일 아침 8시 KST = 8월 2일 23시 UTC, 다음 주 월요일 아침 8시 KST = 8월 9일 23시 UTC.
    await create('기간 시험: 월요일 아침', '2026-08-02T23:00:00Z', '2026-08-02T23:30:00Z')
    await create('기간 시험: 다음 주 아침', '2026-08-09T23:00:00Z', '2026-08-09T23:30:00Z')

    const { body } = await call(MEMBER, 'GET', '/schedules?startDate=2026-08-03&endDate=2026-08-09')

    const titles = body.items.map((item) => item.title).filter((title) => title.startsWith('기간 시험'))
    expect(titles).toEqual(['기간 시험: 월요일 아침'])
  })
})

describe('목 서버의 일정', () => {
  const scheduleSource = (text, { visibilityType = 'space', scopeKeys = 'S-dev', name = '8월_일정.txt' } = {}) => {
    const form = new FormData()
    form.append('file', new File([text], name, { type: 'text/plain' }))
    if (visibilityType) form.append('visibilityType', visibilityType)
    if (scopeKeys) form.append('scopeKeys', scopeKeys)
    return form
  }

  it('일정 파일에서 날짜를 못 찾으면 200 no_schedule 로, 찾으면 201 로 승인 대기 일정을 만든다', async () => {
    const none = await call(DEV_MANAGER, 'POST', '/schedule-sources', scheduleSource('회의에서 나온 이야기만 적었습니다.'))
    expect(none.status).toBe(200)
    expect(none.body).toMatchObject({ status: 'no_schedule', draftSchedules: [] })

    const found = await call(
      DEV_MANAGER,
      'POST',
      '/schedule-sources',
      scheduleSource('2026-08-20 배포 점검\n2026-08-27 스프린트 회고', { name: '개발_8월.txt' }),
    )
    expect(found.status).toBe(201)
    expect(found.body.status).toBe('extracted')
    expect(found.body.draftSchedules.map((draft) => [draft.title, draft.status])).toEqual([
      ['배포 점검', 'draft'],
      ['스프린트 회고', 'draft'],
    ])
    const drafts = (await call(DEV_MANAGER, 'GET', '/schedules?status=draft')).body.items
    expect(drafts.find((draft) => draft.title === '배포 점검')?.sourceDocument?.originalFileName).toBe('개발_8월.txt')
  })

  it('일정 파일은 관리하는 공간에만, 공개 범위를 골라야 올린다', async () => {
    const text = '2026-08-20 배포 점검'
    expect((await call(MEMBER, 'POST', '/schedule-sources', scheduleSource(text))).status).toBe(403)
    expect((await call(DEV_MANAGER, 'POST', '/schedule-sources', scheduleSource(text, { visibilityType: 'all', scopeKeys: null }))).status).toBe(403)
    const missing = await call(DEV_MANAGER, 'POST', '/schedule-sources', scheduleSource(text, { visibilityType: null, scopeKeys: null }))
    expect(missing).toMatchObject({ status: 400, body: { code: 'INVALID_SCHEDULE_SOURCE' } })
  })

  it('승인 대기 일정에는 고칠 수 있는 사람에게만 찾은 파일을 함께 준다', async () => {
    const drafts = (userId) => call(userId, 'GET', '/schedules?status=draft').then(({ body }) => body.items)
    const fileOf = (items, title) => items.find((item) => item.title === title)?.sourceDocument ?? null

    // 개발팀 관리자는 개발팀 초안의 파일을 보고, 전체 공개 초안은 고칠 수 없어 파일도 받지 않는다.
    const managed = await drafts(DEV_MANAGER)
    expect(fileOf(managed, '개발부 코드 리뷰 데이')).toMatchObject({
      originalFileName: expect.any(String),
      sourceFileUrl: expect.stringMatching(/^\/api\/v1\/schedules\/\d+\/source-file$/),
    })
    expect(fileOf(managed, '8월 전사 정기 점검')).toBeNull()
    expect(fileOf(await drafts(SUPER_ADMIN), '8월 전사 정기 점검')?.originalFileName).toEqual(expect.any(String))
  })
})

describe('목 서버의 개수', () => {
  it('부서와 카테고리 목록은 지울 수 있는지와 같은 기준으로 센 수를 함께 준다', async () => {
    const { body: departmentList } = await call(SUPER_ADMIN, 'GET', '/departments')
    // 기본 부서('미지정')는 사람 수와 상관없이 지울 수 없어 뺀다.
    for (const department of departmentList.items.filter((item) => item.name !== '미지정')) {
      const deleted = await call(SUPER_ADMIN, 'DELETE', `/departments/${department.departmentId}`)
      // 사람이 있다고 센 부서만 409 로 막힌다.
      expect(deleted.status, department.name).toBe(department.memberCount > 0 ? 409 : 204)
    }

    const { body: categoryList } = await call(DEV_MANAGER, 'GET', '/document-categories')
    const counted = categoryList.items.filter((category) => category.documentCount > 0)
    expect(counted.length).toBeGreaterThan(0)
    expect(categoryList.items.every((category) => Number.isInteger(category.documentCount))).toBe(true)
  })
})

describe('목 서버의 문의 넘기기와 거두기', () => {
  const ask = async () => {
    const form = new FormData()
    form.append('assigneeId', DEV_MANAGER)
    form.append('title', '배포 권한 문의')
    form.append('content', '배포 권한은 누구에게 받나요?')
    return (await call(MEMBER, 'POST', '/inquiries', form)).body.inquiryId
  }

  it('쓴 사람은 답을 받기 전까지 담당자를 바꾸고, 넘긴 일은 활동 기록에 남는다', async () => {
    const id = await ask()
    const { status, body } = await call(MEMBER, 'PATCH', `/inquiries/${id}/assignee`, { assigneeId: SUPER_ADMIN })
    expect(status).toBe(200)
    expect(body.assignee.assigneeId).toBe(SUPER_ADMIN)
    const { body: logs } = await call(SUPER_ADMIN, 'GET', '/activity-logs')
    expect(ACTIVITY_LABELS[logs.items[0].action]).toBe('문의 넘김')

    await call(SUPER_ADMIN, 'PUT', `/inquiries/${id}/answer`, { content: '팀장에게 받습니다.' })
    const late = await call(MEMBER, 'PATCH', `/inquiries/${id}/assignee`, { assigneeId: DEV_MANAGER })
    expect(late.body.code).toBe('INQUIRY_ALREADY_ANSWERED')
  })

  it('문의를 맡을 수 없는 사람에게는 넘기지 못한다', async () => {
    const id = await ask()
    const { body } = await call(DEV_MANAGER, 'PATCH', `/inquiries/${id}/assignee`, { assigneeId: MEMBER })
    expect(body.code).toBe('INQUIRY_ASSIGNEE_NOT_ELIGIBLE')
  })

  it('쓴 사람이 거둔 문의는 사라진다', async () => {
    const id = await ask()
    expect((await call(MEMBER, 'DELETE', `/inquiries/${id}`)).status).toBe(204)
    expect((await call(MEMBER, 'GET', `/inquiries/${id}`)).status).toBe(404)
  })
})

describe('목 서버의 공간 관리자 수', () => {
  // 맡은 문의가 없는 사람을 관리자로 넣고 막는다. 문의가 남은 사람은 막을 수 없다.
  const NO_INQUIRY = '8'

  it('막힌 관리자는 세지 않고 구성원 목록에 계정 상태를 적는다', async () => {
    await call(SUPER_ADMIN, 'PUT', `/spaces/S-dev/members/${NO_INQUIRY}`, { role: 'manager' })
    const before = (await call(SUPER_ADMIN, 'GET', '/spaces')).body.items.find((space) => space.scopeKey === 'S-dev')
    expect((await call(SUPER_ADMIN, 'PATCH', `/users/${NO_INQUIRY}`, { accountStatus: 'inactive' })).status).toBe(200)
    try {
      const after = (await call(SUPER_ADMIN, 'GET', '/spaces')).body.items.find((space) => space.scopeKey === 'S-dev')
      expect(after.managerCount).toBe(before.managerCount - 1)
      const { body } = await call(SUPER_ADMIN, 'GET', '/spaces/S-dev/members')
      expect(body.items.find((member) => member.userId === NO_INQUIRY).accountStatus).toBe('inactive')
    } finally {
      await call(SUPER_ADMIN, 'PATCH', `/users/${NO_INQUIRY}`, { accountStatus: 'active' })
      await call(SUPER_ADMIN, 'DELETE', `/spaces/S-dev/members/${NO_INQUIRY}`)
    }
  })
})

describe('목 서버의 활동 기록', () => {
  it('같은 역할로 다시 보내면 바뀐 것이 없어 역할 변경 기록을 남기지 않는다', async () => {
    const roleChanges = async () =>
      (await call(SUPER_ADMIN, 'GET', '/activity-logs?size=100')).body.items.filter(
        (log) => log.action === 'space_member_role_changed',
      ).length
    const before = await roleChanges()

    await call(SUPER_ADMIN, 'PUT', `/spaces/S-dev/members/${MEMBER}`, { role: 'member' })
    await call(SUPER_ADMIN, 'PUT', `/spaces/S-dev/members/${MEMBER}`, { role: 'member' })

    expect(await roleChanges()).toBe(before)
  })
})

describe('목 서버의 맡은 문의가 남은 사람', () => {
  const pendingOf = (userId) =>
    inquiries.filter((inquiry) => inquiry.assignee.assigneeId === userId && inquiry.status === 'pending').length

  it('공간을 지우면 문의를 맡을 수 없게 되는 사람이 있으면 막고, 그 사람과 남은 문의 수를 알려 준다', async () => {
    // 최고관리자는 개발팀에 들어가 있지 않다. 그래도 서버가 누구를 넘겨야 하는지 알려 준다.
    const { status, body } = await call(SUPER_ADMIN, 'DELETE', '/spaces/S-dev')
    expect(status).toBe(409)
    expect(body.code).toBe('INQUIRY_ASSIGNEE_HAS_PENDING')
    expect(body.pendingAssignees).toEqual([{ userId: DEV_MANAGER, name: '김민수', pendingCount: pendingOf(DEV_MANAGER) }])
    expect((await call(SUPER_ADMIN, 'GET', '/spaces')).body.items.map((space) => space.scopeKey)).toContain('S-dev')
  })

  it('관리자에서 내리거나 빼거나 비활성화해도 같은 까닭으로 막고 아무것도 바꾸지 않는다', async () => {
    for (const [method, path, body] of [
      ['PUT', `/spaces/S-dev/members/${DEV_MANAGER}`, { role: 'member' }],
      ['DELETE', `/spaces/S-dev/members/${DEV_MANAGER}`],
      ['PATCH', `/users/${DEV_MANAGER}`, { accountStatus: 'inactive' }],
    ]) {
      const response = await call(SUPER_ADMIN, method, path, body)
      expect(response.status, path).toBe(409)
      expect(response.body.pendingAssignees.map((person) => person.userId)).toEqual([DEV_MANAGER])
    }
    const { body } = await call(SUPER_ADMIN, 'GET', '/spaces/S-dev/members')
    expect(body.items.find((member) => member.userId === DEV_MANAGER)).toMatchObject({ role: 'manager', accountStatus: 'active' })
  })
})

describe('목 서버의 마지막 관리자', () => {
  const NO_INQUIRY = '8'

  it('승인을 기다리는 자료가 있으면 마지막 관리자는 내리거나 빼거나 비활성화하지 못하고 그 공간을 알려 준다', async () => {
    const scopeKey = (await call(SUPER_ADMIN, 'POST', '/spaces', { name: '총무' })).body.scopeKey
    await call(SUPER_ADMIN, 'PUT', `/spaces/${scopeKey}/members/${NO_INQUIRY}`, { role: 'manager' })
    await call(SUPER_ADMIN, 'DELETE', `/spaces/${scopeKey}/members/${SUPER_ADMIN}`)
    const pending = { ...findDocumentById('8'), documentId: 'pending-총무', scopeKey }
    documents.push(pending)
    try {
      for (const [userId, method, path, body] of [
        [SUPER_ADMIN, 'PUT', `/spaces/${scopeKey}/members/${NO_INQUIRY}`, { role: 'member' }],
        [SUPER_ADMIN, 'DELETE', `/spaces/${scopeKey}/members/${NO_INQUIRY}`],
        [NO_INQUIRY, 'DELETE', `/spaces/${scopeKey}/members/${NO_INQUIRY}`],
        [SUPER_ADMIN, 'PATCH', `/users/${NO_INQUIRY}`, { accountStatus: 'inactive' }],
      ]) {
        const response = await call(userId, method, path, body)
        expect(response.status, `${method} ${path}`).toBe(409)
        expect(response.body.code).toBe('SPACE_MANAGER_REQUIRED')
        expect(response.body.spacesNeedingManager).toEqual([{ scopeKey, name: '총무', pendingCount: 1 }])
      }
      expect(spaceMembers.find((item) => item.scopeKey === scopeKey && item.userId === NO_INQUIRY).role).toBe('manager')
      expect(findUserById(NO_INQUIRY).accountStatus).toBe('active')

      documents.splice(documents.indexOf(pending), 1)
      expect((await call(NO_INQUIRY, 'DELETE', `/spaces/${scopeKey}/members/${NO_INQUIRY}`)).status).toBe(204)
    } finally {
      if (documents.includes(pending)) documents.splice(documents.indexOf(pending), 1)
      await call(SUPER_ADMIN, 'DELETE', `/spaces/${scopeKey}`)
    }
  })
})

describe('목 서버의 메뉴 알림', () => {
  it('문의에 답이 오면 쓴 사람에게 알리고, 쓴 사람이 열어 보면 지운다', async () => {
    const form = new FormData()
    form.append('assigneeId', DEV_MANAGER)
    form.append('title', '휴가 문의')
    form.append('content', '여름 휴가는 며칠인가요?')
    const id = (await call(MEMBER, 'POST', '/inquiries', form)).body.inquiryId
    const before = (await call(MEMBER, 'GET', '/me/notices')).body.unreadAnswerCount

    await call(DEV_MANAGER, 'PUT', `/inquiries/${id}/answer`, { content: '사흘입니다.' })
    expect((await call(MEMBER, 'GET', '/me/notices')).body.unreadAnswerCount).toBe(before + 1)
    const mine = (await call(MEMBER, 'GET', `/inquiries?memberId=${MEMBER}`)).body.items
    expect(mine.find((item) => item.inquiryId === id).unreadAnswer).toBe(true)

    await call(DEV_MANAGER, 'GET', `/inquiries/${id}`)
    expect((await call(MEMBER, 'GET', '/me/notices')).body.unreadAnswerCount).toBe(before + 1)
    await call(MEMBER, 'GET', `/inquiries/${id}`)
    expect((await call(MEMBER, 'GET', '/me/notices')).body.unreadAnswerCount).toBe(before)
  })

  it('반려된 내 자료는 내 자료를 볼 때까지 알린다', async () => {
    const id = await upload(MEMBER, '출장 규정.md')
    const before = (await call(MEMBER, 'GET', '/me/notices')).body.newRejectionCount
    await call(DEV_MANAGER, 'POST', `/documents/${id}/reject`, { reason: '이미 있는 규정입니다.' })
    expect((await call(MEMBER, 'GET', '/me/notices')).body.newRejectionCount).toBe(before + 1)

    expect((await call(MEMBER, 'POST', '/me/notices/rejections/read')).status).toBe(204)
    expect((await call(MEMBER, 'GET', '/me/notices')).body.newRejectionCount).toBe(0)
  })
})

describe('목 서버의 공간 찾기와 들어가기 요청', () => {
  // 영업팀은 이지은이 관리하고 홍길동은 들어가 있지 않다.
  const SALES_MANAGER = '4'
  const findSales = async (userId) =>
    (await call(userId, 'GET', '/company-spaces')).body.items.find((space) => space.scopeKey === 'S-sales')
  const notices = async (userId) => (await call(userId, 'GET', '/me/notices')).body

  it('직원은 이름, 관리자, 인원과 내 상태만 보고 전체 공개는 보지 않는다', async () => {
    const { status, body } = await call(MEMBER, 'GET', '/company-spaces')
    expect(status).toBe(200)
    expect(body.items.map((space) => space.scopeKey)).not.toContain('ALL')
    expect(body.items.find((space) => space.scopeKey === 'S-hr')).toMatchObject({ myStatus: 'member', canRequest: false })
    expect(await findSales(MEMBER)).toEqual({
      scopeKey: 'S-sales',
      name: '영업팀',
      managers: [{ userId: SALES_MANAGER, name: '이지은' }],
      memberCount: 2,
      myStatus: 'none',
      myRequest: null,
      canRequest: true,
    })
  })

  it('요청하면 관리자에게 알리고, 승인하면 구성원이 되며 요청한 사람에게 결과를 알린다', async () => {
    const before = (await notices(SALES_MANAGER)).pendingJoinRequestCount
    const { status, body: request } = await call(MEMBER, 'POST', '/spaces/S-sales/join-requests', { reason: '견적서를 봐야 합니다.' })
    expect(status).toBe(201)
    expect(request).toMatchObject({ scopeKey: 'S-sales', status: 'pending', reason: '견적서를 봐야 합니다.', decidedByName: null })
    const again = await call(MEMBER, 'POST', '/spaces/S-sales/join-requests', {})
    expect([again.status, again.body.code]).toEqual([409, 'SPACE_JOIN_ALREADY_REQUESTED'])
    expect(await findSales(MEMBER)).toMatchObject({ myStatus: 'pending', canRequest: false })
    expect((await notices(SALES_MANAGER)).pendingJoinRequestCount).toBe(before + 1)

    // 들어가 있지 않은 사람에게는 공간을 알리지 않는다. 최고관리자는 처리할 수 있다.
    expect((await call(MEMBER, 'GET', '/spaces/S-sales/join-requests')).status).toBe(404)
    expect((await call(SUPER_ADMIN, 'GET', '/spaces/S-sales/join-requests')).status).toBe(200)
    const { body: waiting } = await call(SALES_MANAGER, 'GET', '/spaces/S-sales/join-requests')
    expect(waiting.items).toEqual([
      expect.objectContaining({ requestId: request.requestId, userId: MEMBER, name: '홍길동', reason: '견적서를 봐야 합니다.' }),
    ])

    try {
      const approved = await call(SALES_MANAGER, 'POST', `/space-join-requests/${request.requestId}/approve`)
      expect(approved.body).toMatchObject({ status: 'approved', decidedByName: '이지은' })
      // 다시 눌러도 결과가 같고, 반대로 바꾸려 하면 알린다.
      expect((await call(SALES_MANAGER, 'POST', `/space-join-requests/${request.requestId}/approve`)).status).toBe(200)
      const reject = await call(SALES_MANAGER, 'POST', `/space-join-requests/${request.requestId}/reject`)
      expect([reject.status, reject.body.message]).toEqual([409, '이미 승인한 요청입니다.'])

      const { body: members } = await call(SALES_MANAGER, 'GET', '/spaces/S-sales/members')
      expect(members.items.find((member) => member.userId === MEMBER)).toMatchObject({ role: 'member' })
      expect((await call(SALES_MANAGER, 'GET', '/activity-logs?scopeKey=S-sales')).body.items[0]).toMatchObject({
        action: 'space_join_approved',
        actorName: '이지은',
        detail: '이유: 견적서를 봐야 합니다.',
      })
      expect((await notices(SALES_MANAGER)).pendingJoinRequestCount).toBe(before)
      expect((await notices(MEMBER)).joinRequestResultCount).toBe(1)
      expect((await call(MEMBER, 'POST', '/me/notices/join-requests/read')).status).toBe(204)
      expect((await notices(MEMBER)).joinRequestResultCount).toBe(0)
      expect(await findSales(MEMBER)).toMatchObject({ myStatus: 'member', myRequest: { status: 'approved' } })
    } finally {
      await call(MEMBER, 'DELETE', `/spaces/S-sales/members/${MEMBER}`)
    }
  })

  it('이미 승인한 요청을 다시 승인해도 그사이 나간 사람을 다시 넣지 않는다', async () => {
    const request = (await call(MEMBER, 'POST', '/spaces/S-sales/join-requests', {})).body
    await call(SALES_MANAGER, 'POST', `/space-join-requests/${request.requestId}/approve`)
    expect((await call(MEMBER, 'DELETE', `/spaces/S-sales/members/${MEMBER}`)).status).toBe(204)

    const again = await call(SALES_MANAGER, 'POST', `/space-join-requests/${request.requestId}/approve`)
    expect(again.body).toMatchObject({ status: 'approved' })
    const { body: members } = await call(SALES_MANAGER, 'GET', '/spaces/S-sales/members')
    expect(members.items.map((member) => member.userId)).not.toContain(MEMBER)
  })

  it('들어가 있지 않은 사람이 승인·거절하면 있는 요청도 없는 요청처럼 답한다', async () => {
    const request = (await call(MEMBER, 'POST', '/spaces/S-sales/join-requests', {})).body
    try {
      for (const action of ['approve', 'reject']) {
        const outsider = await call(DEV_MANAGER, 'POST', `/space-join-requests/${request.requestId}/${action}`)
        expect([outsider.status, outsider.body.code]).toEqual([404, 'SPACE_JOIN_REQUEST_NOT_FOUND'])
      }
    } finally {
      await call(MEMBER, 'DELETE', `/space-join-requests/${request.requestId}`)
    }
  })

  it('거절되면 다시 요청할 수 있고, 기다리는 요청은 요청한 사람만 거둔다', async () => {
    const first = (await call(MEMBER, 'POST', '/spaces/S-sales/join-requests', {})).body
    expect((await call(SALES_MANAGER, 'POST', `/space-join-requests/${first.requestId}/reject`)).body).toMatchObject({
      status: 'rejected',
      decidedByName: '이지은',
    })
    expect(await findSales(MEMBER)).toMatchObject({ myStatus: 'rejected', canRequest: true })
    expect((await call(SALES_MANAGER, 'GET', '/activity-logs?scopeKey=S-sales')).body.items[0]).toMatchObject({
      action: 'space_join_rejected',
      actorName: '이지은',
      detail: null,
    })
    expect((await call(MEMBER, 'DELETE', `/space-join-requests/${first.requestId}`)).body.code).toBe('SPACE_JOIN_REQUEST_DECIDED')

    const second = (await call(MEMBER, 'POST', '/spaces/S-sales/join-requests', { reason: '다시 부탁드립니다.' })).body
    expect(second.status).toBe('pending')
    expect((await call(DEV_MANAGER, 'DELETE', `/space-join-requests/${second.requestId}`)).status).toBe(404)
    expect((await call(MEMBER, 'DELETE', `/space-join-requests/${second.requestId}`)).status).toBe(204)
    expect(await findSales(MEMBER)).toMatchObject({ myStatus: 'none', myRequest: null, canRequest: true })
    const gone = await call(SALES_MANAGER, 'POST', `/space-join-requests/${second.requestId}/approve`)
    expect([gone.status, gone.body.code]).toEqual([404, 'SPACE_JOIN_REQUEST_NOT_FOUND'])
  })

  it('관리자가 숨긴 공간은 들어가 있지 않은 직원에게 보이지 않고 요청도 받지 않는다', async () => {
    expect((await call(MEMBER, 'PUT', '/spaces/S-hr/visibility', { hidden: true })).status).toBe(403)
    const { status, body } = await call(SALES_MANAGER, 'PUT', '/spaces/S-sales/visibility', { hidden: true })
    expect([status, body.hidden]).toEqual([200, true])
    try {
      expect(await findSales(MEMBER)).toBeUndefined()
      expect((await call(MEMBER, 'POST', '/spaces/S-sales/join-requests', {})).status).toBe(404)
      expect(await findSales(SALES_MANAGER)).toMatchObject({ myStatus: 'member' })
      expect((await call(SALES_MANAGER, 'GET', '/activity-logs?scopeKey=S-sales')).body.items[0]).toMatchObject({
        action: 'space_visibility_changed',
        detail: '다른 직원에게 보이지 않음',
      })
    } finally {
      await call(SALES_MANAGER, 'PUT', '/spaces/S-sales/visibility', { hidden: false })
    }
  })

  it('바로 넣거나 공간을 지우거나 계정을 막으면 기다리던 요청이 남지 않는다', async () => {
    const { body: space } = await call(SUPER_ADMIN, 'POST', '/spaces', { name: '임시 공간' })
    const ask = async (userId) => (await call(userId, 'POST', `/spaces/${space.scopeKey}/join-requests`, {})).body
    const waiting = async () => (await call(SUPER_ADMIN, 'GET', `/spaces/${space.scopeKey}/join-requests`)).body.items

    const direct = await ask(DEV_MANAGER)
    await call(SUPER_ADMIN, 'PUT', `/spaces/${space.scopeKey}/members/${DEV_MANAGER}`, { role: 'member' })
    expect((await call(DEV_MANAGER, 'GET', '/company-spaces')).body.items.find((item) => item.scopeKey === space.scopeKey))
      .toMatchObject({ myStatus: 'member', myRequest: { requestId: direct.requestId, status: 'approved', decidedByName: '김관리' } })

    await ask('8')
    expect((await call(SUPER_ADMIN, 'PATCH', '/users/8', { accountStatus: 'inactive' })).status).toBe(200)
    try {
      expect(await waiting()).toEqual([])
    } finally {
      await call(SUPER_ADMIN, 'PATCH', '/users/8', { accountStatus: 'active' })
    }

    const left = await ask(MEMBER)
    await call(DEV_MANAGER, 'DELETE', `/spaces/${space.scopeKey}/members/${DEV_MANAGER}`)
    expect((await call(SUPER_ADMIN, 'DELETE', `/spaces/${space.scopeKey}`)).status).toBe(204)
    expect((await call(SUPER_ADMIN, 'POST', `/space-join-requests/${left.requestId}/approve`)).status).toBe(404)
    expect((await call(MEMBER, 'GET', '/company-spaces')).body.items.map((item) => item.scopeKey)).not.toContain(space.scopeKey)
  })
})

describe('목 서버의 AI 대화', () => {
  it('질문에 「AI 오류」가 들어 있으면 서버처럼 AI 답을 받지 못했다고 503 으로 알린다', async () => {
    const { status, body } = await call(MEMBER, 'POST', '/questions', { question: 'AI 오류 연차 신청은 어떻게 하나요?' })
    expect(status).toBe(503)
    expect(body.code).toBe('AI_SERVER_UNAVAILABLE')
    expect(body.message).toBe('답변을 처리 중 문제가 생겼습니다. 잠시 후 다시 시도해주세요.')
  })
})

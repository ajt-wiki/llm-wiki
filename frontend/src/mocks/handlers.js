import { http, HttpResponse } from 'msw'
import {
  blockedByPendingInquiries,
  canAnswerInquiry,
  departments,
  documents,
  users,
  signupRequests,
  inquiries,
  canManageSpace,
  credentials,
  currentUser,
  canReadSpace,
  findSpace,
  findUserById,
  isSuperAdmin,
  managedScopeKeys,
  joinRequests,
  managesAnySpace,
  membershipOf,
  recordActivity,
  schedules,
  session,
  spaceMembers,
  spacesLeftWithoutManager,
  toUserResponse,
} from './db'
import { ALL_SCOPE_KEY, ROLES, SPACE_ROLES } from '@/shared/constants/enums'
import { pendingAssigneeError, spaceManagerRequiredError } from './errors'
import { documentHandlers } from './handlers/document'
import { aiJobHandlers } from './handlers/aiJob'
import { wikiHandlers } from './handlers/wiki'
import { spaceHandlers } from './handlers/space'

const inquiryAttachmentFiles = new Map()

// 서버처럼 쓴 사람이 답을 열어 봤는지(authorReadAt)는 응답에 내보내지 않는다. 처음부터 있던 목 문의는 읽은 것으로 둔다.
const hasUnreadAnswer = (inquiry) => inquiry.status === 'done' && inquiry.authorReadAt === null
function toInquiryResponse({ authorReadAt: _authorReadAt, ...inquiry }) {
  return inquiry
}
const questionHistory = []

// 실제 서버처럼 15분 안에 같은 자리에서 같은 이메일로 5번, 한 자리에서 50번, 한 이메일로 100번 틀리면
// 5분 동안 로그인을 막는다(LoginAttemptLimiter). 목은 브라우저 하나라 자리도 하나다.
const LOGIN_LIMITS = { pair: 5, address: 50, email: 100 }
const LOGIN_WINDOW_MS = 15 * 60 * 1000
const LOGIN_LOCKOUT_MS = 5 * 60 * 1000
const MOCK_ADDRESS = 'browser'
const loginFailures = new Map()
const loginPairKey = (email) => `pair:${MOCK_ADDRESS}|${email}`
const loginKeys = (email) => [
  ['pair', loginPairKey(email)],
  ['address', `ip:${MOCK_ADDRESS}`],
  ['email', `email:${email}`],
]

function loginLockedResponse(email) {
  const lockedUntil = Math.max(...loginKeys(email).map(([, key]) => loginFailures.get(key)?.lockedUntil ?? 0))
  const remaining = lockedUntil - Date.now()
  if (remaining <= 0) return null
  const minutes = Math.max(1, Math.ceil(remaining / 60000))
  return HttpResponse.json(
    errorBody(429, 'TOO_MANY_LOGIN_ATTEMPTS', `로그인 시도가 너무 많습니다. ${minutes}분 뒤에 다시 시도해 주세요.`, '/api/v1/auth/login'),
    { status: 429 },
  )
}

function recordLoginFailure(email) {
  const now = Date.now()
  for (const [kind, key] of loginKeys(email)) {
    const entry = loginFailures.get(key)
    const over = !entry || (entry.lockedUntil ? entry.lockedUntil <= now : entry.windowEndsAt < now)
    const current = over ? { count: 0, windowEndsAt: now + LOGIN_WINDOW_MS, lockedUntil: 0 } : entry
    current.count += 1
    if (current.count >= LOGIN_LIMITS[kind]) current.lockedUntil = now + LOGIN_LOCKOUT_MS
    loginFailures.set(key, current)
  }
}

// 일정 목 저장소(런타임 변경 가능). 생성 ID용 시퀀스.
let scheduleSeq = 100

function errorBody(status, code, message, path, fieldErrors = []) {
  return {
    timestamp: new Date().toISOString(),
    status,
    error: code,
    code,
    message,
    path,
    fieldErrors,
  }
}

// 최고관리자 전용 API. 최고관리자가 아니면 403을 반환하고,
// 아니면 null을 돌려줘 핸들러가 정상 처리를 이어가게 한다.
function denyIfNotSuperAdmin(path) {
  if (!isSuperAdmin(currentUser())) {
    return HttpResponse.json(
      errorBody(403, 'FORBIDDEN', '최고관리자만 할 수 있습니다.', path),
      { status: 403 },
    )
  }
  return null
}

// 부서에 소속된 사람 수. 백엔드처럼 가입 신청 중인 사람도 센다.
const departmentMemberCount = (departmentId) =>
  users.filter((user) => user.department?.departmentId === departmentId).length

// 백엔드 ScheduleAccessPolicy.canManage 와 같은 규칙. 개인 일정의 작성자는 목에 없어 고칠 수 없는 것으로 본다.
function canManageSchedule(schedule) {
  if (schedule.visibilityType === 'all') return isSuperAdmin(currentUser())
  if (schedule.visibilityType === 'space') return (schedule.scopeKeys ?? []).some(canManageSpace)
  return false
}

// 일정 목록·상세 응답 모양. 찾은 파일은 그 일정을 고칠 수 있는 사람에게만 준다(FR-SCH-006).
function toScheduleResponse(schedule) {
  const { sourceGroupKey: _group, sourceOriginalFileName, ...item } = schedule
  return {
    ...item,
    scopeKeys: schedule.scopeKeys ?? [],
    sourceDocument:
      sourceOriginalFileName && canManageSchedule(schedule)
        ? { originalFileName: sourceOriginalFileName, sourceFileUrl: `/api/v1/schedules/${schedule.scheduleId}/source-file` }
        : null,
  }
}

// 공개 API 계약에 맞춘 최소 핸들러 골격. 도메인 확장 시 여기에 추가한다.
export const handlers = [
  http.get('/api/v1/auth/csrf', () =>
    HttpResponse.json({ message: 'CSRF 토큰이 발급되었습니다.' }),
  ),

  http.post('/api/v1/auth/login', async ({ request }) => {
    const { email, password } = await request.json()
    const locked = loginLockedResponse(email)
    if (locked) return locked
    const account = credentials[email]
    if (!account || account.password !== password) {
      recordLoginFailure(email)
      return loginLockedResponse(email) ?? HttpResponse.json(
        errorBody(401, 'INVALID_CREDENTIALS', '이메일 또는 비밀번호가 올바르지 않습니다.', '/api/v1/auth/login'),
        { status: 401 },
      )
    }
    loginFailures.delete(loginPairKey(email))
    session.userId = account.userId
    const user = findUserById(session.userId)
    return HttpResponse.json({ expiresIn: 3600, user: toUserResponse(user) })
  }),

  http.post('/api/v1/auth/logout', () => {
    session.userId = null
    return HttpResponse.json({ message: '로그아웃되었습니다.' })
  }),

  http.get('/api/v1/me', () => {
    if (!session.userId) {
      return HttpResponse.json(
        errorBody(401, 'INVALID_ACCESS_TOKEN', '로그인이 필요합니다.', '/api/v1/me'),
        { status: 401 },
      )
    }
    const me = findUserById(session.userId)
    return HttpResponse.json(toUserResponse(me))
  }),

  http.patch('/api/v1/me/password', async ({ request }) => {
    const body = await request.json()
    const credentialEntry = Object.entries(credentials).find(([, account]) => account.userId === session.userId)
    if (!credentialEntry || credentialEntry[1].password !== body.currentPassword) {
      return HttpResponse.json(
        errorBody(400, 'INVALID_CURRENT_PASSWORD', '현재 비밀번호가 올바르지 않습니다.', '/api/v1/me/password'),
        { status: 400 },
      )
    }
    credentialEntry[1].password = body.newPassword
    const user = findUserById(session.userId)
    if (user) user.updatedAt = new Date().toISOString()
    // 실제 서버는 이 브라우저에 새 인증 쿠키를 내리고 다른 곳의 로그인을 끊는다. 목은 세션 하나라 그대로 둔다.
    return new HttpResponse(null, { status: 204 })
  }),

  http.get('/api/v1/signup-departments', () =>
    HttpResponse.json({ items: departments }),
  ),

  http.post('/api/v1/auth/signup', async ({ request }) => {
    const body = await request.json()
    const exists = users.some((u) => u.email === body.email)
    if (exists) {
      return HttpResponse.json(
        errorBody(409, 'SIGNUP_ALREADY_PENDING', '이미 가입 승인 대기 중인 이메일입니다.', '/api/v1/auth/signup'),
        { status: 409 },
      )
    }
    return HttpResponse.json(
      {
        userId: String(users.length + 10),
        email: body.email,
        name: body.name,
        role: ROLES.MEMBER,
        departmentId: body.departmentId,
        employeeNo: null,
        signupStatus: 'pending',
        accountStatus: 'inactive',
      },
      { status: 202 },
    )
  }),

  http.post('/api/v1/auth/password-reset-requests', () =>
    HttpResponse.json({
      message: '입력한 이메일이 등록되어 있다면 비밀번호 재설정 안내를 전송했습니다.',
    }),
  ),

  http.post('/api/v1/auth/password-reset-verify', () =>
    HttpResponse.json({ message: '인증번호가 확인되었습니다.' }),
  ),

  http.post('/api/v1/auth/password-resets', () => new HttpResponse(null, { status: 204 })),

  ...documentHandlers,
  ...aiJobHandlers,
  ...wikiHandlers,
  ...spaceHandlers,

  http.get('/api/v1/users', ({ request }) => {
    if (!managesAnySpace()) {
      return HttpResponse.json(errorBody(403, 'FORBIDDEN', '권한이 없습니다.', '/api/v1/users'), { status: 403 })
    }
    const url = new URL(request.url)
    const keyword = (url.searchParams.get('keyword') ?? '').toLowerCase()
    const role = url.searchParams.get('role')
    const status = url.searchParams.get('status')
    const signupStatus = url.searchParams.get('signupStatus')
    const departmentId = url.searchParams.get('departmentId')
    const page = Math.max(1, Number(url.searchParams.get('page')) || 1)
    const size = Math.max(1, Number(url.searchParams.get('size')) || 100)
    const filtered = users.filter((employee) => {
      const matchesKeyword =
        !keyword ||
        employee.name.toLowerCase().includes(keyword) ||
        employee.email.toLowerCase().includes(keyword) ||
        employee.department?.name.toLowerCase().includes(keyword)
      return matchesKeyword
        && (!role || employee.role === role)
        && (!status || employee.accountStatus === status)
        && (!signupStatus || employee.signupStatus === signupStatus)
        && (!departmentId || employee.department?.departmentId === departmentId)
    })
    const start = (page - 1) * size
    return HttpResponse.json({
      // 어느 공간에 들어가 있는지는 최고관리자에게만 보인다.
      items: filtered
        .slice(start, start + size)
        .map((employee) => (isSuperAdmin(currentUser()) ? toUserResponse(employee) : employee)),
      page,
      size,
      totalCount: filtered.length,
      totalPages: Math.max(1, Math.ceil(filtered.length / size)),
    })
  }),

  http.get('/api/v1/users/:userId', ({ params }) => {
    const employee = findUserById(params.userId)
    if (!employee) {
      return HttpResponse.json(
        errorBody(404, 'USER_NOT_FOUND', '직원을 찾을 수 없습니다.', `/api/v1/users/${params.userId}`),
        { status: 404 },
      )
    }
    return HttpResponse.json(toUserResponse(employee))
  }),

  http.patch('/api/v1/users/:userId', async ({ params, request }) => {
    const employee = findUserById(params.userId)
    if (!employee) {
      return HttpResponse.json(
        errorBody(404, 'USER_NOT_FOUND', '직원을 찾을 수 없습니다.', `/api/v1/users/${params.userId}`),
        { status: 404 },
      )
    }
    const changes = await request.json()
    // 서버처럼 끄거나 최고관리자에서 내려 답할 사람이 없는 문의가 남으면 막는다.
    const blocked = blockedByPendingInquiries([{ ...employee, ...changes }])
    if (blocked.length > 0) return pendingAssigneeError(blocked, `/api/v1/users/${params.userId}`)
    // 끄면 승인을 기다리는 자료를 맡을 관리자가 남지 않는 공간이 있어도 막는다.
    const stranded =
      changes.accountStatus === 'inactive' ? spacesLeftWithoutManager(employee, managedScopeKeys(employee.userId)) : []
    if (stranded.length > 0) return spaceManagerRequiredError(stranded, `/api/v1/users/${params.userId}`)
    // 막힌 사람에게는 물어볼 수 없으므로 기다리던 들어가기 요청을 지운다.
    if (changes.accountStatus === 'inactive' && employee.accountStatus !== 'inactive') {
      for (let index = joinRequests.length - 1; index >= 0; index -= 1) {
        const item = joinRequests[index]
        if (item.userId === employee.userId && item.status === 'pending') joinRequests.splice(index, 1)
      }
    }
    Object.assign(employee, changes, {
      department: departments.find((item) => item.departmentId === changes.departmentId) ?? employee.department,
      updatedAt: new Date().toISOString(),
    })
    delete employee.departmentId
    return HttpResponse.json(toUserResponse(employee))
  }),

  // memberCount 는 지울 수 있는지(아래 DELETE)와 같은 기준으로 센다.
  http.get('/api/v1/departments', () => {
    const items = departments.map((department) => ({ ...department, memberCount: departmentMemberCount(department.departmentId) }))
    return HttpResponse.json({ items, page: 1, size: items.length, totalCount: items.length, totalPages: 1 })
  }),

  http.post('/api/v1/departments', async ({ request }) => {
    const body = await request.json()
    if (departments.some((department) => department.name === body.name)) {
      return HttpResponse.json(
        errorBody(409, 'DUPLICATE_DEPARTMENT_NAME', '이미 사용 중인 부서명입니다.', '/api/v1/departments'),
        { status: 409 },
      )
    }
    const department = {
      departmentId: String(Math.max(...departments.map((item) => Number(item.departmentId)), 0) + 1),
      name: body.name,
    }
    departments.push(department)
    return HttpResponse.json({ ...department, memberCount: 0 }, { status: 201 })
  }),

  http.patch('/api/v1/departments/:departmentId', async ({ params, request }) => {
    const department = departments.find((item) => item.departmentId === params.departmentId)
    if (!department) {
      return HttpResponse.json(
        errorBody(404, 'DEPARTMENT_NOT_FOUND', '부서를 찾을 수 없습니다.', `/api/v1/departments/${params.departmentId}`),
        { status: 404 },
      )
    }
    const body = await request.json()
    if (body.name !== undefined) department.name = body.name
    return HttpResponse.json({ ...department, memberCount: departmentMemberCount(department.departmentId) })
  }),

  http.delete('/api/v1/departments/:departmentId', ({ params }) => {
    const index = departments.findIndex((item) => item.departmentId === params.departmentId)
    if (index < 0) {
      return HttpResponse.json(
        errorBody(404, 'DEPARTMENT_NOT_FOUND', '부서를 찾을 수 없습니다.', `/api/v1/departments/${params.departmentId}`),
        { status: 404 },
      )
    }
    if (departmentMemberCount(params.departmentId) > 0) {
      return HttpResponse.json(
        errorBody(409, 'DEPARTMENT_HAS_MEMBERS', '소속 직원이 있는 부서는 삭제할 수 없습니다.', `/api/v1/departments/${params.departmentId}`),
        { status: 409 },
      )
    }
    departments.splice(index, 1)
    return new HttpResponse(null, { status: 204 })
  }),

  http.get('/api/v1/signup-requests', ({ request }) => {
    const denied = denyIfNotSuperAdmin('/api/v1/signup-requests')
    if (denied) return denied
    const url = new URL(request.url)
    const status = url.searchParams.get('status')
    const page = Math.max(1, Number(url.searchParams.get('page')) || 1)
    const size = Math.max(1, Number(url.searchParams.get('size')) || 100)
    const items = signupRequests.filter((item) => !status || item.signupStatus === status)
    const start = (page - 1) * size
    return HttpResponse.json({
      items: items.slice(start, start + size),
      page,
      size,
      totalCount: items.length,
      totalPages: Math.max(1, Math.ceil(items.length / size)),
    })
  }),

  http.post('/api/v1/signup-requests/:userId/approve', async ({ params, request }) => {
    const denied = denyIfNotSuperAdmin(`/api/v1/signup-requests/${params.userId}/approve`)
    if (denied) return denied
    const signup = signupRequests.find((item) => item.userId === params.userId)
    if (!signup) return HttpResponse.json(errorBody(404, 'USER_NOT_FOUND', '가입 요청을 찾을 수 없습니다.', `/api/v1/signup-requests/${params.userId}/approve`), { status: 404 })
    const approvedAt = new Date().toISOString()
    signup.signupStatus = 'approved'
    signup.employeeNo = `2026-${params.userId}`

    // 실제 환경에서는 백엔드가 승인 트랜잭션에서 회원을 활성 직원으로 변경합니다.
    // 목 환경에서도 같은 결과를 확인할 수 있도록 직원 목록 데이터에 승인자를 반영합니다.
    if (!users.some((user) => user.userId === signup.userId)) {
      users.push({
        userId: signup.userId,
        email: signup.email,
        name: signup.name,
        employeeNo: signup.employeeNo,
        role: ROLES.MEMBER,
        department: signup.department,
        signupStatus: 'approved',
        accountStatus: 'active',
        createdAt: signup.requestedAt,
        updatedAt: approvedAt,
      })
    }
    const target = `${signup.name} (${signup.email})`
    recordActivity('signup_approved', { target })
    const { scopeKeys = [] } = await request.json().catch(() => ({}))
    scopeKeys.filter(findSpace).forEach((scopeKey) => {
      spaceMembers.push({ scopeKey, userId: signup.userId, role: SPACE_ROLES.MEMBER, joinedAt: approvedAt })
      recordActivity('space_member_added', { scopeKey, target, detail: '구성원' })
    })

    return HttpResponse.json({
      userId: signup.userId,
      employeeNo: signup.employeeNo,
      signupStatus: 'approved',
      accountStatus: 'active',
      approvedAt,
    })
  }),

  http.post('/api/v1/signup-requests/:userId/reject', ({ params }) => {
    const denied = denyIfNotSuperAdmin(`/api/v1/signup-requests/${params.userId}/reject`)
    if (denied) return denied
    const signup = signupRequests.find((item) => item.userId === params.userId)
    if (!signup) return HttpResponse.json(errorBody(404, 'USER_NOT_FOUND', '가입 요청을 찾을 수 없습니다.', `/api/v1/signup-requests/${params.userId}/reject`), { status: 404 })
    signup.signupStatus = 'rejected'
    recordActivity('signup_rejected', { target: `${signup.name} (${signup.email})` })
    return HttpResponse.json({ userId: signup.userId, signupStatus: 'rejected', accountStatus: 'inactive', rejectedAt: new Date().toISOString() })
  }),

  http.get('/api/v1/inquiries', ({ request }) => {
    const url = new URL(request.url)
    const keyword = (url.searchParams.get('keyword') ?? '').toLowerCase()
    const status = url.searchParams.get('status')
    const priority = url.searchParams.get('priority')
    const page = Math.max(1, Number(url.searchParams.get('page')) || 1)
    const size = Math.max(1, Number(url.searchParams.get('size')) || 20)
    const [sortField, sortDirection = 'desc'] = (url.searchParams.get('sort') ?? 'createdAt,desc').split(',')
    const priorityOrder = { high: 3, normal: 2, low: 1 }

    const memberId = url.searchParams.get('memberId')
    const assigneeId = url.searchParams.get('assigneeId')
    const departmentId = url.searchParams.get('departmentId')
    // 최고관리자가 아니면 내가 쓴 문의와 내가 맡은 문의만 보인다.
    const visibleInquiries = isSuperAdmin(currentUser())
      ? inquiries
      : inquiries.filter(
          (inquiry) => inquiry.author.userId === session.userId || inquiry.assignee.assigneeId === session.userId,
        )
    const items = visibleInquiries
      .filter(
        (inquiry) =>
          (!memberId || inquiry.author.userId === memberId)
          && (!assigneeId || inquiry.assignee.assigneeId === assigneeId)
          && (!departmentId || inquiry.author.department.departmentId === departmentId),
      )
      .filter((inquiry) => {
        const searchable = `${inquiry.title} ${inquiry.author.name}`.toLowerCase()
        return (!keyword || searchable.includes(keyword))
          && (!status || inquiry.status === status)
          && (!priority || inquiry.priority === priority)
      })
      .sort((a, b) => {
        const left = sortField === 'priority' ? priorityOrder[a.priority] : new Date(a.createdAt).getTime()
        const right = sortField === 'priority' ? priorityOrder[b.priority] : new Date(b.createdAt).getTime()
        return sortDirection === 'asc' ? left - right : right - left
      })

    const start = (page - 1) * size
    return HttpResponse.json({
      items: items.slice(start, start + size).map((inquiry) => ({
        ...toInquiryResponse(inquiry),
        unreadAnswer: inquiry.author.userId === session.userId && hasUnreadAnswer(inquiry),
      })),
      page,
      size,
      totalCount: items.length,
      totalPages: Math.max(1, Math.ceil(items.length / size)),
    })
  }),

  http.get('/api/v1/inquiry-assignees', ({ request }) => {
    const keyword = (new URL(request.url).searchParams.get('keyword') ?? '').toLowerCase()
    const items = users
      .filter((user) =>
        canAnswerInquiry(user)
        && (!keyword || user.name.toLowerCase().includes(keyword)),
      )
      .sort((left, right) => left.name.localeCompare(right.name, 'ko'))
      .map((user) => ({
        assigneeId: user.userId,
        name: user.name,
        department: user.department,
        superAdmin: isSuperAdmin(user),
        // 서버와 같이 묻는 사람이 볼 수 있는 공간만 알린다. 최고관리자는 전체 공개 공간을 맨 앞에 둔다.
        managedSpaces: [
          ...(isSuperAdmin(user) ? [findSpace(ALL_SCOPE_KEY)] : []),
          ...spaceMembers
            .filter((item) => item.userId === user.userId && item.role === SPACE_ROLES.MANAGER && canReadSpace(item.scopeKey))
            .map((item) => findSpace(item.scopeKey))
            .sort((left, right) => left.name.localeCompare(right.name, 'ko')),
        ].map(({ scopeKey, name }) => ({ scopeKey, name })),
      }))
    return HttpResponse.json({ items })
  }),

  http.post('/api/v1/inquiries', async ({ request }) => {
    const author = findUserById(session.userId)
    if (!author) {
      return HttpResponse.json(
        errorBody(401, 'INVALID_ACCESS_TOKEN', '로그인이 필요합니다.', '/api/v1/inquiries'),
        { status: 401 },
      )
    }
    const formData = await request.formData()
    const assigneeId = String(formData.get('assigneeId') ?? '')
    const assignee = users.find((user) =>
      user.userId === assigneeId && canAnswerInquiry(user),
    )
    if (!assignee) {
      return HttpResponse.json(
        errorBody(400, 'INVALID_INQUIRY_ASSIGNEE', '선택할 수 없는 담당자입니다.', '/api/v1/inquiries'),
        { status: 400 },
      )
    }
    const nextId = String(Math.max(...inquiries.map((item) => Number(item.inquiryId)), 0) + 1)
    const attachmentFiles = formData.getAll('attachments')
    const attachments = attachmentFiles.map((file, index) => {
      const attachmentId = `${nextId}-${index + 1}`
      inquiryAttachmentFiles.set(attachmentId, file)
      return {
        attachmentId,
        fileName: file.name.normalize('NFC'),
        mimeType: file.type,
        downloadUrl: `/api/v1/inquiries/${nextId}/attachments/${attachmentId}`,
      }
    })
    const inquiry = {
      inquiryId: nextId,
      displayId: `INQ-2024-${String(nextId).padStart(3, '0')}`,
      title: String(formData.get('title') ?? ''),
      content: String(formData.get('content') ?? ''),
      priority: String(formData.get('priority') ?? 'normal'),
      status: 'pending',
      author: {
        userId: author.userId,
        name: author.name,
        department: author.department,
      },
      assignee: {
        assigneeId: assignee.userId,
        name: assignee.name,
        department: assignee.department,
      },
      attachments,
      answer: null,
      createdAt: new Date().toISOString(),
    }
    inquiries.unshift(inquiry)
    return HttpResponse.json(inquiry, { status: 201 })
  }),

  http.get('/api/v1/inquiries/:inquiryId', ({ params }) => {
    const inquiry = inquiries.find((item) => item.inquiryId === params.inquiryId)
    if (!inquiry) {
      return HttpResponse.json(
        errorBody(404, 'INQUIRY_NOT_FOUND', '문의를 찾을 수 없습니다.', `/api/v1/inquiries/${params.inquiryId}`),
        { status: 404 },
      )
    }
    // 쓴 사람이 열어 보면 「새 답변」 알림을 지운다.
    if (inquiry.author.userId === session.userId && hasUnreadAnswer(inquiry)) inquiry.authorReadAt = new Date().toISOString()
    return HttpResponse.json(toInquiryResponse(inquiry))
  }),

  http.get('/api/v1/inquiries/:inquiryId/attachments/:attachmentId', ({ params }) => {
    const inquiry = inquiries.find((item) => item.inquiryId === params.inquiryId)
    const attachment = inquiry?.attachments?.find((item) => item.attachmentId === params.attachmentId)
    const file = inquiryAttachmentFiles.get(params.attachmentId)
    if (!inquiry || !attachment || !file) {
      return HttpResponse.json(
        errorBody(
          404,
          'INQUIRY_ATTACHMENT_NOT_FOUND',
          '첨부 이미지를 찾을 수 없습니다.',
          `/api/v1/inquiries/${params.inquiryId}/attachments/${params.attachmentId}`,
        ),
        { status: 404 },
      )
    }
    return new HttpResponse(file, {
      headers: {
        'Content-Type': file.type || 'application/octet-stream',
        'Content-Disposition': `inline; filename="${encodeURIComponent(file.name)}"`,
      },
    })
  }),

  http.put('/api/v1/inquiries/:inquiryId/answer', async ({ params, request }) => {
    const inquiry = inquiries.find((item) => item.inquiryId === params.inquiryId)
    if (!inquiry) {
      return HttpResponse.json(
        errorBody(404, 'INQUIRY_NOT_FOUND', '문의를 찾을 수 없습니다.', `/api/v1/inquiries/${params.inquiryId}/answer`),
        { status: 404 },
      )
    }
    const { content } = await request.json()
    inquiry.answer = { content, answeredAt: new Date().toISOString() }
    inquiry.status = 'done'
    inquiry.authorReadAt = inquiry.author.userId === session.userId ? new Date().toISOString() : null
    return HttpResponse.json(inquiry.answer)
  }),

  http.get('/api/v1/me/notices', () =>
    HttpResponse.json({
      unreadAnswerCount: inquiries.filter((item) => item.author.userId === session.userId && hasUnreadAnswer(item)).length,
      newRejectionCount: documents.filter(
        (doc) => doc.uploaderId === session.userId && doc.approvalStatus === 'rejected' && doc.rejectionSeenAt === null,
      ).length,
      // 승인할 요청: 내가 관리하는 공간에 온 것. 최고관리자는 모든 공간의 것.
      pendingJoinRequestCount: joinRequests.filter(
        (item) =>
          item.status === 'pending'
          && (isSuperAdmin(currentUser()) || membershipOf(item.scopeKey, session.userId)?.role === SPACE_ROLES.MANAGER),
      ).length,
      joinRequestResultCount: joinRequests.filter(
        (item) => item.userId === session.userId && item.status !== 'pending' && item.resultSeenAt === null,
      ).length,
    }),
  ),

  http.post('/api/v1/me/notices/join-requests/read', () => {
    const now = new Date().toISOString()
    joinRequests
      .filter((item) => item.userId === session.userId && item.status !== 'pending' && item.resultSeenAt === null)
      .forEach((item) => {
        item.resultSeenAt = now
      })
    return new HttpResponse(null, { status: 204 })
  }),

  http.post('/api/v1/me/notices/rejections/read', () => {
    const now = new Date().toISOString()
    documents
      .filter((doc) => doc.uploaderId === session.userId && doc.approvalStatus === 'rejected' && doc.rejectionSeenAt === null)
      .forEach((doc) => {
        doc.rejectionSeenAt = now
      })
    return new HttpResponse(null, { status: 204 })
  }),

  // 지금 담당자·최고관리자는 언제든, 쓴 사람은 답을 받기 전까지만 넘긴다. 관계없는 사람에게는 문의를 숨긴다.
  http.patch('/api/v1/inquiries/:inquiryId/assignee', async ({ params, request }) => {
    const path = `/api/v1/inquiries/${params.inquiryId}/assignee`
    const me = currentUser()
    const inquiry = inquiries.find((item) => item.inquiryId === params.inquiryId)
    const author = inquiry?.author.userId === me?.userId
    const handler = me && (isSuperAdmin(me) || inquiry?.assignee.assigneeId === me.userId)
    const { assigneeId } = await request.json()
    const next = users.find((user) => user.userId === String(assigneeId) && canAnswerInquiry(user))
    if (!next) {
      return HttpResponse.json(errorBody(409, 'INQUIRY_ASSIGNEE_NOT_ELIGIBLE', '선택한 회원은 문의 담당자로 지정할 수 없습니다.', path), { status: 409 })
    }
    if (!inquiry || (!author && !handler)) {
      return HttpResponse.json(errorBody(404, 'INQUIRY_NOT_FOUND', '문의가 없거나 조회할 수 없습니다.', path), { status: 404 })
    }
    if (!handler && inquiry.status !== 'pending') {
      return HttpResponse.json(
        errorBody(409, 'INQUIRY_ALREADY_ANSWERED', '답변을 받은 문의는 담당자를 바꿀 수 없습니다. 더 물을 것은 새 문의로 보내 주세요.', path),
        { status: 409 },
      )
    }
    if (inquiry.assignee.assigneeId !== next.userId) {
      recordActivity('inquiry_reassigned', {
        target: `문의 「${inquiry.title}」`,
        detail: `${inquiry.assignee.name} → ${next.name}`,
      })
      inquiry.assignee = { assigneeId: next.userId, name: next.name, department: next.department }
    }
    return HttpResponse.json(toInquiryResponse(inquiry))
  }),

  http.delete('/api/v1/inquiries/:inquiryId', ({ params }) => {
    const me = currentUser()
    const index = inquiries.findIndex((item) => item.inquiryId === params.inquiryId)
    const inquiry = inquiries[index]
    if (!inquiry || (inquiry.author.userId !== me?.userId && inquiry.assignee.assigneeId !== me?.userId)) {
      return HttpResponse.json(
        errorBody(403, 'INQUIRY_FORBIDDEN', '문의에 대한 권한이 없습니다.', `/api/v1/inquiries/${params.inquiryId}`),
        { status: 403 },
      )
    }
    inquiries.splice(index, 1)
    return new HttpResponse(null, { status: 204 })
  }),

  http.post('/api/v1/questions', async ({ request }) => {
    if (!session.userId) {
      return HttpResponse.json(
        errorBody(401, 'INVALID_ACCESS_TOKEN', '로그인이 필요합니다.', '/api/v1/questions'),
        { status: 401 },
      )
    }
    const body = await request.json()
    const question = String(body.question ?? '').trim()
    if (!question) {
      return HttpResponse.json(
        errorBody(400, 'INVALID_QUESTION', '질문을 입력해주세요.', '/api/v1/questions'),
        { status: 400 },
      )
    }
    // AI 서버가 죽었거나 답을 만들지 못한 경우를 화면에서 볼 수 있게 한다. 서버(AiClientErrorMapper)의 기본 안내와 같다.
    if (question.includes('AI 오류')) {
      return HttpResponse.json(
        errorBody(503, 'AI_SERVER_UNAVAILABLE', '답변을 처리 중 문제가 생겼습니다. 잠시 후 다시 시도해주세요.', '/api/v1/questions'),
        { status: 503 },
      )
    }

    const conversationId = body.conversationId || `chat-${Date.now()}`
    const questionId = String(Date.now())
    const mentionsLeave = /연차|휴가|반차/.test(question)
    const mentionsSchedule = /일정|회의|행사/.test(question)
    const mentionsWiki = /규정|위키|문서|절차|정책/.test(question)
    const questionType = mentionsSchedule && mentionsWiki ? 'mixed' : mentionsSchedule ? 'schedule' : 'wiki'
    const wikiSource = {
      type: 'wiki',
      wikiId: '101',
      title: '휴가 규정',
      evidenceDocuments: [{
        documentId: '1',
        originalFileName: '취업규칙.pdf',
        downloadUrl: '/api/v1/documents/1/file',
      }],
    }
    const scheduleSource = {
      type: 'schedule',
      scheduleId: '31',
      title: '사내 주요 일정',
    }
    const answers = {
      mixed: '관련 사내 규정과 등록된 일정을 함께 확인했습니다. 연차는 근태관리 시스템에서 신청하며, 일정에 표시된 승인 기한 전에 결재를 완료해주세요.',
      schedule: '등록된 일정 기준으로 확인했습니다. 상세한 날짜와 시간은 홈 캘린더의 해당 일정을 선택해 확인할 수 있습니다.',
      wiki: '사내 위키 기준으로 확인했습니다. 관련 규정과 절차는 아래 출처에서 자세히 확인할 수 있습니다.',
    }
    const sources = questionType === 'mixed'
      ? [wikiSource, scheduleSource]
      : questionType === 'schedule'
        ? [scheduleSource]
        : [wikiSource]
    const result = {
      conversationId,
      questionId,
      questionType,
      question,
      answer: mentionsLeave
        ? '쉬는 날 **3일 전까지** 팀장에게 신청합니다. 급한 일이면 당일 아침에 알리고 출근한 뒤 신청해도 됩니다.\n\n반차는 하루 전까지 신청하면 됩니다.'
        : answers[questionType],
      sources,
      createdAt: new Date().toISOString(),
    }
    questionHistory.unshift({ ...result, userId: session.userId })
    return HttpResponse.json(result)
  }),

  http.get('/api/v1/questions', ({ request }) => {
    const url = new URL(request.url)
    const page = Math.max(1, Number(url.searchParams.get('page')) || 1)
    const size = Math.max(1, Number(url.searchParams.get('size')) || 20)
    const conversationId = url.searchParams.get('conversationId')
    const questionType = url.searchParams.get('questionType')
    const items = questionHistory.filter((item) =>
      item.userId === session.userId
      && (!conversationId || item.conversationId === conversationId)
      && (!questionType || item.questionType === questionType),
    )
    const start = (page - 1) * size
    return HttpResponse.json({
      items: items.slice(start, start + size).map(({ userId: _userId, ...item }) => item),
      page,
      size,
      totalCount: items.length,
      totalPages: Math.max(1, Math.ceil(items.length / size)),
    })
  }),

  // --- 일정 ---
  http.get('/api/v1/schedules', ({ request }) => {
    const url = new URL(request.url)
    const startDate = url.searchParams.get('startDate')
    const endDate = url.searchParams.get('endDate')
    const status = url.searchParams.get('status')
    const visibilityType = url.searchParams.get('visibilityType')
    const scopeKey = url.searchParams.get('scopeKey')
    let items = schedules
    // 기간 필터(겹치는 일정만). 실제 서버처럼 날짜를 회사 시간(기본 한국 시간)의 하루로 읽는다.
    // UTC 로 자르면 아침 9시 전 일정이 첫날에서 빠지고 다음 날 아침 일정이 들어온다.
    if (startDate && endDate) {
      const from = new Date(`${startDate}T00:00:00+09:00`).getTime()
      const toExclusive = new Date(`${endDate}T00:00:00+09:00`).getTime() + 24 * 60 * 60 * 1000
      items = items.filter(
        (s) => new Date(s.endAt).getTime() >= from && new Date(s.startAt).getTime() < toExclusive,
      )
    }
    if (status) items = items.filter((s) => s.status === status)
    if (visibilityType) items = items.filter((s) => s.visibilityType === visibilityType)
    if (scopeKey) items = items.filter((s) => (s.scopeKeys ?? []).includes(scopeKey))
    return HttpResponse.json({ items: items.map(toScheduleResponse) })
  }),

  // 일정 파일을 읽어 승인 대기 일정을 만든다. 실제 서버는 AI 가 읽지만 목은 「YYYY-MM-DD 제목」 줄만 찾는다.
  // 일정이 하나도 없으면 오류가 아니라 200 no_schedule 이다(ScheduleSourceController).
  http.post('/api/v1/schedule-sources', async ({ request }) => {
    const path = '/api/v1/schedule-sources'
    const form = await request.formData()
    const file = form.get('file')
    const visibilityType = form.get('visibilityType')
    const scopeKeys = String(form.get('scopeKeys') ?? '').split(',').map((key) => key.trim()).filter(Boolean)
    if (!file || !['all', 'space'].includes(visibilityType) || (visibilityType === 'space' && scopeKeys.length === 0)) {
      return HttpResponse.json(
        errorBody(400, 'INVALID_SCHEDULE_SOURCE', '일정 원본문서 형식 또는 공개 범위가 올바르지 않습니다.', path),
        { status: 400 },
      )
    }
    const publishable = visibilityType === 'all' ? isSuperAdmin(currentUser()) : scopeKeys.every(canManageSpace)
    if (!publishable) {
      return HttpResponse.json(
        errorBody(403, 'ADMIN_PERMISSION_REQUIRED', '관리하는 공간에만 일정을 공개할 수 있습니다.', path),
        { status: 403 },
      )
    }
    const sourceGroupKey = `sg-mock-${Date.now()}`
    const drafts = [...(await file.text()).matchAll(/(\d{4})[-.](\d{2})[-.](\d{2})\s+(.+)/g)].map(
      ([, year, month, day, title]) => ({
        scheduleId: String(++scheduleSeq),
        title: title.trim(),
        content: null,
        targetText: null,
        location: null,
        visibilityType,
        scopeKeys: visibilityType === 'space' ? scopeKeys : [],
        startAt: `${year}-${month}-${day}T01:00:00Z`,
        endAt: `${year}-${month}-${day}T02:00:00Z`,
        status: 'draft',
        updatedAt: new Date().toISOString(),
        sourceGroupKey,
        sourceOriginalFileName: file.name,
      }),
    )
    if (drafts.length === 0) {
      return HttpResponse.json({ sourceGroupKey, status: 'no_schedule', draftSchedules: [] })
    }
    schedules.push(...drafts)
    return HttpResponse.json(
      {
        sourceGroupKey,
        status: 'extracted',
        draftSchedules: drafts.map(({ sourceGroupKey: _group, sourceOriginalFileName: _name, updatedAt: _at, ...draft }) => draft),
      },
      { status: 201 },
    )
  }),

  http.post('/api/v1/schedules/:id/approve', async ({ params, request }) => {
    const { expectedUpdatedAt } = await request.json()
    const target = schedules.find((s) => s.scheduleId === params.id)
    if (!target) return new HttpResponse(null, { status: 404 })
    if (expectedUpdatedAt && expectedUpdatedAt !== target.updatedAt) {
      return HttpResponse.json(
        { code: 'SCHEDULE_VERSION_CONFLICT', message: '다른 사용자가 먼저 수정한 일정입니다.' },
        { status: 409 },
      )
    }
    target.status = 'approved'
    return HttpResponse.json(toScheduleResponse(target))
  }),

  http.post('/api/v1/schedules', async ({ request }) => {
    const body = await request.json()
    const created = {
      scheduleId: String(++scheduleSeq),
      title: body.title,
      content: body.content ?? null,
      targetText: body.targetText ?? null,
      location: body.location ?? null,
      visibilityType: body.visibilityType ?? 'personal',
      scopeKeys: body.scopeKeys ?? [],
      startAt: body.startAt,
      endAt: body.endAt,
      status: 'approved',
    }
    schedules.push(created)
    return HttpResponse.json(created, { status: 201 })
  }),

  http.patch('/api/v1/schedules/:id', async ({ params, request }) => {
    const body = await request.json()
    const target = schedules.find((s) => s.scheduleId === params.id)
    if (!target) return new HttpResponse(null, { status: 404 })
    Object.assign(target, body)
    return HttpResponse.json(toScheduleResponse(target))
  }),

  http.delete('/api/v1/schedules/:id', ({ params }) => {
    const idx = schedules.findIndex((s) => s.scheduleId === params.id)
    if (idx !== -1) schedules.splice(idx, 1)
    return new HttpResponse(null, { status: 204 })
  }),
]

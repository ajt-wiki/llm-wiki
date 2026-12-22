import { http, HttpResponse } from 'msw'
import { ALL_SCOPE_KEY, SPACE_ROLES } from '@/shared/constants/enums'
import {
  activityLogs,
  blockedByPendingInquiries,
  canManageSpace,
  canReadSpace,
  currentUser,
  documentCategories,
  documents,
  findSpace,
  findUserById,
  isSuperAdmin,
  issueCategoryId,
  joinRequests,
  managesAnySpace,
  membershipOf,
  recordActivity,
  session,
  spacesLeftWithoutManager,
  spaceMembers,
  spaces,
  wikis,
} from '../db'
import { forbidden, mockError, pendingAssigneeError, spaceManagerRequiredError } from '../errors'

const nameOf = (user) => `${user.name} (${user.email})`
const notFound = () => mockError(404, 'SPACE_NOT_FOUND', '존재하지 않거나 접근할 수 없는 공간입니다.')
const isProtected = (scopeKey) => scopeKey === ALL_SCOPE_KEY
const protectedError = () =>
  mockError(409, 'SPACE_PROTECTED', '전체 공개 공간은 이름을 바꾸거나 지우거나 구성원을 정할 수 없습니다.')

function toSpace(space) {
  const members = spaceMembers.filter((item) => item.scopeKey === space.scopeKey)
  const decides = isSuperAdmin(currentUser()) || canManageSpace(space.scopeKey)
  return {
    ...space,
    myRole: membershipOf(space.scopeKey, session.userId)?.role ?? null,
    canManage: canManageSpace(space.scopeKey),
    memberCount: members.length,
    // 서버와 같이 막힌 계정은 승인할 관리자로 세지 않는다.
    managerCount: members.filter((item) => item.role === SPACE_ROLES.MANAGER && isActive(findUserById(item.userId))).length,
    hidden: Boolean(space.hidden),
    // 들어가기 요청은 처리할 수 있는 사람에게만 센다.
    joinRequestCount: decides
      ? joinRequests.filter((item) => item.scopeKey === space.scopeKey && item.status === 'pending').length
      : 0,
  }
}

// ── 들어가기 요청 (서버 SpaceJoinRequestService 와 같은 규칙) ─────────────
const requestNotFound = () =>
  mockError(404, 'SPACE_JOIN_REQUEST_NOT_FOUND', '들어가기 요청을 찾을 수 없습니다. 요청한 사람이 취소했을 수 있습니다.')
const alreadyDecided = (request) =>
  mockError(
    409,
    'SPACE_JOIN_REQUEST_DECIDED',
    request.status === 'approved' ? '이미 승인한 요청입니다.' : '이미 거절한 요청입니다.',
  )
// 서버의 String 비교처럼 글자 순서로 늘어놓는다.
const byName = (a, b) => (a.name < b.name ? -1 : a.name > b.name ? 1 : 0)
const hasUnseenResult = (request) => request.status !== 'pending' && request.resultSeenAt === null

function toJoinRequest(request) {
  const { requestId, scopeKey, status, reason, requestedAt, decidedAt, decidedBy } = request
  return { requestId, scopeKey, status, reason, requestedAt, decidedAt, decidedByName: findUserById(decidedBy)?.name ?? null }
}

function toPendingRequest({ requestId, userId, reason, requestedAt }) {
  const { name, email, department } = findUserById(userId)
  return { requestId, userId, name, email, department, reason, requestedAt }
}

function toCompanySpace(space) {
  const members = spaceMembers.filter((item) => item.scopeKey === space.scopeKey)
  const request = joinRequests.find((item) => item.scopeKey === space.scopeKey && item.userId === session.userId) ?? null
  let myStatus = request && request.status !== 'approved' ? request.status : 'none'
  if (membershipOf(space.scopeKey, session.userId)) myStatus = 'member'
  return {
    scopeKey: space.scopeKey,
    name: space.name,
    // 물어볼 수 있는 관리자만 적는다.
    managers: members
      .filter((item) => item.role === SPACE_ROLES.MANAGER)
      .map((item) => findUserById(item.userId))
      .filter(isActive)
      .sort(byName)
      .map((user) => ({ userId: user.userId, name: user.name })),
    memberCount: members.length,
    myStatus,
    myRequest: request ? toJoinRequest(request) : null,
    canRequest: !space.hidden && (myStatus === 'none' || myStatus === 'rejected'),
  }
}

// 그 공간의 관리자나 최고관리자만 처리한다. 구성원에게는 403, 들어가 있지 않은 사람에게는 공간을 알리지 않는다.
function deciderError(scopeKey) {
  if (isSuperAdmin(currentUser()) || canManageSpace(scopeKey)) return null
  return canReadSpace(scopeKey) ? forbidden('공간 관리자만 들어가기 요청을 처리할 수 있습니다.') : notFound()
}

// 승인·거절에서는 들어가 있지 않은 사람에게 공간 대신 요청이 없다고 답한다. 번호로 요청이 있는지 알아내지 못하게 한다.
function decisionError(request) {
  if (!isSuperAdmin(currentUser()) && !canReadSpace(request.scopeKey)) return requestNotFound()
  return deciderError(request.scopeKey)
}

function decide(request, status) {
  request.status = status
  request.decidedBy = session.userId
  request.decidedAt = new Date().toISOString()
  request.resultSeenAt = null
}

// 서버처럼 바로 넣은 것과 구별해 남기고, 요청한 사람이 적은 이유를 덧붙인다.
function recordJoinDecision(action, request, requester) {
  const reason = request.reason?.trim()
  recordActivity(action, { scopeKey: request.scopeKey, target: nameOf(requester), detail: reason ? `이유: ${reason}` : null })
}

const isActive = (user) => user?.signupStatus === 'approved' && user?.accountStatus === 'active'

function toMember({ userId, role, joinedAt }) {
  const user = findUserById(userId)
  const { name, email, department } = user
  return { userId, name, email, department, role, joinedAt, accountStatus: isActive(user) ? 'active' : 'inactive' }
}

function removeWhere(items, matches) {
  for (let index = items.length - 1; index >= 0; index -= 1) {
    if (matches(items[index])) items.splice(index, 1)
  }
}

export const spaceHandlers = [
  http.get('/api/v1/spaces', () => {
    const visible = spaces.filter((space) => isSuperAdmin(currentUser()) || canReadSpace(space.scopeKey))
    return HttpResponse.json({ items: visible.map(toSpace) })
  }),

  http.post('/api/v1/spaces', async ({ request }) => {
    if (!isSuperAdmin(currentUser())) return forbidden()
    const { name } = await request.json()
    if (spaces.some((space) => space.name === name)) {
      return mockError(409, 'SPACE_NAME_DUPLICATED', '이미 있는 공간 이름입니다.')
    }
    const space = { scopeKey: `S-${Date.now()}`, name }
    spaces.push(space)
    spaceMembers.push({
      scopeKey: space.scopeKey,
      userId: session.userId,
      role: SPACE_ROLES.MANAGER,
      joinedAt: new Date().toISOString(),
    })
    documentCategories.push({
      documentCategoryId: issueCategoryId(),
      scopeKey: space.scopeKey,
      name: '기본',
      description: '',
    })
    recordActivity('space_created', { scopeKey: space.scopeKey, target: name })
    return HttpResponse.json(toSpace(space), { status: 201 })
  }),

  http.patch('/api/v1/spaces/:scopeKey', async ({ params, request }) => {
    if (!isSuperAdmin(currentUser())) return forbidden()
    if (isProtected(params.scopeKey)) return protectedError()
    const space = findSpace(params.scopeKey)
    if (!space) return notFound()
    const oldName = space.name
    space.name = (await request.json()).name
    recordActivity('space_renamed', {
      scopeKey: space.scopeKey,
      target: space.name,
      detail: `바꾸기 전: ${oldName}`,
    })
    return HttpResponse.json(toSpace(space))
  }),

  http.delete('/api/v1/spaces/:scopeKey', ({ params }) => {
    if (!isSuperAdmin(currentUser())) return forbidden()
    if (isProtected(params.scopeKey)) return protectedError()
    const space = findSpace(params.scopeKey)
    if (!space) return notFound()
    const inSpace = (item) => item.scopeKey === space.scopeKey
    // 이 공간만 관리하던 사람은 문의를 맡을 수 없게 된다. 묻는 사람이 그 사람의 다른 공간을 못 봐도 서버는 안다.
    const managers = spaceMembers
      .filter((item) => inSpace(item) && item.role === SPACE_ROLES.MANAGER)
      .map((item) => findUserById(item.userId))
    const blocked = blockedByPendingInquiries(managers, inSpace)
    if (blocked.length > 0) return pendingAssigneeError(blocked, `/api/v1/spaces/${space.scopeKey}`)
    recordActivity('space_deleted', { scopeKey: space.scopeKey, target: space.name })
    ;[documents, documentCategories, wikis, joinRequests, spaceMembers, spaces].forEach((items) => removeWhere(items, inSpace))
    return new HttpResponse(null, { status: 204 })
  }),

  http.get('/api/v1/spaces/:scopeKey/members', ({ params }) => {
    if (isProtected(params.scopeKey)) return protectedError()
    if (!findSpace(params.scopeKey)) return notFound()
    if (!isSuperAdmin(currentUser()) && !canReadSpace(params.scopeKey)) return notFound()
    const items = spaceMembers.filter((item) => item.scopeKey === params.scopeKey).map(toMember)
    return HttpResponse.json({ items })
  }),

  http.put('/api/v1/spaces/:scopeKey/members/:userId', async ({ params, request }) => {
    const { scopeKey, userId } = params
    if (isProtected(scopeKey)) return protectedError()
    if (!findSpace(scopeKey)) return notFound()
    const { role } = await request.json()
    const existing = membershipOf(scopeKey, userId)
    // 서버처럼 넣을 수 있는 사람인지 먼저 본다. 넣으려는 사람에 따라 답이 달라지지 않는다.
    if (!isSuperAdmin(currentUser())) {
      if (!canManageSpace(scopeKey)) return forbidden('공간 관리자만 사람을 넣을 수 있습니다.')
      if (role === SPACE_ROLES.MANAGER || existing?.role === SPACE_ROLES.MANAGER) {
        return forbidden('공간 관리자는 최고관리자만 정할 수 있습니다.')
      }
    }
    // 서버처럼 바뀐 것이 없으면 기록을 남기지 않는다. 같은 요청을 두 번 보내도 기록은 한 번이다.
    if (existing?.role === role) return HttpResponse.json(toMember(existing))
    if (existing && role !== SPACE_ROLES.MANAGER) {
      const blocked = blockedByPendingInquiries([findUserById(userId)], (item) => item === existing)
      if (blocked.length > 0) return pendingAssigneeError(blocked, `/api/v1/spaces/${scopeKey}/members/${userId}`)
      const stranded = existing.role === SPACE_ROLES.MANAGER ? spacesLeftWithoutManager(findUserById(userId), [scopeKey]) : []
      if (stranded.length > 0) return spaceManagerRequiredError(stranded, `/api/v1/spaces/${scopeKey}/members/${userId}`)
    }
    const member = existing ?? { scopeKey, userId, joinedAt: new Date().toISOString() }
    member.role = role
    if (!existing) {
      spaceMembers.push(member)
      // 들어가기를 기다리던 사람이면 넣은 사람이 승인한 것으로 남긴다.
      const waiting = joinRequests.find((item) => item.scopeKey === scopeKey && item.userId === userId)
      if (waiting?.status === 'pending') decide(waiting, 'approved')
    }
    const joinAction = userId === session.userId ? 'space_entered' : 'space_member_added'
    recordActivity(existing ? 'space_member_role_changed' : joinAction, {
      scopeKey,
      target: nameOf(findUserById(userId)),
      detail: role === SPACE_ROLES.MANAGER ? '공간 관리자' : '구성원',
    })
    return HttpResponse.json(toMember(member))
  }),

  http.delete('/api/v1/spaces/:scopeKey/members/:userId', ({ params }) => {
    const { scopeKey, userId } = params
    const member = membershipOf(scopeKey, userId)
    if (!member) return mockError(404, 'SPACE_MEMBER_NOT_FOUND', '공간에 없는 사용자입니다.')
    const self = userId === session.userId
    const allowed =
      self
      || isSuperAdmin(currentUser())
      || (canManageSpace(scopeKey) && member.role !== SPACE_ROLES.MANAGER)
    if (!allowed) return forbidden()
    const blocked = blockedByPendingInquiries([findUserById(userId)], (item) => item === member)
    if (blocked.length > 0) return pendingAssigneeError(blocked, `/api/v1/spaces/${scopeKey}/members/${userId}`)
    const stranded = member.role === SPACE_ROLES.MANAGER ? spacesLeftWithoutManager(findUserById(userId), [scopeKey]) : []
    if (stranded.length > 0) return spaceManagerRequiredError(stranded, `/api/v1/spaces/${scopeKey}/members/${userId}`)
    recordActivity('space_member_removed', {
      scopeKey,
      target: nameOf(findUserById(userId)),
      detail: self ? '스스로 나감' : null,
    })
    spaceMembers.splice(spaceMembers.indexOf(member), 1)
    return new HttpResponse(null, { status: 204 })
  }),

  http.put('/api/v1/spaces/:scopeKey/visibility', async ({ params, request }) => {
    const { hidden } = await request.json()
    if (typeof hidden !== 'boolean') return mockError(400, 'INVALID_REQUEST', '요청값을 확인해주세요.')
    const space = findSpace(params.scopeKey)
    if (!space) return notFound()
    if (isProtected(space.scopeKey)) return protectedError()
    if (!isSuperAdmin(currentUser()) && !canReadSpace(space.scopeKey)) return notFound()
    if (!isSuperAdmin(currentUser()) && !canManageSpace(space.scopeKey)) {
      return forbidden('공간 관리자만 공간 찾기에서 숨길 수 있습니다.')
    }
    if (Boolean(space.hidden) !== hidden) {
      space.hidden = hidden
      recordActivity('space_visibility_changed', {
        scopeKey: space.scopeKey,
        target: space.name,
        detail: hidden ? '다른 직원에게 보이지 않음' : '다른 직원에게 보임',
      })
    }
    return HttpResponse.json(toSpace(space))
  }),

  // 숨긴 공간은 들어가 있거나, 기다리는 요청이나 아직 보지 않은 결과가 있을 때만 보인다.
  http.get('/api/v1/company-spaces', () => {
    const mine = (space) => joinRequests.find((item) => item.scopeKey === space.scopeKey && item.userId === session.userId)
    const items = spaces
      .filter((space) => !isProtected(space.scopeKey))
      .filter((space) => {
        const request = mine(space)
        return (
          !space.hidden
          || membershipOf(space.scopeKey, session.userId)
          || (request && (request.status === 'pending' || hasUnseenResult(request)))
        )
      })
      .sort(byName)
      .map(toCompanySpace)
    return HttpResponse.json({ items })
  }),

  http.post('/api/v1/spaces/:scopeKey/join-requests', async ({ params, request }) => {
    const text = await request.text()
    const reason = (text ? JSON.parse(text).reason : null)?.replace(/\s*\n\s*/g, ' ').trim() || null
    if (reason && reason.length > 200) return mockError(400, 'INVALID_REQUEST', '이유는 200자 이하로 적어 주세요.')
    const space = findSpace(params.scopeKey)
    if (!space) return notFound()
    if (isProtected(space.scopeKey)) return protectedError()
    if (membershipOf(space.scopeKey, session.userId)) {
      return mockError(409, 'SPACE_ALREADY_JOINED', '이미 들어가 있는 공간입니다.')
    }
    if (space.hidden) return notFound()
    const existing = joinRequests.find((item) => item.scopeKey === space.scopeKey && item.userId === session.userId)
    if (existing?.status === 'pending') {
      return mockError(
        409,
        'SPACE_JOIN_ALREADY_REQUESTED',
        '이미 들어가기를 요청한 공간입니다. 관리자가 답할 때까지 기다려 주세요.',
      )
    }
    // 거절된 뒤 다시 요청하면 같은 줄을 처음부터 다시 쓴다.
    const row = existing ?? { requestId: String(Date.now() + joinRequests.length), scopeKey: space.scopeKey, userId: session.userId }
    Object.assign(row, {
      reason,
      status: 'pending',
      requestedAt: new Date().toISOString(),
      decidedBy: null,
      decidedAt: null,
      resultSeenAt: null,
    })
    if (!existing) joinRequests.push(row)
    return HttpResponse.json(toJoinRequest(row), { status: 201 })
  }),

  http.get('/api/v1/spaces/:scopeKey/join-requests', ({ params }) => {
    if (!findSpace(params.scopeKey)) return notFound()
    if (isProtected(params.scopeKey)) return protectedError()
    const denied = deciderError(params.scopeKey)
    if (denied) return denied
    const items = joinRequests
      .filter((item) => item.scopeKey === params.scopeKey && item.status === 'pending')
      .sort((a, b) => a.requestedAt.localeCompare(b.requestedAt))
      .map(toPendingRequest)
    return HttpResponse.json({ items })
  }),

  // 승인은 사람 넣기와 같이 넣고 「요청 승인」으로 기록한다. 다시 눌러도 결과가 같다.
  http.post('/api/v1/space-join-requests/:requestId/approve', ({ params }) => {
    const request = joinRequests.find((item) => item.requestId === params.requestId)
    if (!request) return requestNotFound()
    const denied = decisionError(request)
    if (denied) return denied
    if (request.status === 'rejected') return alreadyDecided(request)
    const requester = findUserById(request.userId)
    if (request.status === 'pending' && !isActive(requester)) {
      return mockError(409, 'SPACE_MEMBER_NOT_ELIGIBLE', '가입이 승인된 활성 사용자만 공간에 넣을 수 있습니다.')
    }
    // 서버처럼 기다리던 요청을 승인할 때만 넣는다. 다시 승인해도 그사이 나간 사람을 다시 넣지 않는다.
    if (request.status !== 'pending') return HttpResponse.json(toJoinRequest(request))
    decide(request, 'approved')
    if (!membershipOf(request.scopeKey, request.userId)) {
      spaceMembers.push({
        scopeKey: request.scopeKey,
        userId: request.userId,
        role: SPACE_ROLES.MEMBER,
        joinedAt: new Date().toISOString(),
      })
    }
    recordJoinDecision('space_join_approved', request, requester)
    return HttpResponse.json(toJoinRequest(request))
  }),

  http.post('/api/v1/space-join-requests/:requestId/reject', ({ params }) => {
    const request = joinRequests.find((item) => item.requestId === params.requestId)
    if (!request) return requestNotFound()
    const denied = decisionError(request)
    if (denied) return denied
    if (request.status === 'approved') return alreadyDecided(request)
    if (request.status === 'pending') {
      decide(request, 'rejected')
      recordJoinDecision('space_join_rejected', request, findUserById(request.userId))
    }
    return HttpResponse.json(toJoinRequest(request))
  }),

  // 요청한 사람이 기다리는 요청을 거둔다. 남의 요청은 없는 것과 같다.
  http.delete('/api/v1/space-join-requests/:requestId', ({ params }) => {
    const request = joinRequests.find((item) => item.requestId === params.requestId && item.userId === session.userId)
    if (!request) return requestNotFound()
    if (request.status !== 'pending') return alreadyDecided(request)
    joinRequests.splice(joinRequests.indexOf(request), 1)
    return new HttpResponse(null, { status: 204 })
  }),

  http.get('/api/v1/activity-logs', ({ request }) => {
    if (!managesAnySpace()) return forbidden()
    const { searchParams } = new URL(request.url)
    const page = Number(searchParams.get('page') ?? 1)
    const size = Number(searchParams.get('size') ?? 30)
    const scopeKey = searchParams.get('scopeKey')
    // 최고관리자도 들어가지 않은 공간의 자료 이름은 보지 못한다.
    const visible = activityLogs.filter(
      (log) =>
        (!scopeKey || log.scopeKey === scopeKey)
        && (canManageSpace(log.scopeKey)
          || (isSuperAdmin(currentUser()) && !log.action.startsWith('document_'))),
    )
    return HttpResponse.json({
      items: visible.slice((page - 1) * size, page * size),
      page,
      size,
      totalCount: visible.length,
    })
  }),
]

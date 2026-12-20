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
  managesAnySpace,
  membershipOf,
  recordActivity,
  session,
  spaceMembers,
  spaces,
  wikis,
} from '../db'
import { forbidden, mockError, pendingAssigneeError } from '../errors'

const nameOf = (user) => `${user.name} (${user.email})`
const notFound = () => mockError(404, 'SPACE_NOT_FOUND', '존재하지 않거나 접근할 수 없는 공간입니다.')
const isProtected = (scopeKey) => scopeKey === ALL_SCOPE_KEY
const protectedError = () =>
  mockError(409, 'SPACE_PROTECTED', '전체 공개 공간은 이름을 바꾸거나 지우거나 구성원을 정할 수 없습니다.')

function toSpace(space) {
  const members = spaceMembers.filter((item) => item.scopeKey === space.scopeKey)
  return {
    ...space,
    myRole: membershipOf(space.scopeKey, session.userId)?.role ?? null,
    canManage: canManageSpace(space.scopeKey),
    memberCount: members.length,
    // 서버와 같이 막힌 계정은 승인할 관리자로 세지 않는다.
    managerCount: members.filter((item) => item.role === SPACE_ROLES.MANAGER && isActive(findUserById(item.userId))).length,
  }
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
    ;[documents, documentCategories, wikis, spaceMembers, spaces].forEach((items) => removeWhere(items, inSpace))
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
    const touchesManager = role === SPACE_ROLES.MANAGER || existing?.role === SPACE_ROLES.MANAGER
    if (!isSuperAdmin(currentUser()) && (touchesManager || !canManageSpace(scopeKey))) {
      return forbidden(
        touchesManager ? '공간 관리자는 최고관리자만 정할 수 있습니다.' : '공간 관리자만 사람을 넣을 수 있습니다.',
      )
    }
    if (existing && role !== SPACE_ROLES.MANAGER) {
      const blocked = blockedByPendingInquiries([findUserById(userId)], (item) => item === existing)
      if (blocked.length > 0) return pendingAssigneeError(blocked, `/api/v1/spaces/${scopeKey}/members/${userId}`)
    }
    const member = existing ?? { scopeKey, userId, joinedAt: new Date().toISOString() }
    member.role = role
    if (!existing) spaceMembers.push(member)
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
    recordActivity('space_member_removed', {
      scopeKey,
      target: nameOf(findUserById(userId)),
      detail: self ? '스스로 나감' : null,
    })
    spaceMembers.splice(spaceMembers.indexOf(member), 1)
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

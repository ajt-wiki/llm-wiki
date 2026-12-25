export function visible(viewer, rows) {
  const memberships = new Set(viewer.memberScopes)
  const managed = new Set(viewer.managedScopes)

  return rows.filter(({ kind, scope, ownerId, status }) => {
    const own = ownerId === viewer.id
    if (kind === 'personal') return own && status === 'APPROVED'

    const shared = scope === 'ALL'
    if (!shared && !memberships.has(scope)) return false
    const manager = shared ? viewer.superAdmin : managed.has(scope)

    switch (kind) {
      case 'doc':
        return (
          status === 'APPROVED' ||
          ((status === 'PENDING' || status === 'REJECTED') && (own || manager))
        )
      case 'wiki':
        return status === 'APPLIED'
      case 'schedule':
        return status === 'APPROVED' || (status === 'DRAFT' && manager)
      default:
        return false
    }
  })
}

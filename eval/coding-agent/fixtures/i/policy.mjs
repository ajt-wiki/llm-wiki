const MiB = 1024 * 1024

export function actions(viewer, item) {
  const pending = item.status === 'PENDING'
  const answered = item.status === 'ANSWERED'
  const known = pending || answered
  const author = viewer.id === item.authorId
  const assignee = viewer.id === item.assigneeId
  const handler = assignee || viewer.superAdmin
  const view = known && (author || handler)

  return {
    view,
    download: view,
    remove: known && (author || assignee),
    answer: pending && handler,
    editReply: answered && handler,
    deleteReply: answered && handler,
    reassign: known && (handler || (author && pending)),
  }
}

export function accepts(files) {
  if (!Array.isArray(files) || files.length > 5) return false

  let total = 0
  for (const file of files) {
    if (typeof file?.name !== 'string' || !/\.(png|jpe?g)$/i.test(file.name))
      return false
    const { size } = file
    if (!Number.isInteger(size) || size <= 0 || size > 20 * MiB) return false
    total += size
  }
  return total <= 100 * MiB
}

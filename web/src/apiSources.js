export function appendFiles(previous, incoming) {
  const files = [...previous]
  const conflicts = []
  for (const file of incoming) {
    if (files.some((existing) => existing.name === file.name)) conflicts.push(file.name)
    else files.push(file)
  }
  return { files, conflicts }
}

export function fileProblem(file, kind) {
  if (!file.size) return '空文件'
  if (file.size > 60000) return '超过 60000 字节'
  if (file.name.includes('..') || file.name.length + kind.length + 1 > 160)
    return '文件名无效或过长'
  return ''
}

export function apiSources(cases, names = []) {
  const documents = new Map(names.map((file) => [file, new Map()]))
  for (const item of cases) {
    for (const ref of item.refs || []) {
      if (ref.kind !== 'API') continue
      if (!documents.has(ref.file)) documents.set(ref.file, new Map())
      const entries = documents.get(ref.file)
      if (!entries.has(ref.line))
        entries.set(ref.line, {
          ref,
          cases: [],
          routes: ref.lines.filter((line) => /^(GET|POST|PATCH|PUT|DELETE) \/\S*$/.test(line)),
        })
      entries.get(ref.line).cases.push(item)
    }
  }
  const owners = new Map()
  for (const [file, entries] of documents)
    for (const { routes } of entries.values())
      for (const route of routes) {
        if (!owners.has(route)) owners.set(route, new Set())
        owners.get(route).add(file)
      }
  return Array.from(documents, ([file, entries]) => ({
    file,
    entries: [...entries.values()],
    shared: [...owners]
      .filter(([, files]) => files.size > 1 && files.has(file))
      .map(([route]) => route),
  }))
}

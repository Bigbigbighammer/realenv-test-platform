export const requiredSource = (kind) => kind === 'PRD' || kind === 'API'

export function appendFiles(previous, incoming) {
  const files = [...previous]
  const conflicts = []
  for (const file of incoming) {
    if (files.some((existing) => existing.name === file.name)) conflicts.push(file.name)
    else files.push(file)
  }
  return { files, conflicts }
}

const MiB = 1024 * 1024
export const prdLimitMB = 32
export const textLimit = 60000

export function fileSize(bytes) {
  return bytes >= MiB ? (bytes / MiB).toFixed(1) + ' MB' : Math.ceil(bytes / 1024) + ' KB'
}

export function fileProblem(file, kind) {
  if (!file.size) return '空文件'
  if (kind === 'PRD') {
    if (file.size > prdLimitMB * MiB) return 'PRD 超过 ' + prdLimitMB + ' MB'
  } else if (file.size > textLimit) return '超过 ' + textLimit + ' 字节'
  if (file.name.includes('..') || file.name.length + kind.length + 1 > 160)
    return '文件名无效或过长'
  return ''
}

// Remove image data before multipart upload. Keep captions, references and
// source line numbers, including when an editor wraps a quoted data URL.
const embeddedImage =
  /data:image\/[\w.+-]+(?:;charset=[\w.-]+)?;base64,(?:[a-z0-9+/=\r\n]+(?=[)'>"])|[a-z0-9+/=]+)/gi

export async function prepareSource(file, kind) {
  const invalid = fileProblem(file, kind)
  if (invalid) throw Error(file.name + ' · ' + invalid)
  if (kind !== 'PRD') return { file, images: 0 }

  const bytes = await file.arrayBuffer()
  let markdown
  try {
    markdown = new TextDecoder('utf-8', { fatal: true }).decode(bytes)
  } catch {
    throw Error(file.name + ' · 请使用 UTF-8 编码的 Markdown 文档')
  }
  let images = 0
  const body = markdown.replace(embeddedImage, (uri) => {
    images++
    return 'about:blank' + uri.replace(/[^\r\n]+/g, '')
  })
  if (!body.trim()) throw Error(file.name + ' · PRD 正文为空')
  const prepared = new File([body], file.name, { type: 'text/markdown' })
  if (prepared.size > textLimit)
    throw Error(
      file.name +
        ' · 去除内嵌图片后正文仍有 ' +
        prepared.size +
        ' 字节，请按验收编号拆分，每份最多 ' +
        textLimit +
        ' 字节',
    )
  return { file: prepared, images }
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
          routes: [
            ...new Set(
              [ref.title, ...ref.lines].filter((line) =>
                /^(GET|POST|PATCH|PUT|DELETE) \/\S*$/.test(line),
              ),
            ),
          ],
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

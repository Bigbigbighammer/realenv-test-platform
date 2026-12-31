import test from 'node:test'
import assert from 'node:assert/strict'
import { fileProblem, prepareSource, fileSize } from '../src/apiSources.js'

const prd = (text) => new File([text], '需求.md', { type: 'text/markdown' })

test('PRD permits 32 MiB before extraction and keeps other inputs bounded', () => {
  const size = 32 * 1024 * 1024
  assert.equal(fileProblem({ size, name: 'prd.md' }, 'PRD'), '')
  assert.match(fileProblem({ size: size + 1, name: 'prd.md' }, 'PRD'), /32 MB/)
  assert.equal(fileSize(15 * 1024 * 1024), '15.0 MB')
  assert.ok(fileProblem({ size, name: 'api.md' }, 'API'))
})

test('strip embedded Markdown, HTML and reference images, preserving line numbers, captions and ordinary links', async () => {
  const lines = [
    '## AC-01 上传',
    '![预览](data:image/png;base64,AAAA "标题")',
    '<img alt="右图" src="data:image/JPEG;base64,ABCD\r\nEF==">',
    '[截图]: data:image/svg+xml;charset=utf-8;base64,AAA=',
    '![本地](images/1.png)',
    '![远程](https://example.org/1.png)',
    '## AC-02 查看',
  ]
  const original = prd(lines.join('\n'))
  const { file, images } = await prepareSource(original, 'PRD')
  const output = await file.text()
  assert.equal(images, 3)
  assert.equal(file.name, original.name)
  assert.equal(await original.text(), lines.join('\n'))
  assert.equal(
    output,
    [
      lines[0],
      '![预览](about:blank "标题")',
      '<img alt="右图" src="about:blank\r\n">',
      '[截图]: about:blank',
      ...lines.slice(4),
    ].join('\n'),
  )
})

test('preserve the full body up to the UTF-8 limit and reject overflow before upload', async () => {
  const full = '汉'.repeat(20000)
  const result = await prepareSource(prd(full), 'PRD')
  assert.equal(await result.file.text(), full)
  await assert.rejects(prepareSource(prd(full + '!'), 'PRD'), /60001/)
  await assert.rejects(prepareSource(prd(new Uint8Array([255])), 'PRD'), /UTF-8/)
  await assert.rejects(prepareSource(prd('  \n'), 'PRD'), /正文为空/)
})

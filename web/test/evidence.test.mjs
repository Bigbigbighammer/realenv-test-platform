import test from 'node:test'
import assert from 'node:assert/strict'
import { appendFiles, fileProblem, apiSources } from '../src/apiSources.js'
import { assessResult, assessReport } from '../src/evidence.js'
import { summarizePhase } from '../src/phases.js'

test('append distinct documents without silently replacing the first version', () => {
  const first = { name: 'api.md', size: 60000 }
  const second = { name: 'preview.md', size: 0 }
  const result = appendFiles([first], [second, { ...first, size: 4 }])
  assert.deepEqual(result, { files: [first, second], conflicts: ['api.md'] })
  assert.equal(fileProblem(first, 'API'), '')
  assert.ok(fileProblem(second, 'API'))
  assert.ok(fileProblem({ ...first, size: 60001 }, 'API'))
  assert.ok(fileProblem({ ...first, name: 'a'.repeat(155) }, 'MODEL'))
})

test('group by file and source line and distinguish cross-document routes', () => {
  const a = { kind: 'API', file: 'a', line: 3, lines: ['POST /files', 'GET /files'] }
  const b = { ...a, file: 'b', lines: ['POST /files'] }
  const cases = [
    { id: 1, refs: [a, b] },
    { id: 2, refs: [a, { ...a, line: 4 }, { ...a, kind: 'PRD', file: 'other' }] },
  ]
  const docs = apiSources(cases, ['a', 'b', 'unused'])
  assert.deepEqual(
    docs.map((d) => d.shared),
    [['POST /files'], ['POST /files'], []],
  )
  assert.equal(docs[0].entries.length, 2)
  assert.equal(docs[0].entries[0].cases.length, 2)
  assert.equal(docs[2].entries.length, 0)
  assert.equal(apiSources(cases).length, 2)
})

const row = {
  caseId: 'a',
  verdict: 'PASS',
  reason: 'ok',
  actual: { limitMs: 5000, visibleDelayMs: 5000 },
}
test('native UI measurement covers the boundary but not an extra visual expectation', () => {
  assert.equal(assessResult(row).verdict, 'PASS')
  assert.equal(assessResult(row, { ui: '预览完整' }).verdict, 'INSUFFICIENT')
  assert.equal(assessResult({ ...row, actual: { limitMs: 2, browser: 'timeout' } }).verdict, 'FAIL')
  const skipped = { ...row, verdict: 'SKIPPED' }
  assert.deepEqual(assessResult(skipped, { db: 'ready' }), skipped)
})
test('missing, unrelated or untraceable evidence cannot prove success', () => {
  const rules = { log: 'done' }
  const evidence = {
    source: 'log',
    expected: 'done',
    actual: 'matched',
    evidenceId: 'ref',
    status: 'PASS',
  }
  for (const patch of [
    { source: 'ui' },
    { expected: 'other' },
    { actual: '  ' },
    { evidenceId: null },
    { status: 'PENDING' },
  ]) {
    assert.equal(
      assessResult({ ...row, checks: [{ ...evidence, ...patch }] }, rules).verdict,
      'INSUFFICIENT',
    )
  }
  assert.equal(assessResult({ ...row, checks: [evidence] }, rules).verdict, 'PASS')
  assert.equal(
    assessResult({ ...row, checks: [{ ...evidence, status: 'FAIL' }] }, { ...rules, db: 'ready' })
      .verdict,
    'FAIL',
  )
  const report = assessReport(
    { matrix: [{ caseIds: ['a'] }] },
    { results: [row], verified: 1 },
    { a: rules },
  )
  assert.equal(report.verified, 0)
  assert.equal(report.results[0].originalVerdict, 'PASS')
})
test('known failure takes priority, but missing checks still block finalization', () => {
  const failed = {
    ...row,
    verdict: 'FAIL',
    actual: { files: { jmx: 'x', jtl: 'y' }, summary: { count: 1 } },
  }
  function phase(rules) {
    const result = assessResult(failed, rules)
    assert.equal(result.verdict, 'FAIL')
    return summarizePhase(
      { cases: [{ id: 'a', functional: true }] },
      'VERIFY',
      { status: 'COMPLETED', snapshot: {} },
      { results: [result], final: true },
      { cleaned: true, mapping: [{ caseId: 'a' }] },
    )
  }
  assert.equal(phase({}).state, '存在失败')
  assert.equal(phase({ db: 'ready' }).state, '证据不完整')
})

test('read API routes from Markdown headings without double counting', () => {
  const ref = { kind: 'API', file: 'api.md', line: 2, title: 'GET /items/:id', lines: [] }
  assert.deepEqual(apiSources([{ refs: [ref] }])[0].entries[0].routes, [ref.title])
})

test('saved evidence takes priority over stale local conditions and retains original HTTP outcome', () => {
  const result = assessResult(
    {
      ...row,
      actual: { httpStatus: ['200'] },
      traceId: 'trace',
      originalVerdict: 'PASS',
      originalReason: 'HTTP 200',
      verdict: 'FAIL',
      reason: '状态不符',
      checks: [
        { source: 'db', status: 'FAIL', expected: 'created', actual: 'rejected', evidenceId: 'id' },
      ],
    },
    { ui: 'obsolete' },
  )
  assert.equal(result.verdict, 'FAIL')
  assert.deepEqual(
    result.checks.map((c) => c.source),
    ['base', 'db'],
  )
  assert.equal(result.checks[0].actual, 'HTTP 200')
  assert.equal(result.checks[1].actual, 'rejected')
})

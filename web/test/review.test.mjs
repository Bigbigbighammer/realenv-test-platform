import test from 'node:test'
import assert from 'node:assert/strict'
import { changes, comparable, moduleOf, rates, weights } from '../src/review.js'
test('module and version changes use stable case codes', () => {
  const item = { code: 'AC-1', expected: 'ok', refs: [{ kind: 'PRD', file: 'A.md' }] }
  assert.equal(moduleOf(item), 'A.md')
  assert.deepEqual(changes([{ ...item, id: 'new' }], [item]), [])
  assert.deepEqual(
    changes([{ ...item, expected: 'changed' }, { code: 'new' }], [item, { code: 'old' }]),
    ['变更 AC-1', '新增 new', '移除 old'],
  )
})
test('a failure wins when multiple cases cover the same criterion', () => {
  const plan = { matrix: [{ caseIds: ['a', 'b'] }, { caseIds: ['c'] }] }
  assert.deepEqual(
    rates(plan, {
      applicable: 2,
      verified: 1,
      results: [
        { caseId: 'a', verdict: 'PASS' },
        { caseId: 'b', verdict: 'FAIL' },
      ],
    }),
    { pass: '0.0%', coverage: '50.0%' },
  )
  assert.equal(rates(plan, { applicable: 0, verified: 0, results: [] }).pass, '不适用')
})
test('same load excludes different budgets and accepts reordered routes', () => {
  const auth = { mode: 'VERIFY', envId: '1', budget: { maxRps: 1 }, scope: { routes: ['a', 'b'] } }
  assert.ok(comparable(auth, { ...auth, scope: { routes: ['b', 'a'] } }))
  assert.ok(!comparable(auth, { ...auth, budget: { maxRps: 2 } }))
})
test('load weights must sum to 100', () => {
  assert.deepEqual(weights(['a', 'b', 'c'], {}), { a: 34, b: 33, c: 33 })
  assert.deepEqual(weights(['a', 'b'], { a: 20, b: 80 }), { a: 20, b: 80 })
  assert.throws(() => weights(['a', 'b'], { a: 10, b: 10 }))
})

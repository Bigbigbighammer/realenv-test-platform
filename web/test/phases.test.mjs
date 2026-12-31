import { stageList, stageSpec, functionalGroups, executionReadiness } from '../src/localStages.js'
import { sameSchedule, targetLabel } from '../src/phases.js'
import test from 'node:test'
import assert from 'node:assert/strict'
import {
  defaultStages,
  stageConfig,
  summarizePhase,
  finalStatus,
  phaseBundle,
} from '../src/phases.js'

const catalog = {
  cases: [
    { id: 'a', functional: true, performance: true },
    { id: 'b', functional: true },
  ],
}
const run = { status: 'COMPLETED', snapshot: { load: { stages: defaultStages() } } }
const actual = { files: { jmx: 'x', jtl: 'y' }, summary: { count: 2 } }
const report = {
  final: true,
  results: [
    { caseId: 'a', verdict: 'PASS', actual },
    { caseId: 'b', verdict: 'FAIL' },
  ],
}
const progress = { cleaned: true, mapping: [{ caseId: 'a' }, { caseId: 'b' }] }
const functional = summarizePhase(catalog, 'VERIFY', run, report, progress)
const loadReport = {
  final: true,
  results: [{ caseId: 'a', verdict: 'PASS', actual: { ...actual, summary: { count: 12 } } }],
}
const loadProgress = {
  cleaned: true,
  mapping: Array(12).fill({ caseId: 'a' }),
  phases: [
    { phase: 1, count: 4 },
    { phase: 2, count: 8 },
  ],
}
test('load validates stages, weights and total request budget', () => {
  const limits = { maxRequests: 12, concurrency: 2, maxRps: 4, errorLimit: 1 }
  const config = (stages, custom = {}) => stageConfig(stages, ['a'], custom, limits)
  assert.deepEqual(config(defaultStages()).weights, { a: 100 })
  for (const input of [
    [],
    Array(5).fill(defaultStages()[0]),
    [...defaultStages(), defaultStages()[0]],
    [{ ...defaultStages()[0], concurrency: 3 }],
    [{ ...defaultStages()[0], durationSeconds: 1.5 }],
  ])
    assert.throws(() => config(input))
  assert.throws(() => config(defaultStages(), { a: 99 }))
})
test('same plan, environment and sample only, preserving newest-first order', () => {
  const approvals = ['a', 'b', 'c', 'd'].map((id) => ({
    id,
    snapshot: {
      envId: id === 'c' ? 'other' : 'env',
      scope: { samples: [id === 'd' ? 'slow' : 'demo'] },
    },
  }))
  const runs = ['b', 'd', 'c', 'a', 'unknown'].map((approvalId) => ({ approvalId, planId: 'p' }))
  const anchor = runs[3]
  assert.deepEqual(
    phaseBundle('p', [...runs, { ...anchor, planId: 'old' }], approvals, anchor).map(
      (r) => r.approvalId,
    ),
    ['b', 'a'],
  )
})
test('final reports distinguish failures from missing phases', () => {
  const load = summarizePhase(catalog, 'LOAD', run, loadReport, loadProgress)
  assert.deepEqual(finalStatus([functional, load]), { final: true, verdict: '存在失败' })
  assert.equal(finalStatus([functional, summarizePhase(catalog, 'LOAD')]).final, false)
  assert.equal(finalStatus([functional, summarizePhase({ cases: [] }, 'LOAD')]).final, true)
  assert.equal(finalStatus([]).final, false)
})
test('aborted, partial, duplicated and uncleaned results stay drafts', () => {
  for (const status of ['RUNNING', 'ABORTED', 'FAILED'])
    assert.equal(
      summarizePhase(catalog, 'VERIFY', { ...run, status }, report, progress).complete,
      false,
    )
  for (const results of [[report.results[0]], [report.results[0], report.results[0]]])
    assert.equal(
      summarizePhase(catalog, 'VERIFY', run, { ...report, results }, progress).complete,
      false,
    )
  for (const change of [
    { cleaned: false },
    { mapping: null },
    { phases: null },
    {
      phases: [
        { phase: 1, count: 5 },
        { phase: 2, count: 7 },
      ],
    },
  ])
    assert.equal(
      summarizePhase(catalog, 'LOAD', run, loadReport, { ...loadProgress, ...change }).complete,
      false,
    )
})

test('functional groups cover ready cases once, independent of the load ramp', () => {
  const groups = functionalGroups(catalog)
  assert.deepEqual(groups, [['a'], ['b']])
  assert.deepEqual(functionalGroups(catalog, [['b', 'a']]), [['b', 'a']])
  assert.deepEqual(functionalGroups(catalog, [['a', 'a']]), groups)
  assert.deepEqual(
    stageList(catalog, groups).map((r) => r.ids),
    [['a'], ['b'], ['a']],
  )
  assert.deepEqual(stageSpec({ revision: 4 }, catalog, groups, [], 1), {
    mode: 'VERIFY',
    stage: { revision: 4, groups, index: 1 },
  })
})
test('separate manual and local runs, revisions and grouping histories', () => {
  const stage = { revision: 1, groups: [['a'], ['b']], index: 0 }
  assert.equal(sameSchedule(stage, { ...stage, index: 1 }), true)
  assert.equal(sameSchedule(stage, undefined), false)
  assert.equal(sameSchedule(stage, { ...stage, revision: 2 }), false)
  assert.equal(sameSchedule(stage, { ...stage, groups: [['a', 'b']] }), false)
})

test('do not combine batches from different environment configurations', () => {
  const runs = ['first', 'new'].map((approvalId) => ({ approvalId, planId: 'p' }))
  const approvals = runs.map(({ approvalId }, revision) => ({
    id: approvalId,
    snapshot: { envId: 'one', scope: { samples: ['demo'], target: { revision } } },
  }))
  assert.deepEqual(
    phaseBundle('p', runs, approvals, runs[1]).map((item) => item.approvalId),
    ['new'],
  )
})

test('display the destination after environment variable substitution', () => {
  assert.equal(
    targetLabel({
      protocol: 'http',
      address: '127.0.0.1',
      port: 19091,
      basePath: '/${TEAM}/v1',
      variables: { TEAM: 'sandbox' },
    }),
    'http://127.0.0.1:19091/sandbox/v1',
  )
})

test('execution categories use catalog eligibility and count each case once', () => {
  const cases = [
    { id: 'a', status: 'READY', steps: [{}], reviewSteps: ['check'] },
    { id: 'c', status: 'READY', steps: [{}] },
    { id: 'd', status: 'PENDING', reviewSteps: ['check'] },
    { id: 'e', status: 'PENDING', steps: [] },
  ]
  const result = executionReadiness(cases, catalog)
  assert.deepEqual([...result.byId.values()], ['local', 'adapter', 'manual', 'incomplete'])
  assert.deepEqual(result.counts, { local: 1, adapter: 1, manual: 1, incomplete: 1 })
  assert.equal(executionReadiness([], catalog).counts.local, 0)
})

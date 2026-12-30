import test from 'node:test'
import assert from 'node:assert/strict'
import { workflowStates } from '../src/workflow.js'
test('workflow distinguishes review, simulation, interrupted runs and collected evidence', () => {
  const draft = { status: 'DRAFT', matrix: [{}, {}] }
  const active = { ...draft, status: 'ACTIVE' }
  const completed = (states) => states.map((s) => s.done)
  assert.deepEqual(completed(workflowStates(null)), [false, false, false, false])
  assert.deepEqual(completed(workflowStates(draft)), [true, false, false, false])
  assert.deepEqual(completed(workflowStates(active, { status: 'COMPLETED' })), [
    true,
    true,
    false,
    false,
  ])
  assert.deepEqual(completed(workflowStates(active, { status: 'FAILED', reports: 1 })), [
    true,
    true,
    false,
    false,
  ])
  assert.deepEqual(
    completed(workflowStates(active, { status: 'COMPLETED', reports: 1, complete: true })),
    [true, true, true, true],
  )
  assert.equal(workflowStates(active, { status: 'RUNNING' })[2].text, '测试中')
})

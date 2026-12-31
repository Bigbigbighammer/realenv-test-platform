import { weights } from './review.js'
export function sameSchedule(a, b) {
  return a?.revision === b?.revision && JSON.stringify(a?.groups) === JSON.stringify(b?.groups)
}
export const modes = { VERIFY: '功能测试', LOAD: '性能测试' }
export const defaultStages = () => [
  { durationSeconds: 2, targetRps: 2, concurrency: 1 },
  { durationSeconds: 2, targetRps: 4, concurrency: 2 },
]
export const requestCount = (stages) =>
  stages.reduce((n, s) => n + s.durationSeconds * s.targetRps, 0)
export function stageConfig(stages, ids, custom, limit) {
  if (
    !stages.length ||
    stages.length > 4 ||
    stages.some((s) =>
      [
        ['durationSeconds', 60],
        ['targetRps', limit.maxRps],
        ['concurrency', limit.concurrency],
      ].some(([k, max]) => !Number.isInteger(s[k]) || s[k] < 1 || s[k] > max),
    )
  )
    throw Error('请检查各阶段时长、速率与并发上限')
  if (requestCount(stages) > limit.maxRequests) throw Error('阶段总采样数超过申请上限')
  return {
    stages,
    weights: weights(ids, custom),
    isolationRef: 'loopback',
    stopRules: { errors: limit.errorLimit },
  }
}
export function casesFor(catalog, mode) {
  return catalog.cases.filter((c) => (mode === 'LOAD' ? c.performance : c.functional))
}
export function downloadText(name, body) {
  const a = document.createElement('a')
  a.href = URL.createObjectURL(new Blob([body], { type: 'text/plain;charset=utf-8' }))
  a.download = name
  a.click()
  setTimeout(() => URL.revokeObjectURL(a.href), 1000)
}
export function phaseBundle(planId, runs, approvals, anchor) {
  const snapshots = new Map(approvals.map((a) => [a.id, a.snapshot]))
  const ref = snapshots.get(anchor?.approvalId)
  if (!ref) return []
  return runs.flatMap((r) => {
    const s = snapshots.get(r.approvalId)
    if (
      r.planId !== planId ||
      !s ||
      !sameSchedule(s.scope.localStage, ref.scope.localStage) ||
      s.envId !== ref.envId ||
      s.scope.target?.revision !== ref.scope.target?.revision ||
      s.scope.samples[0] !== ref.scope.samples[0]
    )
      return []
    return [{ ...r, snapshot: s }]
  })
}
export function summarizePhase(catalog, mode, run, report, progress) {
  const expected = casesFor(catalog, mode)
  const applicable = new Set(expected.map((c) => c.id))
  const results =
    report?.results.filter((r) => applicable.has(r.caseId) && r.verdict !== 'SKIPPED') || []
  const verified = results.filter((r) => ['PASS', 'FAIL'].includes(r.verdict))
  const failed = verified.filter((r) => r.verdict === 'FAIL').length
  const actual = results.find((r) => r.actual?.summary)?.actual
  const complete =
    run?.status === 'COMPLETED' &&
    report?.final &&
    !results.some((r) => r.incomplete) &&
    verified.length === expected.length &&
    new Set(verified.map((r) => r.caseId)).size === expected.length &&
    actual?.files?.jmx &&
    actual.files.jtl &&
    progress?.cleaned &&
    progress.mapping?.length === actual.summary.count &&
    verified.every((r) => progress.mapping.some((m) => m.caseId === r.caseId)) &&
    (mode !== 'LOAD' ||
      (progress.phases?.length === run.snapshot.load.stages.length &&
        progress.phases.every(
          (phase, i) =>
            phase.phase === i + 1 && phase.count === requestCount([run.snapshot.load.stages[i]]),
        ) &&
        actual.summary.count === requestCount(run.snapshot.load.stages)))
  let state = '待执行'
  if (!expected.length) state = '不适用'
  else if (run)
    state =
      run.status === 'RUNNING'
        ? '执行中'
        : !complete
          ? '证据不完整'
          : failed
            ? '存在失败'
            : mode === 'LOAD'
              ? '采样完成'
              : '通过'
  return {
    mode,
    originalOnly: report?.originalOnly,
    state,
    required: expected.length,
    verified: verified.length,
    failed,
    complete: !!complete,
    runId: run?.runId,
    summary: actual?.summary,
    files: actual?.files,
    results,
    phases: progress?.phases,
    mapping: progress?.mapping,
    cleaned: progress?.cleaned,
    approvalId: run?.approvalId,
    status: run?.status,
    missing: expected.filter((c) => !verified.some((r) => r.caseId === c.id)).map((c) => c.id),
    load: run?.snapshot.load,
  }
}
export function finalStatus(parts) {
  const required = parts.filter((p) => p.required)
  const final = required.length > 0 && required.every((p) => p.complete)
  return {
    final,
    verdict: !final ? '汇总草稿' : required.some((p) => p.failed) ? '存在失败' : '测试完成',
  }
}

export function targetLabel(target) {
  if (!target || target.protocol === 'fixture') return '内置样例 · 127.0.0.1 · 动态端口'
  const path = target.basePath.replace(/\$\{(\w+)\}/g, (_, name) => target.variables[name])
  return target.protocol + '://' + target.address + ':' + target.port + path
}

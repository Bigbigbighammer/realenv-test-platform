// Module names come from PRD paths, so historical plans need no data migration.
export function moduleOf(item) {
  return item.refs?.find((ref) => ref.kind === 'PRD')?.file || '未分类'
}

export function changes(cases, previous) {
  function signature(c) {
    return JSON.stringify([
      c.status,
      c.role,
      c.action,
      c.expected,
      c.risk,
      c.routes,
      c.preconditions,
      c.steps,
      c.assertion,
    ])
  }
  const old = new Map(previous.map((c) => [c.code, signature(c)]))
  const result = []
  for (const item of cases) {
    if (!old.has(item.code)) result.push('新增 ' + item.code)
    else if (old.get(item.code) !== signature(item)) result.push('变更 ' + item.code)
    old.delete(item.code)
  }
  return [...result, ...Array.from(old.keys(), (code) => '移除 ' + code)]
}

export function comparable(current, other) {
  if (!current || !other || current.envId !== other.envId || current.mode !== other.mode)
    return false
  const normalize = (a) =>
    JSON.stringify([
      a.scope.target?.revision ?? 0,
      [...a.scope.routes].sort(),
      a.scope.tenantId,
      a.scope.accounts,
      a.budget.maxRps,
      a.budget.concurrency,
      a.budget.maxRequests,
      a.budget.maxBytes,
      a.budget.errorLimit,
      a.load?.stages.map((s) => [s.durationSeconds, s.targetRps, s.concurrency]),
      Object.values(a.load?.weights || {}).sort((a, b) => a - b),
    ])
  return normalize(current) === normalize(other)
}

export function rates(plan, report) {
  const verdicts = new Map(report.results.map((r) => [r.caseId, r.verdict]))
  const passed = plan.matrix.filter((row) => {
    const results = (row.caseIds || [row.caseId]).map((id) => verdicts.get(id))
    return results.includes('PASS') && !results.includes('FAIL')
  }).length
  const ratio = (n, d) => (d ? ((100 * n) / d).toFixed(1) + '%' : '不适用')
  return {
    coverage: ratio(report.verified, report.applicable),
    pass: ratio(passed, report.verified),
  }
}

export function weights(ids, custom) {
  const result = Object.fromEntries(
    ids.map((id, i) => [
      id,
      custom[id] ?? Math.floor(100 / ids.length) + Number(i < 100 % ids.length),
    ]),
  )
  const values = Object.values(result)
  if (
    values.some((n) => !Number.isInteger(n) || n < 1) ||
    values.reduce((a, b) => a + b, 0) !== 100
  )
    throw Error('各用例权重须为正整数且总和为 100')
  return result
}

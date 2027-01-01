export const channels = { ui: '前端显示', log: '后端日志', db: '数据库状态' }
export const sourceLabels = { base: '原始断言', ...channels }
export const evidenceLabels = {
  PASS: '通过',
  FAIL: '失败',
  INSUFFICIENT: '证据不足',
  UNAVAILABLE: '未接入',
  SKIPPED: '不适用',
}
export const runKey = (id) => 'realenv.checks.run.' + id
function readRules(key) {
  const raw = localStorage.getItem(key)
  if (raw === null) return null
  const value = JSON.parse(raw)
  if (
    !value ||
    typeof value !== 'object' ||
    Array.isArray(value) ||
    Object.values(value).some(
      (row) =>
        !row ||
        typeof row !== 'object' ||
        Array.isArray(row) ||
        Object.entries(row).some(
          ([source, text]) =>
            !Object.hasOwn(channels, source) || typeof text !== 'string' || !text.trim(),
        ),
    )
  )
    throw Error('本机核验配置不可用，请核对浏览器存储')
  return value
}
export function writeRules(key, rules) {
  try {
    localStorage.setItem(key, JSON.stringify(rules))
  } catch {
    throw Error('浏览器无法保存核验配置，请检查本地存储权限和容量')
  }
}

// The existing verdict may already include a browser check, so keep it intact.
export function assessResult(row, rules = {}) {
  if (row.verdict === 'SKIPPED') return row
  // New runs carry the exact requirements and observations in the report.
  const serverEvidence = row.traceId && Array.isArray(row.checks) && row.originalVerdict
  if (serverEvidence) {
    rules = Object.fromEntries(row.checks.map((c) => [c.source, c.expected]))
  }
  const originalVerdict = row.originalVerdict || row.verdict
  const originalReason = row.originalReason || row.reason
  const http = row.actual?.httpStatus
  const checks = [
    {
      source: 'base',
      status: originalVerdict,
      expected: '计划原始断言',
      actual:
        http?.length && !originalReason.includes('HTTP ' + http.join(' → '))
          ? originalReason + ' · HTTP ' + http.join(' → ')
          : originalReason,
    },
  ]
  const timing = row.actual
  if (timing?.limitMs != null) {
    const observed = timing.visibleDelayMs
    const status =
      timing.browser === 'timeout'
        ? 'FAIL'
        : observed == null
          ? 'INSUFFICIENT'
          : observed <= timing.limitMs
            ? 'PASS'
            : 'FAIL'
    checks.push({
      source: 'ui',
      status,
      expected: '页面可见 ≤ ' + timing.limitMs + ' ms',
      actual:
        observed != null ? observed + ' ms' : timing.browser === 'timeout' ? '超时' : '未观测',
    })
  }
  for (const source of Object.keys(channels)) {
    const expected = rules[source]
    if (!expected) continue
    const observation = row.checks?.find((c) => c.source === source && c.expected === expected)
    const status =
      !observation || observation.status === 'UNAVAILABLE'
        ? 'UNAVAILABLE'
        : ['PASS', 'FAIL'].includes(observation.status) &&
            typeof observation.actual === 'string' &&
            observation.actual.trim() &&
            typeof observation.evidenceId === 'string' &&
            observation.evidenceId.trim()
          ? observation.status
          : 'INSUFFICIENT'
    checks.push({
      source,
      status,
      expected,
      actual: observation?.actual || '暂无采集结果',
      evidenceId: observation?.evidenceId,
      observedAt: observation?.observedAt,
      target: observation?.target,
    })
  }
  // A saved server decision must survive a new browser or stale local settings.
  if (serverEvidence) {
    return { ...row, checks, incomplete: checks.some((c) => !['PASS', 'FAIL'].includes(c.status)) }
  }
  const failed = checks.find((c) => c.status === 'FAIL')
  const missing = checks.find((c) => c.status !== 'PASS')
  const verdict = failed ? 'FAIL' : missing ? 'INSUFFICIENT' : 'PASS'
  const blocker = failed || missing
  return {
    ...row,
    checks,
    originalVerdict,
    originalReason,
    verdict,
    incomplete: checks.some((c) => ['UNAVAILABLE', 'INSUFFICIENT'].includes(c.status)),
    reason:
      blocker && blocker.source !== 'base'
        ? sourceLabels[blocker.source] + ' · ' + evidenceLabels[blocker.status]
        : row.reason,
  }
}

export function assessReport(plan, report, rules) {
  const results = report.results.map((row) => assessResult(row, rules[row.caseId]))
  const decided = new Set(
    results.filter((r) => ['PASS', 'FAIL'].includes(r.verdict)).map((r) => r.caseId),
  )
  const verified = plan.matrix.filter((m) =>
    (m.caseIds || [m.caseId]).some((id) => decided.has(id)),
  ).length
  return { ...report, results, verified }
}

export const originalOnly = '当前浏览器缺少本批次的核验快照，仅展示原始断言和已有观测。'
export function runRules(id) {
  try {
    return readRules(runKey(id))
  } catch {
    return null
  }
}
export function reportForRun(plan, report, runId) {
  const rules = runRules(runId)
  const legacy = report.results.some(
    (row) =>
      row.verdict !== 'SKIPPED' &&
      !row.traceId &&
      Object.keys(plan.cases?.find((c) => c.id === row.caseId)?.checks || {}).length,
  )
  return { ...assessReport(plan, report, rules || {}), originalOnly: !rules && legacy }
}

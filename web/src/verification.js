// Only acceptance requirements can add a blocking check. Implementation notes
// and model references describe possibilities, not necessarily expected outcomes.
const signals = {
  ui: /页面|界面|前端|弹窗|按钮|可见|展示|显示|跳转|提示框/,
  log: /(?:后端|服务端|审计|应用|系统)日志|(?:记录|写入|输出|打印|产生|生成).*日志|日志中|日志[应须需不：:]/,
  db: /数据库|数据表|入库|落库|持久化|写入.*表中|库中|表中.*记录/,
}

function supplemental(item) {
  const requirements = (item.refs || [])
    .filter((ref) => ref.kind === 'PRD')
    .flatMap((ref) => ref.lines || [])
    .filter(
      (line) =>
        !/^(角色|操作|预期)\s*[:：]/.test(line) &&
        /必须|不得|应(?!用)|需要|禁止|^(?:前端显示|后端日志|数据库状态|验收条件|验收标准)[:：]/.test(
          line,
        ),
    )
  const timed = item.assertion?.metric === 'visibleDelayMs'
  const expected = (item.expected || '').split(/[；;。，,\n]/)
  if (timed) expected.shift()
  requirements.unshift(...expected)
  const clauses = requirements
    .flatMap((text) => text.split(/[；;。，,\n]/))
    .map((text) => text.trim())
    .filter((text) => text && !/无需|不需要|不要求|待确认|待定|不涉及/.test(text))
  const checks = {}
  for (const [source, pattern] of Object.entries(signals)) {
    const matches = [...new Set(clauses.filter((text) => pattern.test(text)))]
    if (matches.length) checks[source] = matches.join('；')
  }
  return checks
}

export function automaticChecks(cases) {
  const rules = {}
  for (const item of cases) {
    if (item.status !== 'READY') continue
    const checks = item.checks ?? supplemental(item)
    if (Object.keys(checks).length) rules[item.id] = checks
  }
  return rules
}

export function verificationTarget(item) {
  const assertion = item.assertion
  if (assertion?.metric === 'visibleDelayMs') return '前端显示 · ' + item.expected
  if (assertion?.metric === 'http.status') return '接口响应 · ' + item.expected
  return '业务预期 · ' + item.expected
}

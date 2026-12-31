export const strategies = {
  A: { title: '规则基线', description: '编号匹配 · 本机处理' },
  B: { title: '双资料规划', description: '需求与接口' },
  C: { title: '多资料规划', description: '结合已提供的补充资料' },
}
const errors = {
  PLANNER_OFFLINE: '规划服务未连接，请检查进程状态',
  CHECK_CRITERIA: '请核对 PRD 中的 AC 编号，确保存在且不重复',
  MODEL_CONFIG: '规划服务未配置可用的模型地址或密钥',
  MODEL_AUTH: '模型鉴权失败，请检查服务端凭据',
  MODEL_BALANCE: '模型账户余额不足',
  MODEL_LIMIT: '模型服务已限流，请稍后重试',
  MODEL_TIMEOUT: '模型响应超时，未自动重试',
  MODEL_UNAVAILABLE: '模型服务不可用，请检查网络与模型配置',
  MODEL_OUTPUT: '模型返回内容不符合用例结构，已拒绝入库',
  INCOMPLETE_PLAN: '模型遗漏或重复了验收条件，未生成计划',
  INVALID_REFERENCE: '模型引用未提供的资料或路由，未生成计划',
  INVALID_DEPENDENCY: '模型生成了无效的步骤依赖',
  CONTEXT_LIMIT: '模型规划最多 24 条验收条件，单批资料最多 4 万字符，请精简资料',
  SENSITIVE_INPUT: '检测到疑似敏感内容，已阻止发送，请先脱敏',
  MISSING_SOURCES: '该策略所需的资料不完整',
  INTERRUPTED: '服务重启中断了模型任务，未自动重试',
}

export async function request(path, body, headers = {}) {
  const multipart = body instanceof FormData
  const options = {
    method: body ? 'POST' : 'GET',
    headers: { 'X-RealEnv': 'workbench', ...headers },
  }
  if (body) {
    options.body = multipart ? body : JSON.stringify(body)
    if (!multipart) options.headers['Content-Type'] = 'application/json'
  }
  const res = await fetch('/api/v1/' + path, options)
  const data = await res.json().catch(() => ({}))
  if (!res.ok) throw Error(data.message || '请求未完成，请检查服务')
  return data
}

export async function createPlan(project, versionId, strategy, entryIds = []) {
  const ack = await request(
    'projects/' + project + '/plans',
    {
      versionId,
      strategy,
      useKnowledge: entryIds.length > 0,
      ...(entryIds.length ? { entryIds } : {}),
    },
    { 'Idempotency-Key': crypto.randomUUID() },
  )
  const until = Date.now() + 300000
  while (Date.now() < until) {
    const job = await request('jobs/' + ack.jobId)
    if (job.status === 'SUCCEEDED') return job.planId
    if (job.status === 'FAILED') throw Error(errors[job.errorCode] || '规划失败，请检查资料格式')
    await new Promise((resolve) => setTimeout(resolve, strategy === 'A' ? 500 : 1500))
  }
  throw Error('任务仍在处理，稍后刷新查看最新计划，请勿重复提交')
}

export function downloadPlan(plan) {
  const blob = new Blob([JSON.stringify(plan, null, 2)], { type: 'application/json' })
  const link = document.createElement('a')
  link.href = URL.createObjectURL(blob)
  link.download = 'realenv-' + plan.strategy + '-' + plan.id + '.json'
  link.click()
  setTimeout(() => URL.revokeObjectURL(link.href), 1000)
}

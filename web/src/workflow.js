export function workflowStates(plan, execution = {}) {
  const published = plan && plan.status !== 'DRAFT'
  const running = execution.status === 'RUNNING'
  const status = {
    PENDING: '待审批',
    APPROVED: '待启动',
    REJECTED: '已拒绝',
    EXPIRED: '审批过期',
    RUNNING: '测试中',
    COMPLETED: '批次结束',
    ABORTED: '已中止',
    FAILED: '未完成',
  }
  return [
    { done: !!plan, text: plan ? plan.matrix.length + ' 条需求' : '待导入' },
    {
      done: !!published || !!execution.localReady,
      text: !plan
        ? '待生成'
        : published
          ? plan.status === 'ACTIVE'
            ? '已发布'
            : '已归档'
          : execution.localReady
            ? '可分段执行'
            : '待审阅',
    },
    { done: !!execution.complete && !running, text: status[execution.status] || '待执行' },
    {
      done: !!execution.complete,
      text: execution.reports ? execution.reports + ' 份记录' : '待生成',
    },
  ]
}
